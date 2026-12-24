---
version: "1.0"
status: implemented
last_updated: 2026-12-23
---

# Спецификация: External Gate (Внешний гейт)

## Назначение

Определяет, как запуск приостанавливается на узле `external_gate`, запускает внешнюю систему
проверки (референсный провайдер — Jenkins), получает терминальный результат через устойчивый
polling или входящий callback и продолжает Flow по одному из трёх обязательных маршрутов:
`on_success` / `on_rework` / `on_timeout`.

См. [design.md](design.md) для модели данных, классов и Jenkins-side runbook.

Расширение: [параметры вызова Jenkins](../external_gate_request_parameters/spec.md)
— дополнительные body/header/query-параметры с текстом и плейсхолдерами
run/env и отдельных repositories/gate. Неявная передача системных параметров отключена.

---

## Участники

| Участник | Роль |
|---------|------|
| Участник команды проекта, кроме PRODUCT_OWNER; ADMIN / FLOW_CONFIGURATOR | Настраивает адаптеры в настройках проекта |
| Flow-автор | Объявляет узел `external_gate` с `adapter.type` и тремя handler-ами |
| Внешняя система | Выполняет проверку (Jenkins job) и/или отправляет callback |
| Ядро внешнего гейта | Dispatch, поллинг/deadline-сканер, журнал exchange, резолюция |

---

## Термины

| Термин | Определение |
|--------|-----------|
| Adapter configuration | Проектная запись с серверным `provider@<32 hex>` ID, `display_name`, YAML и opaque secret_ref |
| Late binding | Фиксация immutable-снапшота адаптера в `run_external_gate_binding` при старте Run |
| Gate execution | Одна попытка узла: durable-состояние ожидания + ровно один механизм завершения |
| Completion mode | `polling` (ядро опрашивает) или `callback` (внешняя система POST-ит результат) |
| Exchange | Один request/response (trigger/poll/callback/evidence) с redaction секретов |

---

## Требования

### REQ-01: Контракт Flow

- Узел объявляет только `adapter.type` (`jenkins` или `gitlab`); config ID, режим ожидания и
  секреты в Flow отсутствуют.
- Обязательны ровно три handler-а: `on_success`, `on_rework`, `on_timeout`.
- `on_rework` обязан иметь `max_loop_count >= 1`, `keep_changes`, `session_policy` —
  независимо от статического распознавания цикла; цель — только ai/command-узел.
- `on_timeout` считается провальным переходом: ран, вошедший в terminal по `on_timeout`,
  завершается FAILED (не COMPLETED).

### REQ-02: Late binding при запуске

- Preflight (`GET /api/runs/external-gate-preflight`) возвращает по каждому узлу статус
  `ok` (один ACTIVE-адаптер) / `choice_required` (>1) / `missing` (0).
- При запуске: 0 адаптеров → `EXTERNAL_ADAPTER_MISSING` (ран не создаётся); 1 →
  привязка `AUTO_SINGLE`; >1 → требуется `external_gate_bindings: {node_id: adapter_id}`
  в теле запуска, иначе `EXTERNAL_ADAPTER_CHOICE_REQUIRED`; выбранный адаптер
  проверяется на существование, тип, проект и ACTIVE. Preflight и автоматический выбор
  ограничены проектом запуска.
- Расписание сохраняет полную карту `external_gate_bindings` для всех external_gate node ID.
  Единственный ACTIVE адаптер закрепляется при сохранении; при нескольких требуется выбор.
  Каждый cron/ручной запуск повторно проверяет текущий опубликованный Flow, точный набор
  gate-узлов и доступность выбранных адаптеров. При изменении Flow или удалении
  адаптера расписание показывает `last_launch_error_code` и не создаёт Run.
- Снапшот (YAML + sha256) в binding неизменяем; секрет берётся актуальный из
  adapter-строки на каждый dispatch (замена токена действует сразу).
- Создание Run, его repository-привязок и External Gate-привязок атомарно. Перед
  сохранением привязки адаптер блокируется и повторно проверяется на `ACTIVE`
  и отсутствие `deleted_at`; ошибка не оставляет созданного Run.
- `DELETE` адаптера возвращает `409`, если к нему привязан активный Run. Иначе
  адаптер скрывается (`deleted_at`), его секрет удаляется после коммита, а
  исторические привязки остаются. Фоновая задача повторяет очистку секрета после
  сбоя хранилища или рестарта; повторный `DELETE` тоже допустим. Имя освобождается
  для нового адаптера.
- Retry и восстановление CRASHED Run с удалённым адаптером отклоняются с `409`.
  Перед откатом workspace для Retry создаётся DB-резервация Run под блокировкой
  адаптера: DELETE видит её как активную работу. Резервация снимается при
  успехе/ошибке и после рестарта backend.

### REQ-03: Ожидание и завершение

- Run и попытка переходят в `WAITING_EXTERNAL_GATE`. Ожидание сохраняется при перезапуске владельца.
- Владелец Run отправляет trigger, опрашивает CI и применяет результат. Публичный API сохраняет допустимый callback даже при временной недоступности владельца. Ответ `202` подтверждает приём. Продолжение Flow происходит после применения сохранённого результата.
- Для каждого исходящего запроса транспорт выполняет не более одного перехода по `Location`
  в пределах исходного таймаута. Для `301`, `302`, `307` и `308` сохраняются метод, тело
  и настроенные query-параметры trigger. Из query в `Location` исключаются поля,
  совпадающие по имени с параметрами query или формы Jenkins исходного запроса.
  Транспорт не отправляет повторный POST на тот же адрес или по URL длиннее 8 КиБ.
  При `303` транспорт выполняет `GET` без переноса тела и параметров trigger.
  Транспорт возвращает второй ответ без дальнейших переходов. При отправке trigger
  ошибка соединения после первого ответа или неуспешный GET после `303` переводит
  гейт в `DELIVERY_UNKNOWN` без автоматического повтора trigger.
- Jenkins возвращает адрес очереди в `Location` ответа `200` или `201`. Если после
  перенаправления на страницу очереди ответ `200` не содержит `Location`, используется
  путь этой страницы. Адреса опроса строятся из настроенных `connection.baseUrl`,
  `job.path` и номеров очереди и сборки.
- Ровно один механизм: POLLING (dispatch worker → queue poll → build poll) или CALLBACK
  (отдельный токен адаптера в заголовке `Authorization: Bearer hgdcb_…`, только SHA-256
  хэш в БД). Polling в
  callback-режиме не запускается.
- В режиме POLLING отдельный таймер владельца подбирает гейты, для которых
  наступил срок опроса. Пауза между обходами составляет 30 секунд и действует
  для всех адаптеров. Владелец записывает обмены с CI в журнал и сохраняет
  терминальный результат до возобновления Run через его очередь.
- Владелец применяет `on_timeout` при истечении дедлайна.
- `SUCCESS` → `on_success`; FAILURE/UNSTABLE и отменённая очередь — бизнес-отказ →
  `on_rework` через revisit-машину (keep_changes/session_policy,
  счётчик циклов → `MAX_LOOP_COUNT_EXCEEDED` → implicit failure).
- ABORTED/NOT_BUILT и неизвестный результат — не бизнес-вердикт: техническая ошибка →
  implicit failure в `failure_node_id`, а не бизнес-маршрут (едино с разделом
  «Провайдеры»); туда же — 401/403, битый JSON, недоступный секрет, исчерпание dispatch.

### REQ-04: Безопасность

- Секрет адаптера вводится write-only, хранится AES-256-GCM (обязательный master key из
  `HGSDLC_SECRET_STORE_ENCRYPTION_KEY`, вне БД); без ключа backend не запускается;
  секрет никогда не возвращается API.
- Заголовки авторизации, callback-токены и crumb редактируются до записи в журнал.
- При перенаправлении сохраняются схема, хост и порт. Разрешён также переход
  с HTTP на HTTPS на том же хосте со стандартных портов 80 на 443.
  Журнал скрывает учётные данные и параметры запроса из заголовка `Location`.
- Callback-endpoint публичен (permitAll), авторизация — токен своего ACTIVE-адаптера
  и того же проекта только в режиме CALLBACK:
  401 неверный, 404 неизвестный гейт, 410 терминальный/просроченный, 202 дубликат.
- Retention журнала: первый exchange (TRIGGER) + последние девять.

### REQ-05: Наблюдаемость

- `GET /api/runs/{runId}/external-gates` — все попытки; с `nodeExecutionId` — только
  выбранная попытка узла. `/executions/{id}/exchanges` — журнал с сохранёнными,
  замаскированными и при необходимости обрезанными телами запросов и ответов.
- Аудит: `external_gate_opened/resolved/timed_out/delivery_unknown/dispatch_retried`;
  исходящие webhook-события `EXTERNAL_GATE_WAITING/RESOLVED`.
- `DELIVERY_UNKNOWN` (обрыв триггера после отправки) не повторяется автоматически:
  только ручной Retry после проверки внешней системы (`POST .../retry-dispatch`).

### REQ-06: Контекст рана в параметрах

Триггер передаёт только явно настроенные параметры YAML. `${repositories}` содержит URL и рабочие ветки —
внешняя система проверяет изменения этого рана, а не дефолтную ветку. Платформа пушит
рабочую ветку в remote при входе в узел `external_gate`, до запуска внешней job —
до terminal-узла (publish) ветки в remote не существует, а внешняя job получает только
её имя. Пуш force и идемпотентен: имя ветки при старте рана гарантированно свободно
на remote (ветка принадлежит рану), поэтому повторный прогон узла после rework-отката
воркспейса просто обновляет её.


## Провайдеры

### jenkins (референсный)

Триггер `buildWithParameters` (+crumb) → queue→build поллинг → evidence
(артефакт `hgsdlc-gate-result.json` → testReport → console) → callback
`{gate_id, building, result}`. SUCCESS — успех; FAILURE/UNSTABLE — бизнес-отказ
(rework); ABORTED/NOT_BUILT/неизвестное — техническая ошибка (failure-узел).

### gitlab

Pipelines API v4, аутентификация `PRIVATE-TOKEN` (секрет адаптера — access
token). Триггер `POST /projects/:id/pipeline` c переменными (ref +
явно заданные `request.parameters` / `project.variables`); поллинг `GET /pipelines/:pid`; отмена —
`POST /pipelines/:pid/cancel`. Evidence двухпроходный: сначала jobs-список
пайплайна, затем у упавшего job — артефакт `hgsdlc-gate-result.json` и trace.
Статусы: `success` — успех; `failed` — бизнес-отказ; `canceled/skipped` и
неизвестные — техническая ошибка. Provider-specific callback-контракт общий с jenkins
(`{gate_id, building, result}`); для evidence GitLab принимает `pipeline_id` и
`pipeline_url`. Переданный `HGSDLC_CALLBACK_URL` указывает на отдельный generic
контракт `{status, details}`; `details` сохраняются в журнале, но не входят в
step-summary. Контекст передаётся явно настроенными body-параметрами
(`${gate.callback_url}` обязателен в CALLBACK) — GitLab не
пробрасывает заголовки триггера в job.

Конфигурация:

```yaml
connection: { baseUrl }
project: { id, ref, variables: {...} }   # id — число или namespace/project
# completion_mode и интервалы задаются полями адаптера, а не YAML
```
