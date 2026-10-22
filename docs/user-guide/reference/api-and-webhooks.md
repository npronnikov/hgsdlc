# External API и webhooks

Внешняя интеграция использует API keys с ограничением по Project. Создание и отзыв ключей доступны в Settings.

## Аутентификация

Передавайте ключ в заголовке:

```http
Authorization: ApiKey <token>
```

Значение показывается только при создании. Храните его в secret manager. Каждый ключ имеет срок действия и список разрешенных Project.

## Запуск Flow

```http
POST /api/external/v1/runs/launch
Authorization: ApiKey <token>
Idempotency-Key: <unique-request-id>
Content-Type: application/json
```

```json
{
  "project_id": "00000000-0000-0000-0000-000000000000",
  "flow_canonical_name": "feature-development",
  "feature_request": "Добавить проверку входных данных",
  "publish_mode": "branch",
  "gate_mode": "manual",
  "debug_mode": false
}
```

Обязательны `project_id` и `flow_canonical_name`. Если не переданы, defaults: `publish_mode=branch`, `ai_session_mode=isolated_attempt_sessions`, target branch — default branch первого репозитория Project.

Дополнительно поддерживаются `work_branch`, `env`, `outbound_hooks`, multi-repository aliases/mapping/branch overrides, `flow_repository_alias` и `run_model`.

Неизвестные поля верхнего уровня отклоняются с HTTP 400. Ответ содержит `error.code=validation_error` и `error.message=Unsupported request field: <имя поля>`. Это относится и к удалённому полю `pr_commit_strategy`, включая значение `null`. Ошибки синтаксиса JSON возвращают общий текст `Malformed request body or parameter`.

Все ошибки эндпоинта используют общий конверт платформы `{"status":"error","error":{"code","message"},"meta":{...}}`. Ранее 403 (ключ не авторизован для проекта) отдавал плоское `{"error":"<текст>"}` — теперь это `error.code=forbidden` с тем же текстом в `error.message`.

Публикация PR сохраняет коммиты рабочей ветки; итоговую историю определяет способ слияния на Git-хостинге. Шаблон сообщения коммита публикации применяется, только когда перед публикацией остались незакоммиченные изменения.

Используйте новый `Idempotency-Key` для нового бизнес-запроса и тот же ключ для безопасного повтора потерянного HTTP-ответа.

## Inbound webhook

```http
POST /api/webhooks/in/{name}
Authorization: ApiKey <token>
Content-Type: application/json
```

```json
{
  "runId": "00000000-0000-0000-0000-000000000000",
  "value": "approved",
  "payload": {
    "source": "ci"
  }
}
```

Inbound hook предварительно создается в Settings. Его имя находится в URL, а payload связывается с ожидающим Run согласно конфигурации hook.

## Outbound webhook

Создайте endpoint в Settings → Webhooks и подключите его при запуске. Платформа сохраняет записи отправки на уровне Run. Используйте HTTPS, проверяйте authentication header на принимающей стороне и делайте consumer идемпотентным.

## Ответы и ошибки

- `201` — Run создан внешним API.
- `400` — неверный payload, неизвестное поле верхнего уровня или отсутствует idempotency key.
- `401` — ключ отсутствует, истек, отозван или неверен.
- `403` — ключ не разрешен для Project.
- `404` — Project/hook не найден.
- `409` — конфликт состояния или idempotency payload.

Обычные UI endpoints используют session authentication и не являются заменой внешнему стабильному API `/api/external/v1`.

[Назад: runtime settings](runtime-settings.md) · [Далее: жизненный цикл Run](run-lifecycle.md) · [К справочнику](README.md)
