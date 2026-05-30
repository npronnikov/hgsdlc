# Спецификация: Webhooks (Outbound + Inbound)

## 1. Цель

Реализовать двунаправленную интеграцию через HTTP:

1. **Outbound** — платформа отправляет HTTP-вызов во внешнюю систему при наступлении события (run started, gate waiting и т.д.).
2. **Inbound** — внешняя система вызывает платформу, чтобы передать результат или разблокировать ожидающий узел.
3. Оба типа хуков управляются через Settings UI и API.
4. Outbound-хуки привязываются к конкретному run при его запуске.

## 2. Термины

1. **OutboundHook** — конфигурация исходящего вызова: URL, HTTP-метод, событие, токен аутентификации.
2. **InboundHook** — именованный приёмник входящих запросов; при необходимости требует API-ключ.
3. **RunOutboundHook** — связь конкретного run с выбранными outbound-хуками.
4. **RunInboundHook** — состояние входящего вызова в контексте run (pending → completed/failed).
5. **OutboundHookRecord** — аудит-запись каждой отправки outbound-хука (HTTP-статус, ошибка, payload).
6. **WebhookEvent** — тип события: `RUN_STARTED`, `RUN_COMPLETED`, `RUN_FAILED`, `RUN_CANCELLED`, `GATE_WAITING`, `GATE_DECIDED`, `WAITING_PUBLISH`, `PUBLISH_STARTED`, `PUBLISH_COMPLETED`, `PUBLISH_FAILED`.

## 3. Хранение

### 3.1 Таблицы

| Таблица | Назначение |
|---------|------------|
| `outbound_hook` | Конфигурации исходящих хуков |
| `inbound_hook` | Конфигурации входящих приёмников |
| `run_outbound_hook` | Привязка run → outbound hook |
| `run_inbound_hook` | Состояние inbound-вызова в контексте run |
| `outbound_hook_record` | Аудит каждого исходящего вызова |

### 3.2 Ключевые поля `outbound_hook`

| Поле | Тип | Описание |
|------|-----|----------|
| `id` | UUID | PK |
| `name` | VARCHAR(128) UNIQUE | Системный идентификатор |
| `display_name` | VARCHAR | Отображаемое имя |
| `url` | VARCHAR(2048) | Целевой URL |
| `method` | ENUM(POST, GET, PUT) | HTTP-метод |
| `event` | ENUM(WebhookEvent) | Событие-триггер |
| `header_name` | VARCHAR | Заголовок для токена (по умолчанию `Authorization`) |
| `token` | VARCHAR | Токен для аутентификации |
| `created_at` | TIMESTAMP | Время создания |

### 3.3 Ключевые поля `run_inbound_hook`

| Поле | Описание |
|------|----------|
| `status` | `PENDING` / `COMPLETED` / `FAILED` |
| `hook_value` | Возвращённое внешней системой значение |
| `payload_json` | Полный payload запроса |
| `external_url` | URL внешней системы (для обратной трассировки) |
| `finished_at` | Время завершения |

### 3.4 Настройки

Глобальное включение/выключение хранится в системных настройках:

- `webhooks.outbound.enabled` → bool
- `webhooks.inbound.enabled` → bool

## 4. Алгоритм работы

### 4.1 Управление хуками (CRUD)

1. CRUD-операции через `HookManagementService`.
2. Имя хука (`name`) уникально — при конфликте возвращается `ConflictException`.
3. Удаление хука не удаляет связанные `run_outbound_hook` / `run_inbound_hook` (история сохраняется).

### 4.2 Привязка outbound-хуков к run

1. При создании run клиент передаёт массив `outbound_hooks: [{ hook_id }]`.
2. `HookDispatchService.registerRunHooks()` сохраняет `RunOutboundHook` для каждого переданного хука.
3. Если глобальный outbound отключён — хуки не регистрируются и не вызываются.

### 4.3 Отправка outbound-хука

1. При наступлении события платформа вызывает `HookDispatchService.dispatch(runId, event)`.
2. Сервис находит все `RunOutboundHook` для данного run и фильтрует по полю `event`.
3. Для каждого подходящего хука:
   1. Формируется JSON-payload с данными о событии и run.
   2. Отправляется HTTP-запрос (метод из конфигурации).
   3. Токен передаётся в заголовке `header_name` (по умолчанию `Authorization`).
   4. Таймауты: connect = 2 с, read = 5 с.
   5. Результат (HTTP-статус или текст ошибки) сохраняется в `outbound_hook_record`.
4. Ошибки отправки не прерывают выполнение run — фиксируются в записи аудита.

### 4.4 Получение inbound-запроса

Эндпоинт: `POST /api/webhooks/in/{name}`

1. `InboundWebhookReceiverController` находит `InboundHook` по `name`.
2. Если `requireApiKey = true` — проверяет заголовок `Authorization: ApiKey <token>`.
3. Если глобальный inbound отключён — возвращает `403 Forbidden`.
4. `HookReceiverService.receive()`:
   1. Находит `RunInboundHook` для переданного `runId` и данного хука.
   2. Сохраняет `value`, `payloadJson`, `externalUrl`, переводит статус в `COMPLETED` / `FAILED`.
   3. Если ожидающий узел (gate) слушает этот inbound-хук — разблокирует его.
5. Ответ: `{ status, timestamp, updated, code, message }`.

### 4.5 Отображение аудита

- `GET /api/webhooks/runs/{runId}/outbound-records` — список `OutboundHookRecord` по run (сортировка по `fired_at` DESC).
- `GET /api/webhooks/runs/{runId}/inbound-hooks` — состояние всех inbound-хуков run.

## 5. Форматы

### 5.1 Payload outbound-запроса (JSON)

```json
{
  "event": "GATE_WAITING",
  "run_id": "<uuid>",
  "gate_id": "<uuid>",
  "timestamp": "2026-05-31T10:00:00Z"
}
```

### 5.2 Тело inbound-запроса

```json
{
  "run_id": "<uuid>",
  "value": "approved",
  "payload": { "any": "data" }
}
```

### 5.3 HTTP-заголовок аутентификации

```
Authorization: <token>        (если header_name = "Authorization")
X-Webhook-Token: <token>      (если header_name задан явно)
```

## 6. Кейс: `Gate ожидает inbound → внешняя система отвечает`

### 6.1 Настройка

1. Создан `InboundHook` с именем `ci-result`, `requireApiKey = true`.
2. Создан `OutboundHook` с событием `GATE_WAITING`, URL внешней CI-системы.

### 6.2 Выполнение

1. Run достигает gate-ноды.
2. Событие `GATE_WAITING` → `HookDispatchService` отправляет POST с payload на URL CI-системы.
3. В `outbound_hook_record` фиксируется HTTP 200.
4. CI-система обрабатывает запрос и вызывает `POST /api/webhooks/in/ci-result` с результатом.
5. `HookReceiverService` обновляет `run_inbound_hook.status = COMPLETED`, сохраняет `value`.
6. Gate разблокируется и run продолжается.

### 6.3 Что фиксируется

1. В `outbound_hook_record`: event, payload, http_status, fired_at.
2. В `run_inbound_hook`: status, hook_value, payload_json, finished_at.

## 7. Что отображается в UI

1. **Settings → Webhooks**: глобальные переключатели outbound/inbound, таблицы хуков с созданием/редактированием/удалением.
2. **Run Launch**: выбор outbound-хуков для конкретного запуска (мульти-селект).
3. **Run Detail**: записи аудита outbound-вызовов и состояние inbound-хуков.

## 8. Ограничения и инварианты

1. Один `OutboundHook` привязан ровно к одному событию (`WebhookEvent`); для нескольких событий — несколько хуков.
2. Ошибка HTTP при отправке outbound-хука не прерывает run; ошибка фиксируется в `outbound_hook_record.error`.
3. Inbound-хук с `requireApiKey = true` не принимает запросы без валидного API-ключа.
4. Глобальные настройки (`enabled`) применяются немедленно — уже запущенные хуки не отзываются ретроактивно.
5. `name` хука — уникальный системный ключ; изменение `name` — не поддерживается (только удаление + пересоздание).
6. Таймаут outbound-вызова (connect 2 с, read 5 с) не конфигурируется на уровне хука — единый для всей системы.
