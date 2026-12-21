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

Дополнительно поддерживаются `work_branch`, `env`, multi-repository aliases/mapping/branch overrides, `flow_repository_alias` и `run_model`. Устаревшее поле `outbound_hooks` допускается для совместимости, но не выбирает получателей уведомлений.

Неизвестные поля верхнего уровня отклоняются с HTTP 400. Ответ содержит `error.code=validation_error` и `error.message=Unsupported request field: <имя поля>`. Это относится и к удалённому полю `pr_commit_strategy`, включая значение `null`. Ошибки синтаксиса JSON возвращают общий текст `Malformed request body or parameter`.

Все ошибки эндпоинта используют общий конверт платформы `{"status":"error","error":{"code","message"},"meta":{...}}`. Ранее 403 (ключ не авторизован для проекта) отдавал плоское `{"error":"<текст>"}` — теперь это `error.code=forbidden` с тем же текстом в `error.message`.

Публикация PR сохраняет коммиты рабочей ветки; итоговую историю определяет способ слияния на Git-хостинге. Шаблон сообщения коммита публикации применяется, только когда перед публикацией остались незакоммиченные изменения.

Используйте новый `Idempotency-Key` для нового бизнес-запроса и тот же ключ для безопасного повтора потерянного HTTP-ответа.

## Владелец Run и Stop

- Успешное создание Run сохраняет назначение воркера. Если подходящего `READY`-воркера нет, запуск возвращает HTTP `503` с `error.code=run_worker_unavailable`.
- В ответе с деталями Run поле `worker_id` показывает назначенного владельца. Метаданные читаются из БД. Дерево, diff, файлы и логи попыток обслуживает воркер-владелец. Его недоступность также может дать `503 run_worker_unavailable`.
- `POST /api/runs/{runId}/cancel` с пользовательской сессией возвращает `202`, когда Run находится в `STOPPING`. После подтверждения остановки владельцем состояние Run становится `CANCELLED`. Тело запроса необязательно: `{"comment": "…"}` — комментарий отмены, он попадает в журнал действий (обрезается до 500 символов). [Жизненный цикл Run](run-lifecycle.md)

## Проверка MCP-ссылок перед запуском

Этот UI endpoint требует session authentication и права запуска в выбранном проекте; во внешний API с `ApiKey` он не входит. В форме запуска и Flow Debug проверка выполняется после выбора проекта и Flow, до создания Run.

```http
POST /api/runs/mcp-preflight
Content-Type: application/json

{
  "project_id": "00000000-0000-0000-0000-000000000000",
  "flow_canonical_name": "ticket-over-mcp@1.1",
  "debug_mode": false
}
```

Для проверки сохранённого черновика Flow Debug передайте `debug_mode: true`; обычный запуск требует опубликованную версию. Успешный ответ содержит в `data` массив проблем или пустой массив, если все ссылки доступны:

```json
[{ "node_id": "ai-write-ticket", "mcp_ref": "demo-ticket", "code": "MCP_REF_NOT_FOUND" }]
```

Возможные коды элемента: `MCP_REF_NOT_FOUND` и `MCP_REF_DISABLED`. Форма показывает соответствие «нода → сервер» и блокирует запуск до успешной проверки. Ответ не содержит конфигурацию сервера или секреты.

## Продолжение Flow Debug

Эти UI endpoints требуют session authentication и одновременно прав на управление Run (`requireRunOperate`) и редактирование каталога (`requireCatalogEdit`). Они не входят во внешний API с `ApiKey`. Сервер берёт сохранённый draft по Flow данного run; YAML и Git refs/SHA в запросе не принимаются.

```http
GET /api/runs/{runId}/debug-continuation/options?node_id=<node-id>
```

Без `node_id` ответ проверяет совместимость сохранённого draft и версии; поле `attempts` отсутствует. С `node_id` возвращаются попытки этой ноды, включая недоступные. Пример содержимого `data` успешного ответа:

```json
{
  "compatible": true,
  "reason": null,
  "changed_paths": [],
  "draft_resource_version": 4,
  "run_resource_version": 7,
  "attempts": [{
    "node_execution_id": "00000000-0000-0000-0000-000000000001",
    "attempt_no": 2,
    "status": "FAILED",
    "started_at": "2026-11-05T00:00:00Z",
    "pre_attempt_sha": "abc123",
    "available": true,
    "reason": null
  }]
}
```

`compatible=false` сопровождается безопасным кодом `reason`; при структурной несовместимости `changed_paths` содержит пути изменённых полей. `available=false` и `reason` объясняют недоступность конкретной попытки. Выбирать надо `node_execution_id` доступной попытки.

```http
POST /api/runs/{runId}/debug-continuations
Idempotency-Key: <unique-request-id>
Content-Type: application/json

{
  "checkpoint_node_execution_id": "00000000-0000-0000-0000-000000000001",
  "expected_draft_resource_version": 4,
  "expected_run_resource_version": 7
}
```

Успешный ответ `data` имеет вид:

```json
{
  "operation_id": "00000000-0000-0000-0000-000000000002",
  "checkpoint_node_execution_id": "00000000-0000-0000-0000-000000000001",
  "status": "COMMITTED",
  "error": null
}
```

Статусы операции: `PREPARED`, `RESTORING`, `NEEDS_RESTORE`, `NEEDS_DISPATCH`, `COMMITTED`; `error` содержит безопасный код сбоя восстановления или постановки worker в очередь. Повторяйте потерянный ответ с тем же ключом и тем же телом; другой запрос с этим ключом получает `409 IDEMPOTENCY_KEY_REUSED`. Пока операция не завершена, новый выбор checkpoint заблокирован.

```http
GET /api/runs/{runId}/debug-continuations/current
POST /api/runs/{runId}/debug-continuations/{operationId}/retry
```

`current` возвращает последнюю операцию в том же формате (или `null`), чтобы восстановить состояние после reload. `retry` не требует тела и возвращает тот же формат: он повторяет уже зафиксированный checkpoint при `NEEDS_RESTORE` или прерванном `PREPARED`/`RESTORING`. При `NEEDS_DISPATCH` Git уже восстановлен, поэтому `retry` только повторяет запуск worker. Новый checkpoint и новый draft не передаются. `COMMITTED` возвращается без повторного отката или запуска.

`POST` возвращает `409` при несовместимом draft (`FLOW_CHANGED_NEW_RUN_REQUIRED`), устаревшей версии draft/run (`FLOW_DRAFT_VERSION_CHANGED` / `RUN_VERSION_CHANGED`), недоступном checkpoint (`CHECKPOINT_INVALID`), отсутствии workspace (`WORKSPACE_MISSING`), активном worker (`WORKER_ACTIVE`), неподходящем run (`RUN_NOT_ELIGIBLE` / `RUN_ACTIVE`) или начавшейся публикации (`PUBLISH_ALREADY_STARTED`). Неверный payload, включая лишние поля, даёт `400`; неизвестный run — `404`, отсутствие прав — `403`. Старые Debug `/retry` и `/recover` возвращают `409 DEBUG_CONTINUATION_REQUIRED`. Ответы не содержат YAML, env-значения, полный snapshot операции и секреты.

## Outbound webhook

Создайте получателя в настройках проекта → «Вебхуки» и включите отправку для этого проекта. По умолчанию она выключена. События запуска автоматически доставляются подходящим получателям этого проекта; отдельный выбор при запуске не нужен. Выключение отправки прекращает уведомления, включая события гейтов, но не влияет на работу самих гейтов. Платформа сохраняет записи доставки на уровне Run. Используйте HTTPS, проверяйте authentication header на принимающей стороне и делайте consumer идемпотентным.

Настройки доступны через `GET/PUT /api/projects/{projectId}/webhooks/settings`, получатели — через `GET/POST /api/projects/{projectId}/webhooks/outbound` и `GET/PUT/DELETE /api/projects/{projectId}/webhooks/outbound/{id}`. История доставок: `GET /api/runs/{runId}/outbound-records`. При переходе на проектные настройки прежние глобальные получатели и их история удаляются.

### Локальная проверка доставки

Запустите [тестовый приёмник](../../../testing/tools/webhook-receiver/README.md) из корня репозитория:

```bash
cd testing/tools/webhook-receiver
./webhook.sh
```

Укажите `http://127.0.0.1:8091/hook` как URL получателя в настройках проекта, выберите событие, включите исходящие вебхуки и сохраните переключатель. После события приёмник напечатает метод, путь, все заголовки и тело запроса в своём терминале. Успешная доставка будет иметь HTTP `204` в истории запуска. Для проверки самого приёмника до запуска сценария используйте пример `curl` в его README. Заголовки, включая токены, выводятся без маскирования — используйте тестовые значения.

### Приостановленные доставки

При недоступности настроенного токена конкретная доставка приостанавливается с причиной «Секрет недоступен». В настройках проекта откройте «Вебхуки», исправьте токен, сохраните настройку и нажмите «Возобновить доставки». На экране отображается число возвращённых в очередь доставок; фактический результат смотрите в истории Run. Для проверки текущего количества обновите список.

API возвращает `paused_deliveries_count` в каждом webhook. Команда `POST /api/projects/{projectId}/webhooks/outbound/{hookId}/resume` требует право `project_settings_edit` и возвращает `resumed_count`. Возобновление сохраняет ID и ключ идемпотентности. При удалении webhook или Run (в том числе по retention) связанные приостановленные доставки удаляются.

## External Gate callback

Для `POST /api/run-schedules` отсутствие `external_gate_bindings` позволяет автоматически
выбрать единственный активный адаптер каждого типа. При `PATCH /api/run-schedules/{id}`
отсутствие поля сохраняет существующие привязки и повторно проверяет их. Явная
карта, включая `{}`, запрашивает новый выбор. Значения карты должны быть
непустыми ID адаптеров; `null` возвращает `400 validation_error`.

Адаптер Jenkins/GitLab создаётся в **настройках проекта → External Gates**. Это может
сделать участник команды проекта (кроме `PRODUCT_OWNER`), `ADMIN` или `FLOW_CONFIGURATOR`. Выберите режим `CALLBACK` явно. При создании
или переключении из `POLLING` сервер один раз покажет отдельный токен адаптера.
Скопируйте его в секреты внешней job/pipeline: получить прежнее открытое значение
повторным GET нельзя, потерянный токен нужно ротировать в настройках проекта.

При запуске Jenkins получает `HGSDLC_GATE_ID` и `HGSDLC_CALLBACK_URL` как параметры
job, GitLab — как переменные pipeline. Токен при запуске не передаётся: внешняя
система берёт его из своих секретов. Для generic callback отправьте:

```http
POST /api/external-gates/callback/{runId}/{gateId}
Authorization: Bearer hgdcb_<token>
X-HGSDLC-Event-Id: <unique-event-id>
Content-Type: application/json

{"status":"success","details":{}}
```

`HGSDLC_CALLBACK_URL` указывает именно на этот generic-маршрут. `status`
обязателен: `success`/`succeeded`/`ok` → `on_success`, `failure`/`failed`/`error` →
`on_rework` (без учёта регистра и пробелов по краям). Другие непустые статусы,
например `running`, регистрируются без завершения ожидания. `details` —
необязательный произвольный JSON; сохраняется в журнале callback с ограничением
16 384 символа сериализованного значения. **Он не переносится в
`step_summary.reason` и не становится инструкцией AI.** Generic callback также
не передаёт build/pipeline ID провайдеру для загрузки evidence.

Для результата с привязкой к CI используйте отдельный provider-specific маршрут
с теми же заголовками (это не URL из `HGSDLC_CALLBACK_URL`):

```http
POST /api/external-gates/callback/jenkins
Authorization: Bearer hgdcb_<token>
X-HGSDLC-Event-Id: <unique-event-id>
Content-Type: application/json

{"gate_id":"<HGSDLC_GATE_ID>","building":false,"result":"FAILURE","build_number":42,"build_url":"https://jenkins.example.internal/job/check/42/"}
```

Для `POST /api/external-gates/callback/gitlab` тело имеет вид:

```json
{
  "gate_id": "00000000-0000-0000-0000-000000000001",
  "building": false,
  "result": "failed",
  "pipeline_id": 123,
  "pipeline_url": "https://gitlab.example.internal/group/project/-/pipelines/123"
}
```

`gate_id` — UUID из `HGSDLC_GATE_ID`, `result` — итоговый статус CI, а не generic
`status`. Jenkins `SUCCESS` → успех, `FAILURE`/`UNSTABLE` → rework;
GitLab `success` → успех, `failed` → rework. Jenkins `ABORTED`/`NOT_BUILT`,
GitLab `canceled`/`skipped` и неизвестные результаты — техническая ошибка,
не rework. `building: true` регистрируется без перехода. Для evidence передавайте
номер Jenkins build (или URL build на настроенном Jenkins) / числовой GitLab
`pipeline_id`. Артефакт `hgsdlc-gate-result.json` должен быть опубликован **до**
callback. [Подготовка причины и передача её узлу доработки](../team-setup/external-gates.md#как-передать-в-rework-что-именно-упало).

Оба маршрута требуют токен именно выбранного ACTIVE-адаптера в том же проекте
и исполнение в режиме CALLBACK. Общий `ApiKey` для запуска Run здесь не подходит.
Используйте уникальный `X-HGSDLC-Event-Id` для каждого события (до 200 символов),
при повторе доставки сохраняйте ID. Без него дедупликация идёт по SHA-256 тела.
Не отправляйте два разных terminal-события через разные маршруты для одного
гейта: первый принятый результат завершает ожидание.

### Ответы callback

| HTTP | Значение |
| --- | --- |
| `202` | `{"accepted":true,"result":"accepted","gate_id":"…"}`; `result` — `accepted`, `duplicate` или `non_terminal`: результат приёма события, **не** вердикт CI |
| `400` | Некорректный JSON/payload; отсутствует обязательный `status` или `result` |
| `401` | Нет токена или он неверен/ротирован |
| `403` | Адаптер не ACTIVE или принадлежит другому проекту |
| `404` | Неизвестный гейт, несовпадение Run/провайдера; отсутствует `gate_id` на provider-specific маршруте |
| `409` | Гейт не в режиме CALLBACK |
| `410` | Истёк deadline или гейт уже завершён (новое событие); потеряна привязка адаптера |
| `413` | Тело превышает лимит входящего callback (по умолчанию 256 КиБ) |

После авторизации и проверки режима повтор известного события получает `202`
даже после завершения гейта; новое позднее событие — `410`. Неретраебельная
ошибка протокола в provider-specific результате также может быть принята с `202`,
но завершить гейт технической ошибкой: проверяйте итоговую попытку Run, а не только
HTTP-код. При потере ответа повторяйте то же событие с тем же ID.

## Ответы и ошибки

- `201` — Run создан внешним API.
- `400` — неверный payload, неизвестное поле верхнего уровня или отсутствует idempotency key.
- `401` — ключ отсутствует, истек, отозван или неверен.
- `403` — ключ не разрешен для Project.
- `404` — Project/hook не найден или недоступен пользователю.
- `409` — конфликт состояния или idempotency payload.

Обычные UI endpoints используют session authentication и не являются заменой внешнему стабильному API `/api/external/v1`.

[Назад: runtime settings](runtime-settings.md) · [Далее: жизненный цикл Run](run-lifecycle.md) · [К справочнику](README.md)
