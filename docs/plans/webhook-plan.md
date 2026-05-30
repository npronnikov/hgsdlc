# Webhook System — Implementation Plan

## Принцип работы

Хуки привязаны к **запуску (run)**, не к флоу.

- **Исходящие (outbound)** — событие ЖЦ задаётся в самом справочнике outbound hook. При запуске пользователь выбирает список хуков. Когда событие наступает, рантайм асинхронно (fire-and-forget) шлёт стандартизированный объект на URL хука и записывает результат в `outbound_hook_record`.
- **Входящие (inbound)** — внешняя система (Jenkins) делает POST на `{inbound_hook_url}` с телом `{runId, value/payload}`. Hook определяется по `{name}` в URL. Система делает UPSERT в `run_inbound_hook` по ключу идемпотентности `(run_id, hook_id)`.

---

## Схема данных (5 таблиц)

```
outbound_hook                        inbound_hook
─────────────────────────────        ──────────────────────────
id UUID PK                           id UUID PK
name VARCHAR UNIQUE                  name VARCHAR UNIQUE
display_name VARCHAR                 display_name VARCHAR
url VARCHAR                          require_api_key BOOLEAN
method VARCHAR   (POST/GET/PUT)      created_at TIMESTAMP
event VARCHAR  ← один WebhookEvent
token VARCHAR nullable
created_at TIMESTAMP


run_outbound_hook                    run_inbound_hook
─────────────────────────────        ────────────────────────────────────
id UUID PK                           id UUID PK
run_id UUID FK → run                 run_id UUID FK → run
hook_id VARCHAR FK → outbound_hook   hook_id VARCHAR FK → inbound_hook
                                     status VARCHAR nullable
                                     value VARCHAR nullable  ← любой текст
                                     payload_json VARCHAR nullable  ← JSON-детали
                                     external_url VARCHAR nullable
                                     finished_at TIMESTAMP nullable
                                     updated_at TIMESTAMP
                                     UNIQUE (run_id, hook_id)


outbound_hook_record  (аудит-лог исходящих вызовов)
───────────────────────────────────────────────────
id UUID PK
run_id UUID
hook_id VARCHAR FK → outbound_hook
event VARCHAR             ← какое событие сработало
payload_json VARCHAR      ← что было отправлено
http_status INT nullable  ← код ответа (null если timeout/ошибка сети)
error VARCHAR nullable
fired_at TIMESTAMP
```

---

## WebhookEvent (ЖЦ run/publish)

В коде уже есть `AuditEvent` (строковые константы в `domain/execution/AuditEvent.java`).  
`WebhookEvent` будет отдельным enum с маппингом на события аудита и статусы run/publish:

| WebhookEvent | Маппинг на AuditEvent / RunStatus |
|---|---|
| `RUN_STARTED` | `AuditEvent.RUN_STARTED` |
| `RUN_COMPLETED` | `AuditEvent.RUN_COMPLETED`; итоговый run завершён после publish pipeline, если он был нужен |
| `RUN_FAILED` | `AuditEvent.RUN_FAILED` |
| `RUN_CANCELLED` | `AuditEvent.RUN_CANCELLED` |
| `GATE_WAITING` | переход в `RunStatus.WAITING_GATE` |
| `GATE_DECIDED` | `AuditEvent.GATE_APPROVED` / `GATE_INPUT_SUBMITTED` |
| `PUBLISH_COMPLETED` | `RunPublishStatus.SUCCEEDED`, финальный `RunStatus.COMPLETED` после `RunPublishService` |
| `PUBLISH_FAILED` | `RunStatus.PUBLISH_FAILED`, audit event `publish_failed` |

Не используем имя `PUBLISHED`, чтобы не смешивать publish run-а с публикацией каталожных сущностей (`Flow/Skill/Rule publication_status`). Для Jenkins-сценария обычно нужен outbound hook на `PUBLISH_COMPLETED` или `RUN_COMPLETED`: первый явно означает, что internal publish pipeline завершился успешно; второй остаётся общим terminal event.

---

## API

### Входящий хук (вызывает Jenkins)

```
POST {inbound_hook_url}
Authorization: ApiKey xxx          ← только если inbound_hook.require_api_key=true
Content-Type: application/json

{
  "runId": "550e8400-...",
  "value": "deployed success",
  "payload": {
    "buildNumber": 42,
    "environment": "prod"
  }
}
```

URL хука в UI: `/api/webhooks/in/{name}` — `name` уникален, используется в URL вместо UUID (читаем для Jenkins-конфига).

`hook_id` в теле не передаётся: backend находит inbound hook по `{name}` из URL.

Если `inbound_hook.require_api_key=true`, receiver использует существующий механизм API keys из раздела Settings → API Keys. Отдельный secret/token в `inbound_hook` не хранится. Если флаг выключен, endpoint доступен без API key, но глобальный `webhooks.inbound.enabled` всё равно должен быть включён.

Логика: UPSERT по `(run_id, hook_id)`, где `hook_id` — найденный по URL inbound hook.

---

### Стандартизированный payload исходящего хука

```json
{
  "event": "RUN_COMPLETED",
  "runId": "550e8400-e29b-...",
  "runStatus": "COMPLETED",
  "flowId": "deploy-pipeline",
  "projectId": "my-project",
  "targetBranch": "main",
  "workBranch": "feature/my-feature",
  "prUrl": "https://github.com/.../pull/42",
  "startedAt": "2026-05-30T11:55:00Z",
  "finishedAt": "2026-05-30T12:00:00Z",
  "triggeredBy": "admin"
}
```

---

## REST endpoints

| Метод | URL | Описание |
|-------|-----|----------|
| GET/POST | `/api/webhooks/outbound` | справочник исходящих хуков |
| GET/PUT/DELETE | `/api/webhooks/outbound/{id}` | управление хуком |
| GET/POST | `/api/webhooks/inbound` | справочник входящих хуков |
| GET/PUT/DELETE | `/api/webhooks/inbound/{id}` | управление хуком |
| GET/PUT | `/api/webhooks/settings` | глобальные настройки |
| POST | `/api/webhooks/in/{name}` | receiver для внешней системы |
| GET | `/api/runs/{runId}/inbound-hooks` | входящие значения для run |
| GET | `/api/runs/{runId}/outbound-records` | лог исходящих вызовов для run |

---

## Глобальные настройки хуков

Используем существующую таблицу `system_settings` (key-value, `SystemSettingStore.upsert()`):

| Ключ | Тип | Значение по умолчанию |
|------|-----|----------------------|
| `webhooks.inbound.enabled` | boolean | `false` |
| `webhooks.outbound.enabled` | boolean | `false` |

URL входящего хука — не хранится, вычисляется в UI: `{baseUrl}/api/webhooks/in/{hook.name}`.

---

## Миграции

| Файл | Содержимое |
|------|------------|
| `061-webhook-hooks.sql` | `outbound_hook`, `inbound_hook` |
| `062-run-hooks.sql` | `run_outbound_hook`, `run_inbound_hook`, `outbound_hook_record` |

---

## Доменный слой (`domain/webhook/`)

- `WebhookEvent` enum (10 значений, см. выше)
- `OutboundHookEntity`
- `InboundHookEntity`
- `RunOutboundHookEntity`
- `RunInboundHookEntity`
- `OutboundHookRecordEntity`

---

## Application layer (`application/webhook/service/`)

| Сервис | Ответственность |
|--------|----------------|
| `HookManagementService` | CRUD outbound/inbound справочников + настройки |
| `HookDispatchService` | Async fire-and-forget + запись в `outbound_hook_record` |
| `HookReceiverService` | Обработка входящего запроса, проверка API key при `require_api_key=true`, UPSERT `run_inbound_hook` |

---

## Точки интеграции с рантаймом

| Место в коде | WebhookEvent |
|-------|---------|
| `RunLifecycleService.startRun()` | `RUN_STARTED` |
| `RunLifecycleService.cancelRun()` | `RUN_CANCELLED` |
| `PublishPipelineTxService.markRunWaitingPublish()` | `WAITING_PUBLISH` |
| `PublishPipelineTxService.markPublishRunning()` | `PUBLISH_STARTED` |
| `PublishPipelineTxService.markPublishCompleted()` | `PUBLISH_COMPLETED`, `RUN_COMPLETED` |
| `PublishPipelineTxService.markPublishFailed()` | `PUBLISH_FAILED` |
| `RunStateTxService.completeRun()` для terminal failed/local cases | `RUN_COMPLETED` / `RUN_FAILED` |
| `RunStepService` — провал | `RUN_FAILED` |
| `HumanApprovalNodeExecutor` / `HumanInputNodeExecutor` | `GATE_WAITING` |
| `GateDecisionService` | `GATE_DECIDED` |

При создании запуска (`CreateRunCommand`) передаются `hookId[]` → сохраняются в `run_outbound_hook`. Событие берётся из `outbound_hook.event`.

Extend `CreateRunCommand` → `List<RunOutboundHookEntry> outboundHooks` (record: hookId).

---

## Frontend

### Страница настроек — вкладка "Webhooks"

**Outgoing hooks:** таблица (id, name, event, URL, method, token masked) + форма  
**Incoming hooks:** таблица (id, name, requireApiKey) + форма. `requireApiKey` означает проверку через существующие API keys.  
**Настройки:** два toggle — inbound enabled / outbound enabled (через `SystemSettingStore`, ключи `webhooks.inbound.enabled` / `webhooks.outbound.enabled`). URL входящего хука — info-строка, не редактируется.

---

### `RunLaunch.jsx` — выбор исходящих хуков

Динамический список outbound hooks из справочника. Событие уже задано в самом outbound hook.
Кнопка "Add hook". Передаётся как `outbound_hooks: [{hook_id}, ...]`.

Также через: `ExternalRuntimeController`, `RunScheduleController`.

---

### `RunConsole.jsx` — секция "Hooks"

- Входящие: таблица (hook name, value, updated_at) — данные из `/runs/{runId}/inbound-hooks`
- Исходящие (опционально): лог из `/runs/{runId}/outbound-records`
- Polling каждые 5 с пока run активен

---

## Последовательность реализации

- [ ] 1. Миграции 061, 062
- [ ] 2. `WebhookEvent` enum + 5 доменных сущностей
- [ ] 3. `RunOutboundHookEntry` record, расширить `CreateRunCommand` (`hookId`, без `event`)
- [ ] 4. JPA-репозитории + persistence-адаптеры
- [ ] 5. `HookManagementService` (CRUD + настройки)
- [ ] 6. `HookDispatchService` (async HTTP + запись record)
- [ ] 7. `HookReceiverService` (UPSERT run_inbound_hook)
- [ ] 8. Интеграция dispatch в lifecycle/step/gate executors
- [ ] 9. `WebhookSettingsController` (CRUD REST)
- [ ] 10. `HookReceiverController` (публичный endpoint)
- [ ] 11. Расширить `RuntimeController` — inbound-hooks + outbound-records
- [ ] 12. Прокинуть `outbound_hooks` через ExternalRuntimeController и RunScheduleController
- [ ] 13. Frontend: вкладка Webhooks в настройках
- [ ] 14. Frontend: `RunLaunch.jsx` — выбор outbound hooks
- [ ] 15. Frontend: `RunConsole.jsx` — секция Hooks
