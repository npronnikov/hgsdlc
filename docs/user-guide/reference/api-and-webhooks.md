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

## Outbound webhook

Создайте получателя в настройках проекта → «Вебхуки» и включите отправку для этого проекта. По умолчанию она выключена. События запуска автоматически доставляются подходящим получателям этого проекта; отдельный выбор при запуске не нужен. Выключение отправки прекращает уведомления, включая события гейтов, но не влияет на работу самих гейтов. Платформа сохраняет записи доставки на уровне Run. Используйте HTTPS, проверяйте authentication header на принимающей стороне и делайте consumer идемпотентным.

Настройки доступны через `GET/PUT /api/projects/{projectId}/webhooks/settings`, получатели — через `GET/POST /api/projects/{projectId}/webhooks/outbound` и `GET/PUT/DELETE /api/projects/{projectId}/webhooks/outbound/{id}`. История доставок: `GET /api/runs/{runId}/outbound-records`. При переходе на проектные настройки прежние глобальные получатели и их история удаляются.

### Локальная проверка доставки

Запустите [тестовый приёмник](../../../tools/webhook-receiver/README.md) из корня репозитория:

```bash
cd tools/webhook-receiver
./webhook.sh
```

Укажите `http://127.0.0.1:8091/hook` как URL получателя в настройках проекта, выберите событие, включите исходящие вебхуки и сохраните переключатель. После события приёмник напечатает метод, путь, все заголовки и тело запроса в своём терминале. Успешная доставка будет иметь HTTP `204` в истории запуска. Для проверки самого приёмника до запуска сценария используйте пример `curl` в его README. Заголовки, включая токены, выводятся без маскирования — используйте тестовые значения.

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
