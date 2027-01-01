---
key: capabilities/integrations/webhooks-external-api
title: External API и webhooks
group: Интеграции
order: 25
status: implemented
last_updated: 2026-12-31
id: INT-001
domain: integrations
---

# External API и webhooks

Подключите HG SDLC к CI или системе задач: внешняя система сможет запускать сценарии, а платформа — сообщать ей о ходе работы. Для запуска по API используются ключи доступа, для уведомлений о событиях — исходящие webhooks.

## Кто участвует

- HG SDLC отправляет события на настроенные адреса исходящих уведомлений.
- `ADMIN` управляет ключами API; пользователи с правом изменения настроек проекта управляют его webhooks.

## External API

Выберите ключ под задачу. Для CI с заранее известными проектом и сценарием достаточно `SYSTEM`. Для работы от имени пользователя через HTTP или MCP нужен `USER`.

1. В настройках API-ключей задайте имя, будущую дату окончания и хотя бы один проект. Для `USER` выберите активного пользователя. Его текущие права и назначения ограничивают действия внутри выбранных проектов. Общий каталог показывает опубликованные сценарии, навыки, субагентов и глобальные шаблоны правил (`kind=template`).
2. Сразу сохраните секрет в хранилище клиента. Передавайте `Authorization: ApiKey <секрет>` по HTTPS. Ключ показывается один раз. Чтобы отключить интеграцию, отзовите его. Для смены исполнителя или типа выпустите другой ключ.
3. Для MCP установите пакет `hg-mcp` (Python 3.11+) и укажите клиенту команду `hg-mcp` с транспортом stdio. Передайте процессу адрес HG без пути API в `HG_BASE_URL` и секрет `USER` в `HG_API_KEY`. Проверить список инструментов можно без подключения. Запросите `list_projects` для проверки доступа. [Настройка MCP](../../../../../tools/hg-mcp/README.md).

### Прямой вызов из CI

Задайте UUID проекта в `PROJECT_ID` и каноническое имя сценария в `FLOW`. Задайте новый UUID в `REQUEST_ID` на одну операцию и сохраните его до получения результата. Пример использует `curl` и `jq`. Передавайте секрет из хранилища CI при выключенной трассировке команд.

```sh
# HG_BASE_URL, HG_API_KEY, PROJECT_ID, FLOW, REQUEST_ID
payload=$(jq -nc --arg project "$PROJECT_ID" --arg flow "$FLOW" \
  '{project_id:$project,flow_canonical_name:$flow,feature_request:"Validate the release branch"}')
run_id=$(curl --fail-with-body --silent --show-error \
  -H "Authorization: ApiKey $HG_API_KEY" \
  -H "Idempotency-Key: $REQUEST_ID" -H 'Content-Type: application/json' \
  --data-binary "$payload" "$HG_BASE_URL/api/external/v1/runs/launch" | jq -er '.run_id') || exit 1
curl --fail-with-body --silent --show-error -H "Authorization: ApiKey $HG_API_KEY" \
  "$HG_BASE_URL/api/external/v1/runs/$run_id"
```

У `SYSTEM` ответ запуска (201) содержит только `run_id`. По известному ID запуска в разрешённом проекте доступны `run_id` и `status`. У `USER` запуск возвращает карточку созданного запуска. В `get_run` доступны попытки и текущий гейт. Источник запуска — `external_api`. В аудите запуска и журнале действий можно сверить исполнителя, ID ключа и автора выпуска.

### Маршруты и права

MCP предоставляет 24 инструмента с ключом `USER`. В столбце «Ключ» указаны типы ключей для прямого HTTP. Схемы запросов и ответов приведены в [OpenAPI](../../../../spec/external-api/openapi.yaml). Для действий в проекте нужны права на конкретный объект и действие, в том числе назначенная роль при ревью.

| Инструмент MCP | HTTP после `/api/external/v1` | Ключ |
|---|---|---|
| `list_projects` | `GET /projects` | `USER` |
| `list_flows` | `GET /flows` | `USER` |
| `list_skills` | `GET /skills` | `USER` |
| `list_subagents` | `GET /subagents` | `USER` |
| `list_rules` | `GET /rules` | `USER` |
| `start_run` | `POST /runs/launch` | `USER`, `SYSTEM` |
| `list_runs` | `GET /projects/{project_id}/runs` | `USER` |
| `get_run` | `GET /runs/{run_id}` | `USER`, `SYSTEM` |
| `cancel_run` | `POST /runs/{run_id}/cancel` | `USER` |
| `list_run_events` | `GET /runs/{run_id}/events` | `USER` |
| `get_log` | `GET /runs/{run_id}/nodes/{node_execution_id}/log` | `USER` |
| `list_gate_inbox` | `GET /gates/inbox` | `USER` |
| `get_gate` | `GET /gates/{gate_id}` | `USER` |
| `get_artifact` | `GET /gates/{gate_id}/artifacts/{artifact_version_id}/download` | `USER` |
| `list_gate_changes` | `GET /gates/{gate_id}/changes` | `USER` |
| `get_gate_diff` | `GET /gates/{gate_id}/diff` | `USER` |
| `submit_input` | `POST /gates/{gate_id}/submit-input` | `USER` |
| `answer_clarification` | `POST /gates/{gate_id}/answer-clarification` | `USER` |
| `approve` | `POST /gates/{gate_id}/approve` | `USER` |
| `request_rework` | `POST /gates/{gate_id}/request-rework` | `USER` |
| `start_review` | `POST /gates/{gate_id}/start-review` | `USER` |
| `list_review_comments` | `GET /gates/{gate_id}/review-comments` | `USER` |
| `add_review_comment` | `POST /gates/{gate_id}/review-comments` | `USER` |
| `submit_review_decision` | `POST /gates/{gate_id}/review-decision` | `USER` |

### Как провести запуск до решения

1. В `start_run` укажите `project_id` (поле `id` из `list_projects`), `flow_canonical_name` из `list_flows` и описание задачи `feature_request`. Для проверки хода работы вызывайте `get_run`, затем `list_run_events` или `get_log` с идентификатором нужной попытки.
2. Найдите назначение в `list_gate_inbox` и откройте `get_gate`. Проверьте `allowed_actions` и `gate_version`. Для `submit_input` скопируйте ключи и пути из `input.contracts`, укажите `scope=run` и один из вариантов `text` или `content_base64`. Для `answer_clarification` сверьте ответы с `clarification.original_form`.
3. Перед решением [проверьте файлы гейта](../artifacts/workspace-code-artifacts.md). Для `approve` передайте массив `reviewed_artifact_version_ids`, включая `[]` при отсутствии файлов. При `request_rework` укажите инструкцию и `keep_changes`. Значение `false` может привести к потере правок.
4. Для ролевого ревью `start_review` открывает цикл с первым решением. Из `list_gate_changes` возьмите путь и `review_head_sha` репозитория для `get_gate_diff`. Для файлов запуска укажите пустую строку вместо SHA. Для изменений рабочей копии и файлов запуска передайте `expected_gate_version`. Перед комментарием проверьте выделенный текст и версию слота. Для голоса используйте текущую версию цикла и назначенную роль. После `submit_review_decision` могут оставаться незаполненные роли.
5. Для команд гейта `202 Accepted` подтверждает приём команды в очередь. Исполнитель ещё может её отклонить. Снова прочитайте `get_gate` и `get_run`. Ответ `200` на комментарий, уточнение или голос подтверждает соответствующее действие. Проверяйте состояние запуска отдельно.

### Повторы и потерянные ответы

Каждый POST во внешнем API требует `Idempotency-Key` в формате UUID. Пока квитанция действует, повторяйте запрос с тем же API-ключом, UUID, адресом и телом. Для другой команды нужен новый UUID. При конфликте версии перечитайте карточку и заново проверьте файлы и права.

Для остановки вызовите `cancel_run` с UUID запуска в `run_id`. Нужны доступ ключа к проекту и право пользователя управлять запуском. HTTP 200 возвращает текущий статус `CANCELLED`, `COMPLETED` или `FAILED`. При HTTP 202 (`STOPPING`) и при потере ответа проверьте `get_run` с тем же ID. MCP отправляет отмену ровно один раз.

Для остальных команд MCP может повторить отправку один раз внутри вызова с тем же UUID. При `OUTCOME_UNKNOWN` сначала проверьте `list_runs`, `get_run`, `get_gate` или `list_review_comments`. Новый вызов MCP создаст другую команду. Если результат по-прежнему неизвестен, передайте проверку оператору.

### Переход на типизированные ключи

Перед обновлением составьте список интеграций по именам ключей и проектам. Миграция отзывает все прежние ключи, в том числе истёкшие без даты отзыва. Старые даты отзыва и авторство запусков сохраняются. После обновления войдите в интерфейс, выпустите ключи нужного типа, замените секреты прямых клиентов, CI и MCP. Проверьте список проектов для `USER`, запуск и статус в разрешённом проекте, сверив автора и ID ключа с журналом. Для отключения MCP удалите запись клиента и отзовите его ключ. [Порядок отката](../../../../spec/api_keys/design.md#rollback).

## Исходящие webhooks

1. В настройках проекта откройте «Вебхуки», создайте адрес получателя и выберите событие и параметры аутентификации.
2. Включите исходящие webhooks для этого проекта. По умолчанию они выключены.
3. При событии запуска система вызывает только адреса этого проекта, подходящие под тип события.
4. Результат доставки появляется в истории запуска. Выключение webhooks прекращает только отправку уведомлений; ручные и внешние гейты продолжают работать.

Получатели выбираются по проекту и событию в момент отправки, в том числе для уже созданных запусков. При запуске сценария их выбирать не нужно.

## Что учесть

- Неверный или отозванный ключ API отклоняется до выполнения действия.
- Ошибка получателя уведомления не изменяет уже зафиксированный статус запуска.
- Секреты webhook/API не возвращаются в открытом виде в обычных ответах API чтения.
- При переходе на настройки проектов старые конфигурации исходящих webhooks и их история доставок удаляются.

## Где найти

- Ключи API: `/api/settings/api-keys`.
- Настройка webhooks: `/api/projects/{projectId}/webhooks/settings` и `/api/projects/{projectId}/webhooks/outbound`.
- История доставок запуска: `/api/runs/{runId}/outbound-records`.

## Подробнее

- [Запуск сценария](../execution/run-launch.md)
- [Жизненный цикл запуска](../../../../spec/execution/run_lifecycle/spec.md)
- [API Keys](../../../../spec/api_keys/spec.md)
- [Webhooks](../../../../spec/webhooks/spec.md)
