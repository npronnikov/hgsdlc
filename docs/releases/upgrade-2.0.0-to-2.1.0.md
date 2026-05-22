# Обновление HG SDLC с 2.0.0 до 2.1.0

> **Важно.** Обновление минорное и выполняется in-place. Все changesets
> `090`–`098` аддитивны: создаются новые таблицы, колонки, индексы и
> sequence, объекты схемы 2.0.0 не удаляются и не переименовываются,
> legacy-таблица `gate_chat_messages` сохраняется. Старт 2.0.0 на
> мигрированной БД благодаря этому технически возможен, но не
> тестировался; официально поддерживаемый откат — восстановление
> резервной копии.

Обзор возможностей и несовместимостей приведён в
[примечаниях к выпуску 2.1.0](./release-notes-2.1.0.md).

## Область применимости

Инструкция предназначена для обновления существующей инсталляции HG SDLC
2.0.0 с PostgreSQL и сохраняемым каталогом рабочих областей. Она не
предполагает конкретного способа доставки артефактов, управления
процессами или настройки reverse proxy.

Все команды выполняются от учётной записи с доступом только к нужной
инсталляции. Значения в угловых скобках необходимо заменить до начала
работ.

Если используется промежуточная сборка между 2.0.0 и 2.1.0, сравните её
таблицу `databasechangelog` с релизной: часть изменений уже могла быть
применена. Не удаляйте записи Liquibase и не запускайте SQL changesets
вручную.

## Что потребует простоя

Период недоступности начинается до остановки backend и заканчивается
после приёмочных проверок. В это время нельзя создавать запуски,
отвечать на gate и изменять каталог или настройки. Выполняются:

- остановка внешних writers (schedules, webhooks, внешние REST-клиенты);
- резервное копирование PostgreSQL, workspace и конфигурации;
- замена backend и frontend артефактов;
- применение Liquibase changelog `090`–`098` при первом старте backend;
- проверка миграций и базовые smoke tests.

Миграции только создают объекты, поэтому окно короткое; дополнительное
время может занять разовый перенос истории gate-чатов
(`092-backfill-gate-chat`) на большом объёме данных.

Отдельно учтите: первый проход автоматической очистки workspace
выполняется в течение часа после старта backend 2.1.0 и удаляет
содержимое workspace терминальных запусков без активности старше 3 дней
(метаданные `.hgsdlc` сохраняются). Если исторические workspace нужны,
поднимите `runtime.workspace_retention_days_terminal` до первого старта
backend 2.1.0 или осознанно примите удаление — копия из раздела
резервного копирования остаётся в архиве.

## 1. Подготовка

Зафиксируйте состояние инсталляции: build/tag backend и frontend 2.0.0,
команды остановки и запуска, параметры подключения к PostgreSQL, пути к
конфигурации и credentials, используемые coding agents и их launch
commands, интеграции SCM, schedules и внешние REST-клиенты.

Сохранённый workspace root:

```sql
SELECT setting_key, setting_value
FROM system_settings
WHERE setting_key = 'runtime.workspace_root';
```

Если строка отсутствует или пуста, backend использует `/tmp/workspace`.

Исключите активную запись: запретите новые ручные, внешние и
запланированные запуски и проверьте состояния:

```sql
SELECT status, count(*) AS run_count
FROM runs
GROUP BY status
ORDER BY status;
```

Перед копированием workspace не должно оставаться runs в состояниях
`CREATED`, `RUNNING`, `QUEUED`, `WAITING_GATE`, `HUMAN_TAKEOVER`,
`WAITING_PUBLISH` или `PUBLISH_FAILED`. Завершите либо отмените их по
принятой процедуре; не меняйте status прямым SQL.

Проверьте свободное место: его должно хватать на полный дамп PostgreSQL,
копию workspace и старые и новые артефакты одновременно.

### Затронутые внешние REST-клиенты

Проверьте клиентов, которые:

- читают весь список запусков проекта через
  `GET /api/projects/{projectId}/runs`: параметр `limit` (по умолчанию
  10) теперь ограничивает выдачу; для полного списка клиент должен
  передавать `limit` явно либо использовать пагинацию;
- анализируют `launch_source` запусков: автоматические запуски теперь
  помечаются `schedule`, `external_api`, `benchmark` и `flow_debugger`
  вместо маскировки под `run_console`;
- выполняют параллельные approve/retry или старт публикации: второй
  запрос теперь отклоняется с 400/409 вместо молчаливой двойной
  публикации;
- работают с debug-режимом: `POST /api/runs` с `debug_mode=true`
  форсирует publish_mode=branch и серверный work_branch, а
  `GET /api/settings/publish-modes?context=debug` возвращает branch
  вместо local.

Полный перечень — в разделе «Несовместимые изменения» примечаний к
выпуску 2.1.0.

## 2. Резервное копирование

Копии создаются только после полной остановки writers. Используйте
существующий защищённый способ передачи пароля PostgreSQL (`.pgpass`
или `PGPASSWORD` из secret store); не помещайте пароль в историю shell.

```bash
export HGSDLC_BACKUP_DIR="<existing-writable-backup-directory>"
export HGSDLC_WORKSPACE_ROOT="<runtime.workspace_root>"
export PGHOST="<postgres-host>"
export PGPORT="<postgres-port>"
export PGDATABASE="<postgres-database>"
export PGUSER="<postgres-user>"
```

Убедитесь, что каталог backup существует, доступен на запись и не
находится внутри `${HGSDLC_WORKSPACE_ROOT}`.

Дамп PostgreSQL и проверка чтения:

```bash
pg_dump \
  --format=custom \
  --file="${HGSDLC_BACKUP_DIR}/hgsdlc-2.0.0-before-2.1.0.dump"

pg_restore \
  --list \
  "${HGSDLC_BACKUP_DIR}/hgsdlc-2.0.0-before-2.1.0.dump" \
  >/dev/null
```

Копия workspace (backend остановлен) и проверка архива:

```bash
tar \
  --create \
  --gzip \
  --file="${HGSDLC_BACKUP_DIR}/hgsdlc-workspaces-2.0.0-before-2.1.0.tar.gz" \
  --directory="$(dirname "${HGSDLC_WORKSPACE_ROOT}")" \
  "$(basename "${HGSDLC_WORKSPACE_ROOT}")"

tar \
  --list \
  --gzip \
  --file="${HGSDLC_BACKUP_DIR}/hgsdlc-workspaces-2.0.0-before-2.1.0.tar.gz" \
  >/dev/null
```

Сохраните конфигурацию, переменные окружения, credentials Git/SCM, agent
settings, service definitions и артефакты 2.0.0. Зафиксируйте размеры и
checksums обоих архивов:

```bash
ls -lh \
  "${HGSDLC_BACKUP_DIR}/hgsdlc-2.0.0-before-2.1.0.dump" \
  "${HGSDLC_BACKUP_DIR}/hgsdlc-workspaces-2.0.0-before-2.1.0.tar.gz"

sha256sum \
  "${HGSDLC_BACKUP_DIR}/hgsdlc-2.0.0-before-2.1.0.dump" \
  "${HGSDLC_BACKUP_DIR}/hgsdlc-workspaces-2.0.0-before-2.1.0.tar.gz"
```

Не продолжайте, если дамп или архив не читается.

## 3. Установка и первый запуск 2.1.0

1. Установите backend и frontend артефакты 2.1.0 и проверьте checksums.
2. Сохраните прежние параметры подключения к БД и
   `runtime.workspace_root`.
3. Убедитесь, что backend имеет Java 21 и доступ к coding agent binaries
   этой инсталляции.
4. Пока не запускайте frontend, внешние инициаторы и schedules.
5. Запустите один экземпляр backend 2.1.0 и непрерывно следите за логом
   старта.
6. Дождитесь завершения Liquibase и успешного старта приложения.

Liquibase применит changesets из файлов `090`–`098`, включая два только
для PostgreSQL: `090-audit-event-sequence-bump` и
`092-backfill-gate-chat`. Не запускайте несколько экземпляров backend
для ускорения миграции.

Если Liquibase сообщает об ошибке:

- оставьте внешнюю запись выключенной;
- сохраните полный лог и имя changeset;
- не удаляйте lock или запись `databasechangelog` без анализа причины
  (для `092-backfill-gate-chat` ручной повтор может продублировать
  перенесённые сообщения);
- если исправление невозможно в пределах окна, выполните откат из
  раздела ниже.

## 4. Проверка миграций БД

История Liquibase — ожидается 11 строк с `EXECTYPE = 'EXECUTED'`:

```sql
SELECT id, author, dateexecuted, exectype
FROM databasechangelog
WHERE id ~ '^(090|091|092|093|094|095|096|097|098)'
ORDER BY orderexecuted;
```

Новые таблицы — запрос должен вернуть шесть строк:

```sql
SELECT table_name
FROM information_schema.tables
WHERE table_schema = 'public'
  AND table_name IN (
    'assistant_conversations',
    'assistant_chat_messages',
    'gate_conversation_link',
    'assistant_proposals',
    'run_workspace_cleanup_log',
    'server_metric_samples'
  )
ORDER BY table_name;
```

Новые колонки `runs` — ожидается две строки:

```sql
SELECT column_name
FROM information_schema.columns
WHERE table_schema = 'public'
  AND table_name = 'runs'
  AND column_name IN ('launch_params_json', 'model_resolution_json');
```

Sequence аудита и индекс времени (`090`, `091`):

```sql
SELECT to_regclass('public.audit_event_seq')           AS audit_sequence,
       to_regclass('public.idx_audit_events_event_time') AS audit_time_index;
```

Оба значения должны быть не `NULL`. Колонка `audit_events.sequence_no`
получает DEFAULT `nextval('audit_event_seq')`; значения `sequence_no`
теперь глобально монотонные, порядок событий внутри run сохраняется.

Changeset `092-backfill-gate-chat` один раз переносит историю
`gate_chat_messages` в GATE-диалоги `assistant_conversations`; гейты,
для которых не резолвится владелец, пропускаются. Сама legacy-таблица
не удаляется.

## 5. Послемиграционная настройка

Всё перечисленное опционально; defaults рассчитаны на типовую
инсталляцию.

- **Модель по умолчанию.** Настройка `runtime.default_coding_model`
  (страница «Настройки», раздел «Настройки рантайма», поле «Модель по
  умолчанию») задаёт модель для запусков, если `run_model` не выбран
  явно. Если не задана — первая модель каталога агента.
- **Очистка workspace и метрики.** Раздел «Состояние сервера»
  объединяет шесть настроек: `runtime.workspace_retention_days_terminal`
  (3), `runtime.workspace_retention_days_active` (10),
  `runtime.disk_min_free_gb` (10), `runtime.workspace_cleanup_cron`
  (`0 0 * * * *`), `runtime.server_metric_interval_seconds` (10) и
  `runtime.server_metric_retention_days` (7). Очистка необратимо
  удаляет содержимое workspace (метаданные `.hgsdlc` сохраняются): для
  долгоживущих run в `WAITING_GATE`/`RUNNING` поднимите retention с
  запасом — по умолчанию workspace run без активности удаляется через
  10 дней. Прежняя секция «Очистка системы» из настроек удалена;
  `POST /api/runs/purge` сохранён.
- **Ассистент.** Чату с coding agent нужен установленный на сервере
  CLI-агент (claude/qwen/gigacode/codex/opencode); агент берётся из
  `runtime.coding_agent` (по умолчанию qwen). Сессии ассистента делят
  лимит `runtime.acp_max_live_processes` (4) с запусками; собственный
  лимит — `runtime.assistant_max_sessions` (2). Если поднимаете
  `runtime.assistant_turn_timeout_seconds` (600) выше 660, синхронно
  увеличьте `spring.mvc.async.request-timeout`. История чатов
  ассистента хранится `assistant.chat.retention-days` (30; 0 — вечно).
- **Русский интерфейс.** Локаль RU/EN переключается полем «Язык
  интерфейса» (раздел «Настройки рантайма») и применяется без
  перезагрузки; при русском языке браузера RU включается автоматически.

## 6. Приёмочная проверка

Запускайте компоненты и интеграции постепенно.

1. Проверьте health backend:

   ```bash
   curl -fsS <backend-base-url>/actuator/health
   ```

   Ожидается `UP`.

2. Проверьте release metadata (эндпоинт требует аутентификацию):

   ```bash
   TOKEN=$(curl -fsS -X POST <backend-base-url>/api/auth/login \
     -H 'Content-Type: application/json' \
     -d '{"username":"<username>","password":"<password>"}' \
     | python3 -c 'import json,sys; print(json.load(sys.stdin)["token"])')

   curl -fsS -H "Authorization: Bearer ${TOKEN}" \
     <backend-base-url>/api/system/version
   ```

   Для официально упакованных релизных артефактов ожидаются
   `version: 2.1.0`, `nightly: false` и commit SHA релизной сборки
   (см. раздел «Перед выпуском» в примечаниях к выпуску 2.1.0).

3. Запустите frontend, проверьте login, список проектов, каталог и
   настройки.
4. Выполните короткий smoke run без publication. Создание запуска flow
   с AI-нодами обращается к каталогу моделей агента (preflight): coding
   agent на сервере должен отвечать, иначе запуск не создаётся (503
   `CODING_AGENT_MODEL_CATALOG_UNAVAILABLE`). В панели узла проверьте
   вкладку «Лог»: при наличии stderr у попытки появляется
   переключатель Stdout/Stderr.
5. Откройте окно ассистента (плавающая кнопка) и отправьте первый
   запрос.
6. Проверьте график загрузки сервера в разделе «Состояние сервера»:
   первые сэмплы появляются примерно через 10 секунд после старта
   backend.
7. На терминальном прогоне нажмите «Повторить запуск» и убедитесь, что
   форма заполнилась параметрами исходного прогона.
8. Если учётной записи доступна страница `/flow-debug` (ADMIN,
   FLOW_CONFIGURATOR), откройте её и убедитесь, что список отладочных
   запусков работает.
9. Если используются publication или schedules, выполните один
   контролируемый запуск каждой возможности: проверьте выбранные
   репозитории, branch overrides и результат публикации.
10. Включите внешние инициаторы runs, schedules и webhooks и наблюдайте
    за логами в течение согласованного периода.

Если frontend показывает старый интерфейс, очистите кеш внешнего proxy
для HTML shell и выполните полную перезагрузку страницы.

## Откат на 2.0.0

Откат выполняется, если Liquibase не завершился, проверка данных не
прошла или smoke run выявил блокирующую проблему. Поддерживаемый путь —
полное восстановление pre-upgrade backup; старт 2.0.0 на мигрированной
БД возможен (миграции аддитивны), но не тестировался и не является
поддерживаемой процедурой. Восстановление удалит данные, созданные
после снятия копии (runs, чаты ассистента, настройки, файлы workspace);
при необходимости расследования сначала сохраните отдельную копию
состояния после неудачного обновления.

Порядок:

1. Остановите frontend, backend 2.1.0 и все внешние writers; сохраните
   диагностические логи.
2. Восстановите дамп в проверенную пустую PostgreSQL database (надёжнее,
   чем поверх схемы 2.1.0: новые таблицы `assistant_*`,
   `server_metric_samples` и другие в архиве 2.0.0 отсутствуют):

   ```bash
   pg_restore \
     --clean \
     --if-exists \
     --no-owner \
     --dbname="${PGDATABASE}" \
     "${HGSDLC_BACKUP_DIR}/hgsdlc-2.0.0-before-2.1.0.dump"
   ```

3. Переместите измененный workspace в диагностический путь, не удаляя
   его, затем распакуйте архив:

   ```bash
   mv \
     "${HGSDLC_WORKSPACE_ROOT}" \
     "${HGSDLC_WORKSPACE_ROOT}.failed-2.1.0-$(date -u +%Y%m%dT%H%M%SZ)"

   tar \
     --extract \
     --gzip \
     --file="${HGSDLC_BACKUP_DIR}/hgsdlc-workspaces-2.0.0-before-2.1.0.tar.gz" \
     --directory="$(dirname "${HGSDLC_WORKSPACE_ROOT}")"
   ```

4. Восстановите конфигурацию, secrets и артефакты 2.0.0.
5. Запустите один backend 2.0.0, проверьте health и Liquibase history,
   затем frontend. Повторите базовые smoke checks и включите внешние
   writers.

## Диагностика

### Smoke run возвращает 503 CODING_AGENT_MODEL_CATALOG_UNAVAILABLE

Каталог моделей coding agent недоступен: агент не установлен на сервере,
не запускается или не отвечает. Проверьте `runtime.coding_agent`,
установку CLI-агента и его launch command; повторите запуск после
восстановления доступа агента.

### «Повторить запуск» заполнил форму частично

Prefill предупреждает о недоступных элементах исходника (проект, flow,
hooks, publish mode). Проверьте, что сущности существуют и доступны
учётной записи; недоступные поля заполняются вручную.

### Повторный прогон 092-backfill-gate-chat

Не удаляйте запись `databasechangelog` и не запускайте changeset вручную:
повторный перенос сообщений легаси gate-чатов не дедуплицирован и может
создать дубликаты. Сохраните лог и состояние `databasechangelog` для
анализа.

### Liquibase сообщает checksum mismatch

Не выполняйте `clearCheckSums` автоматически. Убедитесь, что используется
неизмененный релизный артефакт и ранее применённые changelog-файлы не
редактировались локально. Сохраните `databasechangelog` и лог ошибки для
анализа.
