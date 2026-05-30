# Webhook System — Implementation Plan

## Overview

Система вебхуков с двумя направлениями:
- **Исходящие (outbound)** — рантайм асинхронно вызывает внешние URL при наступлении событий жизненного цикла флоу
- **Входящие (inbound)** — внешние системы (Jenkins, CI) делают POST и передают данные обратно в систему; данные привязываются к конкретному запуску

---

## Миграции

| Файл | Содержимое |
|------|------------|
| `061-webhooks.sql` | `webhook_outbound` + `webhook_inbound` |
| `062-webhook-inbound-records.sql` | `webhook_inbound_record` |
| `063-run-selected-webhooks.sql` | колонка `selected_outbound_webhook_ids_json` на таблице `run` |

### Схема таблиц

```sql
-- webhook_outbound
id UUID PK
name VARCHAR
url VARCHAR
http_method VARCHAR        -- POST / GET / PUT
events VARCHAR             -- JSON array: ["FLOW_COMPLETED","GATE_WAITING"]
token VARCHAR nullable     -- Bearer-токен для target URL (опционально)
enabled BOOLEAN
created_at TIMESTAMP

-- webhook_inbound
id UUID PK
name VARCHAR
secret_key UUID UNIQUE     -- фигурирует в URL /api/webhooks/in/{secretKey}
require_api_key BOOLEAN    -- если true → валидируем X-Api-Key header (существующий ApiKeyEntity)
enabled BOOLEAN
created_at TIMESTAMP

-- webhook_inbound_record
id UUID PK
run_id UUID
webhook_inbound_id UUID FK
values_json VARCHAR        -- JSON: [{"name":"jenkins","value":"deployed success"}]
received_at TIMESTAMP
```

---

## Доменный слой (`domain/webhook/`)

- `WebhookEvent` (enum): `FLOW_STARTED`, `FLOW_COMPLETED`, `FLOW_FAILED`, `FLOW_CANCELLED`, `GATE_WAITING`, `GATE_DECIDED`
- `WebhookOutboundEntity` — JPA-сущность
- `WebhookInboundEntity` — JPA-сущность
- `WebhookInboundRecordEntity` — JPA-сущность

Расширения существующих сущностей:
- `RunEntity` — добавить `selectedOutboundWebhookIdsJson VARCHAR`
- `RunScheduleEntity` — добавить `selectedOutboundWebhookIdsJson VARCHAR`

---

## Application layer (`application/webhook/service/`)

| Сервис | Ответственность |
|--------|----------------|
| `WebhookManagementService` | CRUD для outbound и inbound вебхуков |
| `WebhookDispatchService` | Async HTTP fire-and-forget для исходящих (Java 21 virtual threads) |
| `WebhookReceiverService` | Обработка входящих вызовов, создание `WebhookInboundRecord` |

---

## Точки интеграции с рантаймом

| Место | Событие |
|-------|---------|
| `RunLifecycleService.startRun()` | `FLOW_STARTED` |
| `RunLifecycleService.cancelRun()` | `FLOW_CANCELLED` |
| `RunStepService` (завершение/провал) | `FLOW_COMPLETED` / `FLOW_FAILED` |
| `HumanApprovalNodeExecutor` / `HumanInputNodeExecutor` | `GATE_WAITING` |
| `GateDecisionService` | `GATE_DECIDED` |

Расширяем `CreateRunCommand` полем `List<UUID> selectedOutboundWebhookIds`.

Прокидываем выбор вебхуков через:
- `ExternalRuntimeController.ExternalLaunchRequest`
- `RunScheduleEntity` + `RunScheduleController`

---

## Адаптеры (`adapters/rest/`)

| Контроллер | Endpoints |
|-----------|-----------|
| `WebhookSettingsController` | CRUD `/api/webhooks/outbound`, `/api/webhooks/inbound` |
| `WebhookReceiverController` | `POST /api/webhooks/in/{secretKey}?runId=uuid` (публичный) |
| `RuntimeController` (расширение) | `GET /api/runs/{runId}/webhook-records` |

Persistence: `adapters/persistence/webhook/` — 3 JPA-репозитория + адаптеры.

---

## API

### Входящий вебхук (вызывает Jenkins)

```
POST /api/webhooks/in/{secretKey}?runId=uuid
X-Api-Key: xxx          ← только если requireApiKey=true
Content-Type: application/json

[{"name": "jenkins", "value": "deployed success"}]
```

### Payload исходящего вебхука (что летит во внешний URL)

```json
{
  "event": "FLOW_COMPLETED",
  "runId": "550e8400-...",
  "status": "SUCCESS",
  "flowName": "deploy-pipeline",
  "projectId": "my-project",
  "branch": "main",
  "timestamp": "2026-05-30T12:00:00Z"
}
```

---

## Frontend

### 1. Страница настроек — вкладка "Webhooks"

**Секция Outgoing:**
- Таблица: name, URL, method, events (теги), token (masked), enabled toggle
- Форма добавления/редактирования

**Секция Incoming:**
- Таблица: name, URL (readonly, содержит secretKey), requireApiKey toggle, enabled toggle
- Форма добавления
- URL для копирования отображается как `{baseUrl}/api/webhooks/in/{secretKey}`

### 2. `RunLaunch.jsx` — multiselect "Outgoing Webhooks"

- Загружает список enabled outbound-вебхуков
- Мультиселект выпадающий список (Ant Design Select mode="multiple")
- Передаётся в тело запуска как `webhook_outbound_ids: [uuid, ...]`
- Также доступен в: диалоге запуска через API, конфиге расписания

### 3. `RunConsole.jsx` — секция "Hooks"

- Блок в нижней info-панели (рядом с Live / Context)
- Таблица с колонками: hook name, value, received_at
- Polling каждые 5 с пока run активен
- Данные из `GET /api/runs/{runId}/webhook-records`

---

## Последовательность реализации

- [ ] 1. Миграции 061, 062, 063
- [ ] 2. `WebhookEvent` enum + 3 доменных сущности
- [ ] 3. Расширить `RunEntity`, `RunScheduleEntity`, `CreateRunCommand`
- [ ] 4. JPA-репозитории + persistence-адаптеры
- [ ] 5. `WebhookManagementService` (CRUD)
- [ ] 6. `WebhookDispatchService` (async HTTP)
- [ ] 7. `WebhookReceiverService` (incoming)
- [ ] 8. Интеграция dispatch в `RunLifecycleService`, `RunStepService`, gate executors
- [ ] 9. `WebhookSettingsController` (CRUD REST)
- [ ] 10. `WebhookReceiverController` (incoming receiver)
- [ ] 11. Расширить `RuntimeController` — `/webhook-records`
- [ ] 12. Frontend: вкладка Webhooks в настройках
- [ ] 13. Frontend: `RunLaunch.jsx` multiselect
- [ ] 14. Frontend: `RunConsole.jsx` секция Hooks
