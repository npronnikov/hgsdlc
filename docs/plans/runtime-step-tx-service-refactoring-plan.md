# План рефакторинга RuntimeStepTxService

## 1) Класс, который разбиваем
- `RuntimeStepTxService` (`~1121` строк)

## 2) Классы, куда выносим функциональность
- `RuntimeStepTxFacade` (может остаться как `RuntimeStepTxService`): тонкий фасад совместимости.
- `RunTxService`: транзакционные операции по `RunEntity`.
- `NodeExecutionTxService`: операции по `NodeExecutionEntity`.
- `GateTxService`: операции по `GateInstanceEntity`.
- `PublishTxService`: publish-state transitions (`publish/push/pr`).
- `ArtifactVersionTxService`: versioning артефактов.
- `AuditEventTxService`: append audit, sequence, JSON payload, logging.

## 3) Почему выносим (SRP)
- Один tx-класс управляет сразу 4 агрегатами (`Run`, `NodeExecution`, `Gate`, `ArtifactVersion`) и одновременно ведет аудит.
- Это нарушает SRP и усложняет тестирование транзакционных инвариантов.
- Разделение по агрегатам делает контракты точнее и снижает вероятность побочных изменений при правке одного сценария.

## Таблица переноса методов
| Название метода | Назначение метода | В какой класс уезжает | Почему переносим | Требуется ли переписать/доработать метод | Риски |
|---|---|---|---|---|---|
| `createRun` | Создание `RunEntity` и initial audit | `RunTxService` + `AuditEventTxService` | Run lifecycle ответственность | Да, audit делегировать явно | Потеря атомарности run_created + save |
| `markRunStarted` | CREATED -> RUNNING | `RunTxService` | Run status transition | Нет, extract | Низкий |
| `cancelRun` | Отмена run + cancel gate/executions | `RunTxService` + `GateTxService` + `NodeExecutionTxService` | Мультиагрегатный сценарий лучше разложить по сервисам | Да, orchestrate между tx сервисами | Высокий: неполная отмена сущностей |
| `failRun` | FAIL run и publish skip | `RunTxService` | Run terminal transition | Нет | Потеря publish status reset |
| `applyTransition` | Смещение current node и статус RUNNING | `RunTxService` | Run transition ответственность | Нет | Неверный target node audit |
| `completeRun` | Завершение run и node execution | `RunTxService` + `NodeExecutionTxService` | Смешаны 2 агрегата | Да, разделить ответственность | Неконсистентный finishedAt |
| `markRunWaitingPublish` | Run -> WAITING_PUBLISH и node success | `RunTxService` + `NodeExecutionTxService` + `PublishTxService` | Смешаны node/run/publish статусы | Да | Неправильные push/pr статусы |
| `markPublishRunning` | Publish started state | `PublishTxService` | Чистая publish-state логика | Нет | Ошибка сброса failed флагов |
| `markPublishCommitSucceeded` | Фиксация publish commit sha | `PublishTxService` | Publish-state | Нет | Потеря commitSha |
| `markPublishCommitSkipped` | Пропуск commit шага | `PublishTxService` | Publish-state | Нет | Низкий |
| `markPublishPushSucceeded` | Push succeeded state | `PublishTxService` | Publish-state | Нет | Неверный work_branch audit |
| `markPublishPrSucceeded` | PR succeeded state | `PublishTxService` | Publish-state | Нет | Потеря pr_url/pr_number |
| `markPublishFailed` | Publish failed state + error fields | `PublishTxService` | Publish-state | Нет | Неверный step classification |
| `markPublishCompleted` | Полное завершение публикации/run | `PublishTxService` + `RunTxService` | Переход затрагивает publish+run | Да, четко определить owner полей | Ошибка terminal status |
| `resetPublishForRetry` | Сброс publish ошибок для retry | `PublishTxService` | Retry publish policy | Нет | Неправильный возврат статусов |
| `resetRunForValidationRetry` | Сброс run для retry validation fail | `RunTxService` | Retry run policy | Нет | Потеря currentNodeId |
| `resetRunForAgentRetry` | Сброс run для retry agent fail | `RunTxService` | Retry run policy | Нет | Неправильный reason в audit |
| `giveUpRun` | Переход на on_failure target | `RunTxService` | Retry/give-up policy | Нет | Потеря transition audit |
| `createNodeExecution` | Создание node execution | `NodeExecutionTxService` | Node aggregate responsibility | Нет | Низкий |
| `markNodeExecutionCheckpoint` | Сохранение checkpoint metadata | `NodeExecutionTxService` | Node aggregate responsibility | Нет | Потеря checkpoint fields |
| `markNodeExecutionFailed` | node execution FAILED + audit | `NodeExecutionTxService` + `AuditEventTxService` | Node aggregate + audit | Нет | Неправильный auditEventType |
| `markNodeExecutionSucceeded` | node execution SUCCEEDED + summary | `NodeExecutionTxService` | Node aggregate responsibility | Нет | Потеря stepSummaryJson |
| `markNodeExecutionCancelled` | node execution CANCELLED | `NodeExecutionTxService` | Node aggregate responsibility | Нет | Низкий |
| `assignAgentSession` | Привязка session_id к execution | `NodeExecutionTxService` | Node aggregate responsibility | Нет | Неверный session audit |
| `openGate` | Открытие gate + run WAITING_GATE | `GateTxService` + `RunTxService` | Смешаны gate и run статусы | Да, split coordinated update | Высокий: race gate/run status |
| `markGateValidationFailed` | Gate FAILED_VALIDATION | `GateTxService` | Gate aggregate responsibility | Нет | Потеря validation errors |
| `submitGateInput` | Gate SUBMITTED | `GateTxService` | Gate aggregate responsibility | Нет | Низкий |
| `approveGate` | Gate APPROVED + audit | `GateTxService` | Gate aggregate responsibility | Нет | reviewed ids serialization |
| `requestRework` | Gate REWORK_REQUESTED + audit | `GateTxService` | Gate aggregate responsibility | Нет | payload backward compatibility |
| `appendFeatureRequestClarification` | Добавление уточнения в feature request | `RunTxService` | Run aggregate responsibility | Нет | Неверное склеивание строк |
| `recordArtifactVersion` | Создание/обновление версии артефакта | `ArtifactVersionTxService` | Отдельный aggregate versioning | Нет | version_no и upsert collisions |
| `appendAudit`, `appendAuditInternal`, `logAuditEvent` | Аудит и sequence management | `AuditEventTxService` | Отдельный audit домен | Да, сохранить sequence и формат логов | Высокий: разрывы sequence_no |
| `toJson`, `mapOf`, `truncate`, `trimToNull` | Utility helpers | `AuditPayloadUtils` / shared utils | Техническая ответственность | Нет | Минимальный |
| `getRun`, `getNodeExecution`, `getGate` | Lookup helpers | соответствующие tx-сервисы | Инкапсуляция aggregate lookup | Нет | Минимальный |

## Критерии безопасного рефакторинга
- Каждая операция сохраняет `@Transactional(REQUIRES_NEW)` там, где это критично для текущей семантики.
- Статусные переходы `RunStatus`, `NodeExecutionStatus`, `GateStatus`, `RunPublishStatus` остаются эквивалентными.
- Audit sequence (`sequenceNo`) строго монотонный на run и без пропусков при конкурентных событиях.
- Методы, вызываемые из orchestration сервисов, сохраняют прежние сигнатуры (через фасад или адаптеры).
- Unit/integration тесты для terminal/retry/publish/gate сценариев покрывают edge cases и конкуренцию.
- Проверка race-условий: cancel во время running node, publish retry после publish failed.
- Полный регресс: `cd backend && ./gradlew test`.
- По итогу отдельные tx-сервисы по агрегатам не больше `250-350` строк каждый.
