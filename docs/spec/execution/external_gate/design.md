---
version: "1.0"
status: implemented
last_updated: 2026-10-30
---

# Design: External Gate

Концепт: HGSDLC External Gate v6.x (kernel + provider SPI,
late binding, два режима завершения). Vault исключён: секреты — AES-GCM в БД.

## Модель данных (Liquibase `103`, `113`, `115`, `116`, `117`, `118`)

| Таблица | Назначение |
|---------|-----------|
| `external_adapter_config` | Проектная конфигурация: серверный `id = provider@<32 hex>`, `project_id`, `display_name`, YAML+sha256, `secret_ref`, статус, режим, хэш Callback-токена |
| `run_external_gate_binding` | Immutable-снапшот на Run (`AUTO_SINGLE`/`USER_SELECTED`) |
| `external_gate_execution` | Попытка: статус, deadline, phase/locator, poll_count |
| `external_gate_exchange` | Журнал HTTP (OUTBOUND/INBOUND), dedupe, retention в коде |
| `external_gate_secrets` | AES-GCM шифротекст секретов |
| `run_schedules` | Полный `external_gate_bindings_json` и `last_launch_error_code` |

`115` очищает предрелизные конфигурации, исполнения и биндинги перед сменой
владения с команды на проект. `116` удаляет старое поле API-ключа и добавляет
`callback_token_hash`/`callback_token_issued_at`. `117` добавляет логическое
удаление и FK от binding/execution к Run. Перед добавлением FK он удаляет только
осиротевшие после старой полной очистки Run записи External Gate. Уникальность доступного имени действует
по `(project_id, provider_type, active_display_name)`; у удалённого адаптера
`active_display_name = NULL`. `secret_deleted_at` отмечает успешную очистку
секрета после коммита. ID не меняется при переименовании. `118` добавляет
временную отметку резервации Retry в `runs`, чтобы удаление адаптера не могло
пройти во время отката workspace.

Статусы execution: `DISPATCH_PENDING → WAITING → RESOLVING → RESOLVED` (+ `DELIVERY_UNKNOWN`,
`TIMED_OUT`, `FAILED`, `CANCELLED`). Попытка = одна node_execution: повторный заход цикла
создаёт новую node_execution (движковая семантика attemptNo), поэтому колонки attempt нет.

## Слои

- `domain/externalgate` — сущности и enum-ы (JPA-аннотации, как в домене execution).
- `application/externalgate` — порты (`ExternalGateProviderPort` — SPI с ProtocolException,
  `ExternalHttpTransportPort`, `SecretStorePort`, репозитории) и сервисы:
  - `ExternalGateTxService` — парковка рана, журнал (redaction+caps+retention+dedupe),
    CAS-переходы, retryDispatch; вебхуки через `AfterCommitHookDispatcher`;
  - `ExternalGateDispatchWorker` — claim `DISPATCH_PENDING`, crumb, триггер, классификация
    ошибок, `DELIVERY_UNKNOWN` при `requestPossiblySent`;
  - `ExternalGatePollingWorker` — due-опросы (404 queue item → retryable `LOCATOR_LOST`),
    deadline-сканер (оба режима), уборка гейтов отменённых ранов;
  - `ExternalGateResolutionService` — evidence → decision → step-summary (пишется и в
    `node_executions.step_summary_json`) → маршрут: on_rework через `RevisitOrchestrationService`,
    исчерпание цикла / техническая ошибка → `implicit_failure`;
  - `ExternalGateCallbackService` — проверка хэша токена адаптера перед режимом,
    статусом и проектом, дедуп по event id, 401/404/410/202;
  - `ExternalGateBindingService` / `ExternalGatePreflightService` — проектный late binding и префлайт;
  - `ExternalGateScheduleBindingService` — фиксация карты при сохранении расписания и
    проверка неизменности node ID, типа и ACTIVE-статуса перед каждым запуском.
- `adapters/externalgate` — `JdkExternalHttpTransport` (классификация транспортных сбоев),
  `jenkins/JenkinsExternalGateProvider` (safe YAML, вложенные job URL, buildWithParameters,
  queue/build poll, callback, evidence: artifact → testReport → console).
- `adapters/persistence/externalgate` — `EncryptedDbSecretStore` (AES-256-GCM,
  обязательный master key из `HGSDLC_SECRET_STORE_ENCRYPTION_KEY`; без него старт запрещён).

## Интеграция с движком

- `NodeKind.EXTERNAL_GATE` + `NodeExecutorPort`-бины (`ExternalGateNodeExecutor` паркует ран);
  `FlowValidator.validateExternalGate` (три handler-а, обязательный счётчик на on_rework);
  `node-external-gate.schema.json` + ветка `FlowYamlParser.resolveSchema`.
- `RunStatus/NodeExecutionStatus.WAITING_EXTERNAL_GATE`: ACTIVE (блокирует параллельные раны),
  `gateWaitStatuses()` (AcpProcessSweeper), гасится `cancelRun`.
- `FAILURE_TRANSITIONS += on_timeout`; implicit-failure-путь `RunStepService` расширен на
  external_gate (auth/secret/malformed → `failure_node_id`).
- Late binding вызывается из `RunLifecycleService.createRun` после сохранения рана;
  провал биндинга фейлит ран (`EXTERNAL_GATE_BINDING_FAILED`) и вычищает воркспейс.

## REST

| Endpoint | Назначение |
|----------|-----------|
| `GET/POST/PUT/DELETE /api/projects/{projectId}/external-gates/adapters` | CRUD проектных адаптеров; управление участникам команды проекта, кроме PRODUCT_OWNER, и ADMIN/FLOW_CONFIGURATOR; секрет write-only |
| `POST /api/projects/{projectId}/external-gates/adapters/{id}/test-connection` | Безопасный GET метаданных job |
| `POST /api/projects/{projectId}/external-gates/adapters/{id}/callback-token/rotate` | Ротация токена с однократным возвратом plaintext |
| `GET /api/runs/external-gate-preflight?flow_canonical_name=` | Статус late binding по узлам |
| `GET /api/runs/{runId}/external-gates?nodeExecutionId={id}`, `/api/external-gates/executions/{id}/exchanges` | UI выбранной попытки и её HTTP-обменов; без фильтра первый endpoint возвращает все попытки |
| `POST /api/external-gates/executions/{id}/retry-dispatch` | Ручной retry DELIVERY_UNKNOWN |
| `POST /api/external-gates/callback/{providerType}` и `POST /api/external-gates/callback/{runId}/{gateId}` | Публичные callback (permitAll), `Authorization: Bearer <token>` |

POST создания требует явный `completion_mode`; технический ID генерирует сервер.
CALLBACK при создании или переходе из POLLING выпускает 32 случайных байта в
токене `hgdcb_…`. Открытый токен есть только в ответе выпуска с `Cache-Control:
no-store`; GET/list возвращают лишь факт настройки и время выпуска. Ротация
обесценивает старый токен. Обычное редактирование и отключение адаптера токен
не меняют; переход в POLLING удаляет хэш и время выпуска.

## Jenkins-side runbook (callback-режим)

Callback-режим требует, чтобы джоба сама сообщила результат:

1. Оператор копирует однократно показанный Callback-токен в секреты Jenkins/GitLab.
   Джоба получает `HGSDLC_GATE_ID` и `HGSDLC_CALLBACK_URL` при каждом запуске,
   проверяет ветку из `HGSDLC_RUN_BRANCH`/`HGSDLC_REPO_*_BRANCH`.
2. Переданный `HGSDLC_CALLBACK_URL` — generic-маршрут
   `/api/external-gates/callback/{runId}/{gateId}` с телом `{status, details}`.
   Для загрузки evidence post-build notifier отправляет provider-specific тело
   `{gate_id, building:false, result, build_number, build_url}` на отдельный
   `POST /api/external-gates/callback/jenkins` публичного backend, с заголовками
   `Content-Type: application/json`, `Authorization: Bearer <callback token>` и
   `X-HGSDLC-Event-Id`. Нельзя отправлять это тело на generic URL: там обязателен
   `status`. [Примеры обоих контрактов](../../../user-guide/team-setup/external-gates.md).
3. Промежуточные события (`building:true`) принимаются с 202 и не завершают гейт.
4. Повторная доставка того же `X-HGSDLC-Event-Id` идемпотентна (202 duplicate).
5. Для rework-причины джоба может положить артефакт `hgsdlc-gate-result.json`
   (`{"code": "...", "message": "..."}`) — он приоритетнее test report.
   Артефакт и отчёты публикуются до callback. Generic `details` сохраняются
   отдельно в журнале, но не переносятся в summary и не передают провайдеру
   идентификатор CI для evidence. Для диагностики через generic callback одной
   записи `details` недостаточно; используйте provider-specific callback или polling.
6. Требования к стенду: `public-base-url` (режим приёма задаётся каждым адаптером, глобального выключателя нет)
   доступен из Jenkins; иначе — режим polling.

## Тесты

- Backend unit: FlowValidator (6), Jenkins provider (8), EncryptedDbSecretStore (5),
  Redactor (4), ResolutionService (6: маршруты/rework-revisit/цикл/implicit/timeout/идемпотент),
  CallbackService (7: 401/404/410/duplicate/non-terminal/disabled), BindingService (6:
  0/1/2/explicit/wrong-type/idempotent), контекст-smoke на H2 (ченджлог+бины).
- Frontend: ExternalGatesSection (4), typecheck, i18n parity, testids drift.
- E2E: `testing/e2e/tests/external-gate-jenkins.spec.ts` на локальном fake-Jenkins
  (поллинг: SUCCESS → completed; FAILURE → rework → повторный SUCCESS).

## Гарантии после адверсариал-раундов (091bc18…, 4 раунда)

- on_timeout применяется только через CAS-claim: проигравший deadline-гонку
  сканер не перезаписывает чужой on_success (двойной переход рана исключён).
- При рестарте после терминального результата `on_success` и `on_timeout`
  продолжаются из сохранённого маршрута. `on_rework` с workspace-операциями
  переводит Run в `CRASHED` для ручного восстановления. Сбой перехода, после
  которого Run остался в ожидании гейта, также фиксируется как `CRASHED`.
- Перед POST триггера сохраняется `DISPATCHING`. После рестарта незавершённая
  отправка становится `DELIVERY_UNKNOWN`, чтобы не запустить job дважды.
  Подтверждённый приём триггера фиксируется до записи exchange.
- В режиме `CALLBACK` пропущенная доставка не восстанавливается опросом CI:
  отправитель может повторить callback до дедлайна, после него применяется
  `on_timeout`.
- Callback-токен принадлежит адаптеру и не передаётся в outbound trigger.
- Конкурентные дубликаты callback сворачиваются в duplicate_count (гонку
  вставок ловит констрейнт, отправитель получает 202).
- Рантайм-эндпоинты гейта под run-scope authz (view/operate), CRUD адаптеров —
  под проверкой проекта; участники его команды, кроме PRODUCT_OWNER, и ADMIN/FLOW_CONFIGURATOR имеют доступ. Dedupe-ключ обрезается до 200; тело callback
  читается с жёстким лимитом байт до буферизации.
- Недоступный секрет/конфиг на dispatch и poll — техническая ошибка гейта
  (SECRET_UNAVAILABLE/CONFIG_INVALID), не бесконечный ретрай до deadline.

## Известные ограничения (v1)

- Single-JVM dispatch/poll (как весь runtime); multi-instance потребует lease.
- Jenkins получает ID гейта и callback URL параметрами `buildWithParameters`;
  GitLab получает их переменными pipeline. Callback-токен передаётся только
  входящим запросом в заголовке `Authorization`.
- Benchmark пока не передаёт выбор адаптера при нескольких ACTIVE конфигурациях
  одного типа и не сможет запустить такой Flow.
- Callback резолвится синхронно в HTTP-потоке (evidence ≤ ~24с); при медленных
  Jenkins-нотификаторах возможны таймауты на их стороне — 202 уже после commit.
