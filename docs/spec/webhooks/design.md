---
version: "1.0"
last_updated: 2026-05-31
---

# Дизайн: Webhooks (Вебхуки)

## Обзор

Исходящая диспетчеризация выполняется `HookDispatchService`, который вызывается в каждой точке события в `RunStateTxService`, сервисах принятия решений по гейтам и сервисах публикации. Обработка входящих вызовов выполняется `InboundWebhookReceiverController` → `HookReceiverService`. Все конфигурации хуков управляются через `HookManagementService`.

---

## Ключевые классы

| Класс | Ответственность |
|-------|----------------|
| `HookManagementService` | CRUD для конфигураций `outbound_hook` и `inbound_hook` |
| `HookDispatchService` | `dispatch(runId, event)` — отправляет исходящие вызовы; `registerRunHooks()` |
| `InboundWebhookReceiverController` | REST-обработчик: `POST /api/webhooks/in/{name}` |
| `HookReceiverService` | `receive()` — обрабатывает входящий payload, обновляет `run_inbound_hook`, разблокирует гейт |
| `WebhookSettingsService` | Читает `webhooks.outbound.enabled` / `webhooks.inbound.enabled` из системных настроек |

---

## Таблицы БД

### `outbound_hook`

| Поле | Тип | Описание |
|------|-----|---------|
| `id` | UUID | PK |
| `name` | VARCHAR(128) UNIQUE | Системный идентификатор |
| `display_name` | VARCHAR | Метка в UI |
| `url` | VARCHAR(2048) | Целевой URL |
| `method` | ENUM(POST, GET, PUT) | HTTP-метод |
| `event` | ENUM(WebhookEvent) | Триггерное событие |
| `header_name` | VARCHAR | Имя заголовка аутентификации (по умолчанию: `Authorization`) |
| `token` | VARCHAR | Значение токена аутентификации |
| `created_at` | TIMESTAMP | Время создания |

### `inbound_hook`

| Поле | Тип | Описание |
|------|-----|---------|
| `id` | UUID | PK |
| `name` | VARCHAR UNIQUE | Сегмент пути в `POST /api/webhooks/in/{name}` |
| `require_api_key` | BOOLEAN | Требуется ли аутентификация по API-ключу |
| `api_key_hash` | VARCHAR | bcrypt-хеш API-ключа |
| `created_at` | TIMESTAMP | Время создания |

### `run_outbound_hook`

| Поле | Описание |
|------|---------|
| `run_id` | FK → runs |
| `outbound_hook_id` | FK → outbound_hook |

### `run_inbound_hook`

| Поле | Описание |
|------|---------|
| `run_id` | FK → runs |
| `inbound_hook_id` | FK → inbound_hook |
| `status` | `PENDING` / `COMPLETED` / `FAILED` |
| `hook_value` | Значение, возвращённое внешней системой |
| `payload_json` | Полное тело запроса |
| `external_url` | URL вызывающей системы (для отслеживаемости) |
| `finished_at` | Время разрешения |

### `outbound_hook_record`

| Поле | Описание |
|------|---------|
| `run_id` | FK → runs |
| `outbound_hook_id` | FK → outbound_hook |
| `event` | Событие, вызвавшее этот вызов |
| `payload_json` | Отправленный JSON payload |
| `http_status` | HTTP-статус ответа (null при сетевой ошибке) |
| `error` | Сообщение об ошибке (null при успехе) |
| `fired_at` | Время вызова |

---

## Поток исходящей диспетчеризации

```java
HookDispatchService.dispatch(UUID runId, WebhookEvent event):
  1. если !webhooksOutboundEnabled → возврат
  2. Найти все RunOutboundHook для runId где hook.event == event
  3. Для каждого хука:
       payload = buildPayload(event, runId, ...)
       response = httpClient.execute(hook.url, hook.method, payload,
                                     header=hook.headerName, token=hook.token,
                                     connectTimeout=2s, readTimeout=5s)
       сохранить OutboundHookRecord(httpStatus или error)
       // Исключение никогда не распространяется — сбой незаметен
```

---

## Поток входящего получателя

```java
POST /api/webhooks/in/{name}

InboundWebhookReceiverController:
  1. Найти InboundHook по name → 404 если не найден
  2. если !webhooksInboundEnabled → 403
  3. если hook.requireApiKey:
       проверить заголовок Authorization → 401 если отсутствует/невалиден
  4. делегировать HookReceiverService.receive(hook, body)

HookReceiverService.receive():
  1. Найти RunInboundHook по (runId, hookId) → 404 если не найден
  2. Если уже COMPLETED → 409
  3. Обновить: status=COMPLETED/FAILED, hookValue, payloadJson, externalUrl, finishedAt
  4. Если гейт ожидает этого хука → разблокировать его
  5. Вернуть { status, timestamp, updated, code, message }
```

---

## Ключи глобальных настроек

| Ключ настройки | Тип | Эффект |
|---------------|-----|--------|
| `webhooks.outbound.enabled` | boolean | Включает/отключает всю исходящую диспетчеризацию |
| `webhooks.inbound.enabled` | boolean | Включает/отключает входящий endpoint |

---

## Проектные решения

### Решение: Сбой исходящего хука — fire-and-forget, никогда не блокирует запуск
**Выбор:** HTTP-ошибки в исходящей диспетчеризации перехватываются, записываются в `outbound_hook_record` и отбрасываются; они никогда не распространяются в движок выполнения.  
**Обоснование:** Вебхуки — удобство интеграции. Недоступность внешней системы не должна приводить к сбою или паузе запуска. Запись аудита даёт операторам видимость без привязки запуска к надёжности внешней системы.  
**Альтернативы:** Повторы с backoff — в настоящее время не реализованы; могут быть добавлены как опция конфигурации без изменения спецификации.

### Решение: Входящие хуки идентифицируются по имени (сегмент пути URL)
**Выбор:** Endpoint входящих хуков — `POST /api/webhooks/in/{name}` — хук идентифицируется по имени в URL, а не по ID.  
**Обоснование:** Внешние системы настраивают вебхуки как URL. Человекочитаемое имя в URL стабильно, описательно и не раскрывает внутренние UUID. `run_id` в теле связывает вызов с конкретным запуском.  
**Альтернативы:** UUID в URL — отклонено из соображений читаемости; секретный токен в теле — отклонено, так как потребовало бы управления токенами на уровне каждого запуска.

### Решение: Отдельная таблица `RunOutboundHook` вместо флага в `runs`
**Выбор:** Join-таблица `run_outbound_hook` связывает запуски с конфигурациями хуков.  
**Обоснование:** К одному запуску может быть прикреплено несколько хуков; один хук может быть прикреплён к нескольким запускам. Join-таблица естественно выражает это отношение многие-ко-многим и позволяет эффективную фильтрацию по ID хука или событию на стороне конфигурации хука.  
**Альтернативы:** JSON-массив в `runs` — отклонено, так как исключает индексированный поиск по ID хука или событию.
