---
version: "1.0"
status: implemented
last_updated: 2026-10-19
---

# Design: External Gate

Реализация ветки `feat/external-gate`. Концепт: HGSDLC External Gate v6.x (kernel + provider SPI,
late binding, два режима завершения). Vault исключён: секреты — AES-GCM в БД / in-memory.

## Модель данных (Liquibase `103-external-gates.sql`)

| Таблица | Назначение |
|---------|-----------|
| `external_adapter_config` | Текущая конфигурация: `id = type@name`, YAML+sha256, `secret_ref`, статус |
| `run_external_gate_binding` | Immutable-снапшот на Run (`AUTO_SINGLE`/`USER_SELECTED`) |
| `external_gate_execution` | Попытка: статус, deadline, phase/locator, poll_count, token hash |
| `external_gate_exchange` | Журнал HTTP (OUTBOUND/INBOUND), dedupe, retention в коде |
| `external_gate_secrets` | AES-GCM шифротекст секретов |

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
  - `ExternalGateCallbackService` — constant-time токен, дедуп по event id, 401/404/410/202;
  - `ExternalGateBindingService` / `ExternalGatePreflightService` — late binding и префлайт.
- `adapters/externalgate` — `JdkExternalHttpTransport` (классификация транспортных сбоев),
  `jenkins/JenkinsExternalGateProvider` (safe YAML, вложенные job URL, buildWithParameters,
  queue/build poll, callback, evidence: artifact → testReport → console).
- `adapters/persistence/externalgate` — SecretStore-ы: `EncryptedDbSecretStore` (AES-256-GCM,
  master key из `HGSDLC_SECRET_MASTER_KEY`), `InMemorySecretStore` (dev/тесты, warn при старте).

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
| `GET/POST/PUT/DELETE /api/external-gates/adapters` | CRUD адаптеров (секрет write-only) |
| `POST /api/external-gates/adapters/{id}/test-connection` | Безопасный GET метаданных job |
| `GET /api/runs/external-gate-preflight?flow_canonical_name=` | Статус late binding по узлам |
| `GET /api/runs/{runId}/external-gates?nodeExecutionId={id}`, `/api/external-gates/executions/{id}/exchanges` | UI выбранной попытки и её HTTP-обменов; без фильтра первый endpoint возвращает все попытки |
| `POST /api/external-gates/executions/{id}/retry-dispatch` | Ручной retry DELIVERY_UNKNOWN |
| `POST /api/external-gates/callback/{providerType}` | Публичный callback (permitAll) |

## Jenkins-side runbook (callback-режим)

Callback-режим требует, чтобы джоба сама сообщила результат:

1. Джоба получает параметры `HGSDLC_GATE_ID`, `HGSDLC_CALLBACK_URL`, `HGSDLC_CALLBACK_TOKEN`
   (body-режим) и обязана проверить ветку из `HGSDLC_RUN_BRANCH`/`HGSDLC_REPO_*_BRANCH`.
2. Post-build step (shared library / plugin / `curl` в pipeline):
   `curl -X POST -H "Authorization: Bearer $HGSDLC_CALLBACK_TOKEN" \
   -H "X-HGSDLC-Event-Id: ${JOB_NAME}#${BUILD_NUMBER}:completed" \
   -d "{\"gate_id\":\"$HGSDLC_GATE_ID\",\"building\":false,\"result\":\"${currentBuild.result}\",\"build_number\":${BUILD_NUMBER},\"build_url\":\"${BUILD_URL}\"}" \
   "$HGSDLC_CALLBACK_URL"`
3. Промежуточные события (`building:true`) принимаются с 202 и не завершают гейт.
4. Повторная доставка того же `X-HGSDLC-Event-Id` идемпотентна (202 duplicate).
5. Для rework-причины джоба может положить артефакт `hgsdlc-gate-result.json`
   (`{"code": "...", "message": "..."}`) — он приоритетнее test report.
6. Требования к стенду: `public-base-url` (режим приёма задаётся каждым адаптером, глобального выключателя нет)
   доступен из Jenkins; иначе — режим polling.

## Тесты

- Backend unit: FlowValidator (6), Jenkins provider (8), EncryptedDbSecretStore (5),
  Redactor (4), ResolutionService (6: маршруты/rework-revisit/цикл/implicit/timeout/идемпотент),
  CallbackService (7: 401/404/410/duplicate/non-terminal/disabled), BindingService (6:
  0/1/2/explicit/wrong-type/idempotent), контекст-smoke на H2 (ченджлог+бины).
- Frontend: ExternalGatesSection (4), typecheck, i18n parity, testids drift.
- E2E: `e2e/tests/external-gate-jenkins.spec.ts` на локальном fake-Jenkins
  (поллинг: SUCCESS → completed; FAILURE → rework → повторный SUCCESS).

## Гарантии после адверсариал-раундов (091bc18…, 4 раунда)

- on_timeout применяется только через CAS-claim: проигравший deadline-гонку
  сканер не перезаписывает чужой on_success (двойной переход рана исключён).
- Крах revisit/перехода после RESOLVED не паркует ран навсегда: recovery
  переводит его в implicit failure (аудит `external_gate_transition_failed`).
- Порядок dispatch: фиксация принятия триггера строго до журнала exchange —
  сбой журнала не вызывает двойной запуск внешней job.
- Callback-токен генерируется заново на каждую dispatch-попытку.
- Конкурентные дубликаты callback сворачиваются в duplicate_count (гонку
  вставок ловит констрейнт, отправитель получает 202).
- Рантайм-эндпоинты гейта под run-scope authz (view/operate), CRUD адаптеров —
  под settings view/edit; dedupe-ключ обрезается до 200; тело callback
  читается с жёстким лимитом байт до буферизации.
- Недоступный секрет/конфиг на dispatch и poll — техническая ошибка гейта
  (SECRET_UNAVAILABLE/CONFIG_INVALID), не бесконечный ретрай до deadline.

## Известные ограничения (v1)

- Single-JVM dispatch/poll (как весь runtime); multi-instance потребует lease.
- Заголовочный `contextPlacement` callback-контекста не реализован (только body).
- Второй провайдер (аргумент за обобщение SPI) не написан — реестр готов.
- Callback резолвится синхронно в HTTP-потоке (evidence ≤ ~24с); при медленных
  Jenkins-нотификаторах возможны таймауты на их стороне — 202 уже после commit.
