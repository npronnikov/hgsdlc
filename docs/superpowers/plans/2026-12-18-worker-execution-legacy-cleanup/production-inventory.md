# Инвентарь production перед очисткой

Ревизия `3ff8daebb`. Номера строк относятся к исходному коду. Для каждого потребителя приведены места выбора режима и судьба соответствующего механизма по шагам 7–8 [плана](plan.md).

### `WorkerGateConversationClient`

[backend/control-plane/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerGateConversationClient.java](../../../../backend/control-plane/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerGateConversationClient.java)

7 — оставить timeout, зависящий от действующей Gate session, и owner HTTP routing; удалить альтернативу до введения binding.

- L61 — `GateConversationTimeoutSettings settings, @Value(WorkerExecutionMode.V2_EXPRESSION) boolean ownedGateBinding) {`

### `WorkerModelCatalogClient`

[backend/control-plane/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerModelCatalogClient.java](../../../../backend/control-plane/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerModelCatalogClient.java)

8 — доступность текущего клиентского transport закрепить role predicate; mode-only condition удалить.

- L29 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `AssistantProposalController`

[backend/control-plane/src/main/java/ru/hgd/sdlc/adapters/rest/assistant/AssistantProposalController.java](../../../../backend/control-plane/src/main/java/ru/hgd/sdlc/adapters/rest/assistant/AssistantProposalController.java)

7 — удалить mode-injected флаг; оставить согласованный chat/proposal HTTP contract и авторизацию.

- L50 — `@Value(WorkerExecutionMode.V2_EXPRESSION)`

### `RunMcpPreflightService`

[backend/control-plane/src/main/java/ru/hgd/sdlc/application/execution/service/RunMcpPreflightService.java](../../../../backend/control-plane/src/main/java/ru/hgd/sdlc/application/execution/service/RunMcpPreflightService.java)

7 — использовать StoredCatalogContent и обязательную актуальную подготовку Run; прежний provider fallback удалить.

- L25 — `private final ObjectProvider<LegacyRunPreparation> legacyPreparation;`
- L30 — `FlowVersionQueries workflowRepository, ObjectProvider<LegacyRunPreparation> legacyPreparation,`

### `RunModelPreflightService`

[backend/control-plane/src/main/java/ru/hgd/sdlc/application/execution/service/RunModelPreflightService.java](../../../../backend/control-plane/src/main/java/ru/hgd/sdlc/application/execution/service/RunModelPreflightService.java)

7 — использовать текущий snapshot модели через catalog и актуальный preflight, удалить прежний LegacyRunPreparation fallback.

- L25 — `private final ObjectProvider<LegacyRunPreparation> legacyPreparation;`
- L32 — `ObjectProvider<LegacyRunPreparation> legacyPreparation,`

### `ExternalGatePreflightService`

[backend/control-plane/src/main/java/ru/hgd/sdlc/application/externalgate/service/ExternalGatePreflightService.java](../../../../backend/control-plane/src/main/java/ru/hgd/sdlc/application/externalgate/service/ExternalGatePreflightService.java)

7 — сохранить проверку разрешений и планирование текущего binding по catalog snapshot; убрать LegacyRunPreparation.

- L41 — `private final ObjectProvider<LegacyRunPreparation> legacyPreparation;`
- L49 — `ObjectProvider<LegacyRunPreparation> legacyPreparation,`

### `ProductOwnerFlowEligibility`

[backend/control-plane/src/main/java/ru/hgd/sdlc/application/project/service/ProductOwnerFlowEligibility.java](../../../../backend/control-plane/src/main/java/ru/hgd/sdlc/application/project/service/ProductOwnerFlowEligibility.java)

7 — оставить актуальную проверку допустимости published flow и gate policy по сохранённому catalog content.

- L21 — `private final Optional<LegacyRunPreparation> legacy;`
- L26 — `public ProductOwnerFlowEligibility(FlowVersionQueries workflows, Optional<LegacyRunPreparation> legacy,`

### `LegacyRuntimeMonitoring`

[backend/control-plane/src/main/java/ru/hgd/sdlc/application/serverstate/port/in/LegacyRuntimeMonitoring.java](../../../../backend/control-plane/src/main/java/ru/hgd/sdlc/application/serverstate/port/in/LegacyRuntimeMonitoring.java)

7 — удалить исторический порт/локальный механизм после переноса consumers; сохранить нужные текущие типы данных.

- L6 — `public interface LegacyRuntimeMonitoring {`

### `RuntimeMonitoringService`

[backend/control-plane/src/main/java/ru/hgd/sdlc/application/serverstate/service/RuntimeMonitoringService.java](../../../../backend/control-plane/src/main/java/ru/hgd/sdlc/application/serverstate/service/RuntimeMonitoringService.java)

7 — обязательные текущие observability reads; убрать fallback к локальному историческому порту.

- L15 — `private final ObjectProvider<LegacyRuntimeMonitoring> legacy;`
- L19 — `ObjectProvider<LegacyRuntimeMonitoring> legacy, WorkspaceCleanupLogViews cleanupLog) {`
- L60 — `private LegacyRuntimeMonitoring requireLegacy() {`

### `ApiBenchmarkCommandConfiguration`

[backend/control-plane/src/main/java/ru/hgd/sdlc/bootstrap/ApiBenchmarkCommandConfiguration.java](../../../../backend/control-plane/src/main/java/ru/hgd/sdlc/bootstrap/ApiBenchmarkCommandConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L11 — `@Conditional({ApiAuthConfiguration.PublicHttpRole.class, WorkerExecutionMode.V2Schema.class})`

### `ApiCatalogConfiguration`

[backend/control-plane/src/main/java/ru/hgd/sdlc/bootstrap/ApiCatalogConfiguration.java](../../../../backend/control-plane/src/main/java/ru/hgd/sdlc/bootstrap/ApiCatalogConfiguration.java)

5/8 — оставить каталог и публикацию, убрать прямую регистрацию catalog-pr-queue; действует scheduledCatalogPr в API.

- L28 — `if (jobs.legacyTimers()) {`

### `ApiGateCommandConfiguration`

[backend/control-plane/src/main/java/ru/hgd/sdlc/bootstrap/ApiGateCommandConfiguration.java](../../../../backend/control-plane/src/main/java/ru/hgd/sdlc/bootstrap/ApiGateCommandConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L42 — `@Conditional({ApiAuthConfiguration.PublicHttpRole.class, WorkerExecutionMode.V2Schema.class})`

### `ApiWorkerDrainConfiguration`

[backend/control-plane/src/main/java/ru/hgd/sdlc/bootstrap/ApiWorkerDrainConfiguration.java](../../../../backend/control-plane/src/main/java/ru/hgd/sdlc/bootstrap/ApiWorkerDrainConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L10 — `@Conditional({ApiAuthConfiguration.PublicHttpRole.class, WorkerExecutionMode.V2Schema.class})`

### `ApiTakeoverConfiguration`

[backend/control-plane/src/main/java/ru/hgd/sdlc/bootstrap/api/ApiTakeoverConfiguration.java](../../../../backend/control-plane/src/main/java/ru/hgd/sdlc/bootstrap/api/ApiTakeoverConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L15 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `WorkerLiveObservability`

[backend/modules/analytics/observability/src/main/java/ru/hgd/sdlc/application/serverstate/service/WorkerLiveObservability.java](../../../../backend/modules/analytics/observability/src/main/java/ru/hgd/sdlc/application/serverstate/service/WorkerLiveObservability.java)

7 — сохранить актуальную V2 ветвь и данные её контрактов, удалить исторические fallback/SQL/constructor flags после миграции тестов.

- L30 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `AssistantConversationCleanupImpl`

[backend/modules/assistant/src/main/java/ru/hgd/sdlc/adapters/persistence/assistant/AssistantConversationCleanupImpl.java](../../../../backend/modules/assistant/src/main/java/ru/hgd/sdlc/adapters/persistence/assistant/AssistantConversationCleanupImpl.java)

7 — сохранить durable owner cleanup, scope и транзакционные границы; убрать старый путь cleanup.

- L21 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `AssistantConversationOwnerStoreImpl`

[backend/modules/assistant/src/main/java/ru/hgd/sdlc/adapters/persistence/assistant/AssistantConversationOwnerStoreImpl.java](../../../../backend/modules/assistant/src/main/java/ru/hgd/sdlc/adapters/persistence/assistant/AssistantConversationOwnerStoreImpl.java)

7 — использовать актуальные persisted owner bindings, убрать альтернативные SQL контракты.

- L18 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `AssistantConversationOwnership`

[backend/modules/assistant/src/main/java/ru/hgd/sdlc/application/assistant/service/AssistantConversationOwnership.java](../../../../backend/modules/assistant/src/main/java/ru/hgd/sdlc/application/assistant/service/AssistantConversationOwnership.java)

7 — оставить владельца и разрешения conversation, убрать owner-less режим.

- L28 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `AssistantProposalService`

[backend/modules/assistant/src/main/java/ru/hgd/sdlc/application/assistant/service/AssistantProposalService.java](../../../../backend/modules/assistant/src/main/java/ru/hgd/sdlc/application/assistant/service/AssistantProposalService.java)

7 — сохранить актуальную V2 ветвь и данные её контрактов, удалить исторические fallback/SQL/constructor flags после миграции тестов.

- L54 — `@Value(WorkerExecutionMode.V2_EXPRESSION)`

### `AssistantTurnExecution`

[backend/modules/assistant/src/main/java/ru/hgd/sdlc/application/assistant/service/AssistantTurnExecution.java](../../../../backend/modules/assistant/src/main/java/ru/hgd/sdlc/application/assistant/service/AssistantTurnExecution.java)

7 — сохранить актуальную V2 ветвь и данные её контрактов, удалить исторические fallback/SQL/constructor flags после миграции тестов.

- L39 — `@Value(WorkerExecutionMode.V2_EXPRESSION)`

### `OwnedBenchmarkDispatchRepository`

[backend/modules/evaluation/execution/src/main/java/ru/hgd/sdlc/application/benchmark/OwnedBenchmarkDispatchRepository.java](../../../../backend/modules/evaluation/execution/src/main/java/ru/hgd/sdlc/application/benchmark/OwnedBenchmarkDispatchRepository.java)

7 — сохранить актуальную V2 ветвь и данные её контрактов, удалить исторические fallback/SQL/constructor flags после миграции тестов.

- L28 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `OwnedBenchmarkDispatcher`

[backend/modules/evaluation/execution/src/main/java/ru/hgd/sdlc/application/benchmark/OwnedBenchmarkDispatcher.java](../../../../backend/modules/evaluation/execution/src/main/java/ru/hgd/sdlc/application/benchmark/OwnedBenchmarkDispatcher.java)

7 — сохранить актуальную V2 ветвь и данные её контрактов, удалить исторические fallback/SQL/constructor flags после миграции тестов.

- L46 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `OwnedBenchmarkEvidenceService`

[backend/modules/evaluation/execution/src/main/java/ru/hgd/sdlc/application/benchmark/OwnedBenchmarkEvidenceService.java](../../../../backend/modules/evaluation/execution/src/main/java/ru/hgd/sdlc/application/benchmark/OwnedBenchmarkEvidenceService.java)

7 — сохранить актуальную V2 ветвь и данные её контрактов, удалить исторические fallback/SQL/constructor flags после миграции тестов.

- L25 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `OwnedBenchmarkGateDispatch`

[backend/modules/evaluation/execution/src/main/java/ru/hgd/sdlc/application/benchmark/OwnedBenchmarkGateDispatch.java](../../../../backend/modules/evaluation/execution/src/main/java/ru/hgd/sdlc/application/benchmark/OwnedBenchmarkGateDispatch.java)

7 — сохранить актуальную V2 ветвь и данные её контрактов, удалить исторические fallback/SQL/constructor flags после миграции тестов.

- L20 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `OwnedBenchmarkJudge`

[backend/modules/evaluation/execution/src/main/java/ru/hgd/sdlc/application/benchmark/OwnedBenchmarkJudge.java](../../../../backend/modules/evaluation/execution/src/main/java/ru/hgd/sdlc/application/benchmark/OwnedBenchmarkJudge.java)

7 — сохранить актуальную V2 ветвь и данные её контрактов, удалить исторические fallback/SQL/constructor flags после миграции тестов.

- L26 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `OwnedBenchmarkJudgeRepository`

[backend/modules/evaluation/execution/src/main/java/ru/hgd/sdlc/application/benchmark/OwnedBenchmarkJudgeRepository.java](../../../../backend/modules/evaluation/execution/src/main/java/ru/hgd/sdlc/application/benchmark/OwnedBenchmarkJudgeRepository.java)

7 — сохранить актуальную V2 ветвь и данные её контрактов, удалить исторические fallback/SQL/constructor flags после миграции тестов.

- L21 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `BenchmarkDeletionService`

[backend/modules/evaluation/workflow/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkDeletionService.java](../../../../backend/modules/evaluation/workflow/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkDeletionService.java)

7 — сохранить актуальную V2 ветвь и данные её контрактов, удалить исторические fallback/SQL/constructor flags после миграции тестов.

- L32 — `void configureQueue(@Value(WorkerExecutionMode.V2_EXPRESSION) boolean schemaV2,`

### `BenchmarkJudgeLogLookup`

[backend/modules/evaluation/workflow/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkJudgeLogLookup.java](../../../../backend/modules/evaluation/workflow/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkJudgeLogLookup.java)

7 — сохранить актуальную V2 ветвь и данные её контрактов, удалить исторические fallback/SQL/constructor flags после миграции тестов.

- L20 — `@Value(WorkerExecutionMode.V2_EXPRESSION)`

### `IdentityCommandRoleCondition`

[backend/modules/identity/src/main/java/ru/hgd/sdlc/application/auth/IdentityCommandRoleCondition.java](../../../../backend/modules/identity/src/main/java/ru/hgd/sdlc/application/auth/IdentityCommandRoleCondition.java)

5/8 — разрешить identity commands текущим публичным ролям; полностью убрать legacy scheduler условие доступа Worker к глобальному DML.

- L17 — `boolean legacy = environment.getProperty("hgsdlc.scheduler.legacy-timers", Boolean.class,`

### `AiNodeExecutionService`

[backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java](../../../../backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java)

7 — убрать LegacyTransitions и старый execute; сохранить актуальный owned attempt, prompt, output и общие helpers.

- L200 — `public boolean execute(LegacyTransitions stepService, RunEntity run, NodeModel node, NodeExecutionEntity execution) {`
- L586 — `LegacyTransitions stepService, RunEntity run, NodeModel node, NodeExecutionEntity execution,`
- L629 — `LegacyTransitions stepService, RunEntity run, NodeModel node, NodeExecutionEntity execution,`
- L1136 — `LegacyTransitions stepService, RunEntity run, NodeModel node, NodeExecutionEntity execution,`
- L1587 — `public interface LegacyTransitions {`

### `GateAskService`

[backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/service/GateAskService.java](../../../../backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/service/GateAskService.java)

7 — сохранить актуальную V2 ветвь и данные её контрактов, удалить исторические fallback/SQL/constructor flags после миграции тестов.

- L110 — `void configureOwnedGateBinding(@Value(WorkerExecutionMode.V2_EXPRESSION) boolean enabled,`

### `LegacyRunCreationWorkspace`

[backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/service/LegacyRunCreationWorkspace.java](../../../../backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/service/LegacyRunCreationWorkspace.java)

7 — удалить исторический порт/локальный механизм после переноса consumers; сохранить нужные текущие типы данных.

- L21 — `public class LegacyRunCreationWorkspace {`
- L22 — `private static final Logger log = LoggerFactory.getLogger(LegacyRunCreationWorkspace.class);`

### `LocalRunWorkspaceCleanup`

[backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/service/LocalRunWorkspaceCleanup.java](../../../../backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/service/LocalRunWorkspaceCleanup.java)

7 — удалить исторический порт/локальный механизм после переноса consumers; сохранить нужные текущие типы данных.

- L21 — `public class LocalRunWorkspaceCleanup implements LegacyRunWorkspaceCleanup {`
- L22 — `private static final Logger log = LoggerFactory.getLogger(LocalRunWorkspaceCleanup.class);`

### `WorkerScheduleLeadership`

[backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/service/WorkerScheduleLeadership.java](../../../../backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/service/WorkerScheduleLeadership.java)

5/8 — удалить прежнее выполнение по избранию Worker; актуальная операция выполняется обработчиком db-scheduler.

- L15 — `public final class WorkerScheduleLeadership implements ScheduleLeadership {`
- L21 — `public WorkerScheduleLeadership(WorkerRegistrationSession session, WorkerRegistryRepository registry,`

### `OwnedExternalGateCallbackResolver`

[backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/externalgate/service/OwnedExternalGateCallbackResolver.java](../../../../backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/externalgate/service/OwnedExternalGateCallbackResolver.java)

7 — сохранить актуальную V2 ветвь и данные её контрактов, удалить исторические fallback/SQL/constructor flags после миграции тестов.

- L60 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `OwnedExternalGateCompletionTxService`

[backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/externalgate/service/OwnedExternalGateCompletionTxService.java](../../../../backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/externalgate/service/OwnedExternalGateCompletionTxService.java)

7 — сохранить актуальную V2 ветвь и данные её контрактов, удалить исторические fallback/SQL/constructor flags после миграции тестов.

- L18 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `OwnedExternalGateWork`

[backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/externalgate/service/OwnedExternalGateWork.java](../../../../backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/externalgate/service/OwnedExternalGateWork.java)

7 — сохранить актуальную V2 ветвь и данные её контрактов, удалить исторические fallback/SQL/constructor flags после миграции тестов.

- L43 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `OwnedExternalGateWorker`

[backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/externalgate/service/OwnedExternalGateWorker.java](../../../../backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/externalgate/service/OwnedExternalGateWorker.java)

7 — сохранить актуальную V2 ветвь и данные её контрактов, удалить исторические fallback/SQL/constructor flags после миграции тестов.

- L34 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `OwnedRunScheduleStateImpl`

[backend/modules/orchestration/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/OwnedRunScheduleStateImpl.java](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/OwnedRunScheduleStateImpl.java)

7 — сохранить актуальную V2 ветвь и данные её контрактов, удалить исторические fallback/SQL/constructor flags после миграции тестов.

- L20 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `RunWorkerQueueRepositoryImpl`

[backend/modules/orchestration/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunWorkerQueueRepositoryImpl.java](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunWorkerQueueRepositoryImpl.java)

7 — актуальный owned queue SQL: due external gate, benchmark preparation, dispatch-only/eligible stages, pagination и fencing; убрать schema flag и предыдущие запросы.

- L97 — `@Value(WorkerExecutionMode.V2_EXPRESSION) boolean schemaV2Enabled, WorkerSettingQueries settings) {`

### `WorkerRegistryRepositoryImpl`

[backend/modules/orchestration/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/WorkerRegistryRepositoryImpl.java](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/WorkerRegistryRepositoryImpl.java)

5/8 — убрать прежнюю election семантику и записи schedule_leader при смене состояния; сохраняются incarnation, heartbeat, admission, DB clock, owner fence.

- L56 — `environment.getProperty("hgsdlc.scheduler.legacy-timers", Boolean.class,`

### `WorkspaceCleanupQueueImpl`

[backend/modules/orchestration/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/WorkspaceCleanupQueueImpl.java](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/WorkspaceCleanupQueueImpl.java)

7 — сохранить актуальную V2 ветвь и данные её контрактов, удалить исторические fallback/SQL/constructor flags после миграции тестов.

- L22 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `OwnedExternalGateCallbackRepositoryImpl`

[backend/modules/orchestration/src/main/java/ru/hgd/sdlc/adapters/persistence/externalgate/OwnedExternalGateCallbackRepositoryImpl.java](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/adapters/persistence/externalgate/OwnedExternalGateCallbackRepositoryImpl.java)

7 — актуальный receipt SQL и owner processing; удалить прежний schema flag.

- L19 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `LegacyRunPreparation`

[backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/port/out/LegacyRunPreparation.java](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/port/out/LegacyRunPreparation.java)

7 — удалить исторический порт/локальный механизм после переноса consumers; сохранить нужные текущие типы данных.

- L11 — `public interface LegacyRunPreparation {`

### `LegacyRunWorkspaceCleanup`

[backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/port/out/LegacyRunWorkspaceCleanup.java](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/port/out/LegacyRunWorkspaceCleanup.java)

7 — удалить исторический порт/локальный механизм после переноса consumers; сохранить нужные текущие типы данных.

- L9 — `public interface LegacyRunWorkspaceCleanup {`

### `AssistantExecutionOwnerAccess`

[backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/service/AssistantExecutionOwnerAccess.java](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/service/AssistantExecutionOwnerAccess.java)

7 — сохранить актуальную V2 ветвь и данные её контрактов, удалить исторические fallback/SQL/constructor flags после миграции тестов.

- L30 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `RunCleanupService`

[backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/service/RunCleanupService.java](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/service/RunCleanupService.java)

7 — current purge contract (preview, exclusions, retry reserve, durable queue) без LocalRunWorkspaceCleanup.

- L41 — `private final Optional<LegacyRunWorkspaceCleanup> legacyWorkspaceCleanup;`

### `RunCleanupTxService`

[backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/service/RunCleanupTxService.java](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/service/RunCleanupTxService.java)

7 — durable owner cleanup queue в транзакции metadata purge; убрать условную инъекцию прежнего синхронного удаления.

- L76 — `void configureQueue(@Value(WorkerExecutionMode.V2_EXPRESSION) boolean schemaV2,`

### `RunCreationPreparationService`

[backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/service/RunCreationPreparationService.java](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/service/RunCreationPreparationService.java)

7 — оставить StoredCatalogContent и актуальный admission/snapshot/материализацию владельца; удалить LegacyRunPreparation, используемый тип StoredUserFile перенести в действующий контракт.

- L107 — `private final ObjectProvider<LegacyRunPreparation> legacyPreparation;`

### `RunReadQueryService`

[backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/service/RunReadQueryService.java](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/service/RunReadQueryService.java)

7 — сохранить публичные detached read projections, owner scope и freshness; убрать флаг и fallback интерпретации pre-V2 данных.

- L62 — `@Value(WorkerExecutionMode.V2_EXPRESSION)`

### `LegacyExternalGateCallbackResolution`

[backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/externalgate/port/out/LegacyExternalGateCallbackResolution.java](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/externalgate/port/out/LegacyExternalGateCallbackResolution.java)

7 — удалить исторический порт/локальный механизм после переноса consumers; сохранить нужные текущие типы данных.

- L8 — `public interface LegacyExternalGateCallbackResolution {`

### `ExternalGateCallbackService`

[backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/externalgate/service/ExternalGateCallbackService.java](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/externalgate/service/ExternalGateCallbackService.java)

7 — callback сохраняет receipt и wake after commit; удалить legacy resolution, сохранить policy, deduplication и owner/incarnation.

- L64 — `private final Optional<LegacyExternalGateCallbackResolution> legacyResolution;`
- L92 — `Optional<LegacyExternalGateCallbackResolution> legacyResolution,`

### `ExternalGateScheduleBindingService`

[backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/externalgate/service/ExternalGateScheduleBindingService.java](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/externalgate/service/ExternalGateScheduleBindingService.java)

7 — сохранить актуальную V2 ветвь и данные её контрактов, удалить исторические fallback/SQL/constructor flags после миграции тестов.

- L24 — `private final Optional<LegacyRunPreparation> contents;`
- L28 — `public ExternalGateScheduleBindingService(FlowVersionQueries workflows, Optional<LegacyRunPreparation> contents,`

### `ApiReworkCheckpointConfiguration`

[backend/modules/orchestration/src/main/java/ru/hgd/sdlc/bootstrap/ApiReworkCheckpointConfiguration.java](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/bootstrap/ApiReworkCheckpointConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L18 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `ApiRunCancellationConfiguration`

[backend/modules/orchestration/src/main/java/ru/hgd/sdlc/bootstrap/ApiRunCancellationConfiguration.java](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/bootstrap/ApiRunCancellationConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L10 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `RuntimeSettingsAssembler`

[backend/modules/runtime-settings/src/main/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssembler.java](../../../../backend/modules/runtime-settings/src/main/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssembler.java)

7 — сохранить актуальную V2 ветвь и данные её контрактов, удалить исторические fallback/SQL/constructor flags после миграции тестов.

- L31 — `@Value(WorkerExecutionMode.MANAGED_EXPRESSION)`

### `WorkerObservabilityHttpClient`

[backend/runtime-composition/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerObservabilityHttpClient.java](../../../../backend/runtime-composition/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerObservabilityHttpClient.java)

7 — сохранить актуальную V2 ветвь и данные её контрактов, удалить исторические fallback/SQL/constructor flags после миграции тестов.

- L36 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `AssistantCleanupQueueBridge`

[backend/runtime-composition/src/main/java/ru/hgd/sdlc/adapters/persistence/assistant/AssistantCleanupQueueBridge.java](../../../../backend/runtime-composition/src/main/java/ru/hgd/sdlc/adapters/persistence/assistant/AssistantCleanupQueueBridge.java)

7 — сохранить актуальную V2 ветвь и данные её контрактов, удалить исторические fallback/SQL/constructor flags после миграции тестов.

- L14 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `AssistantOwnerRoutingBridge`

[backend/runtime-composition/src/main/java/ru/hgd/sdlc/application/assistant/service/AssistantOwnerRoutingBridge.java](../../../../backend/runtime-composition/src/main/java/ru/hgd/sdlc/application/assistant/service/AssistantOwnerRoutingBridge.java)

7 — сохранить актуальную V2 ветвь и данные её контрактов, удалить исторические fallback/SQL/constructor flags после миграции тестов.

- L18 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `BenchmarkCaseOwnershipAdapter`

[backend/runtime-composition/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkCaseOwnershipAdapter.java](../../../../backend/runtime-composition/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkCaseOwnershipAdapter.java)

7 — сохранить актуальную V2 ветвь и данные её контрактов, удалить исторические fallback/SQL/constructor flags после миграции тестов.

- L12 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `BenchmarkEvidenceCleanupQueueAdapter`

[backend/runtime-composition/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkEvidenceCleanupQueueAdapter.java](../../../../backend/runtime-composition/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkEvidenceCleanupQueueAdapter.java)

7 — сохранить актуальную V2 ветвь и данные её контрактов, удалить исторические fallback/SQL/constructor flags после миграции тестов.

- L10 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `OwnedRunAdmissionConfiguration`

[backend/runtime-composition/src/main/java/ru/hgd/sdlc/bootstrap/OwnedRunAdmissionConfiguration.java](../../../../backend/runtime-composition/src/main/java/ru/hgd/sdlc/bootstrap/OwnedRunAdmissionConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L19 — `@Conditional({WorkerExecutionMode.Managed.class, OwnedRunAdmissionConfiguration.AdmissionRole.class})`
- L39 — `|| WorkerExecutionMode.from(environment).schemaV2();`

### `RoleApplication`

[backend/runtime-composition/src/main/java/ru/hgd/sdlc/bootstrap/RoleApplication.java](../../../../backend/runtime-composition/src/main/java/ru/hgd/sdlc/bootstrap/RoleApplication.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L20 — `"hgsdlc.scheduler.enabled", "true", "hgsdlc.scheduler.legacy-timers", "false"));`

### `RunModelCatalogConfiguration`

[backend/runtime-composition/src/main/java/ru/hgd/sdlc/bootstrap/RunModelCatalogConfiguration.java](../../../../backend/runtime-composition/src/main/java/ru/hgd/sdlc/bootstrap/RunModelCatalogConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L28 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `WorkerSchemaRuntimeConfiguration`

[backend/runtime-composition/src/main/java/ru/hgd/sdlc/bootstrap/WorkerSchemaRuntimeConfiguration.java](../../../../backend/runtime-composition/src/main/java/ru/hgd/sdlc/bootstrap/WorkerSchemaRuntimeConfiguration.java)

8 — убрать legacy admission и mode conditions; сохранить обязательный WorkerSchemaAdmission, current metrics naming и запрет drop-first/retired migration flags.

- L32 — `if (WorkerExecutionMode.from(environment).schemaV2()`
- L40 — `@Conditional(WorkerExecutionMode.PreviousSchema.class)`
- L54 — `@Conditional(WorkerExecutionMode.V2Schema.class)`
- L60 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `WorkerMetricBindingsConfiguration`

[backend/runtime-composition/src/main/java/ru/hgd/sdlc/bootstrap/analytics/WorkerMetricBindingsConfiguration.java](../../../../backend/runtime-composition/src/main/java/ru/hgd/sdlc/bootstrap/analytics/WorkerMetricBindingsConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L32 — `@Override public boolean workerScoped() { return WorkerExecutionMode.from(environment).schemaV2(); }`

### `JobRegistry`

[backend/runtime-composition/src/main/java/ru/hgd/sdlc/bootstrap/scheduling/JobRegistry.java](../../../../backend/runtime-composition/src/main/java/ru/hgd/sdlc/bootstrap/scheduling/JobRegistry.java)

5/8 — убрать legacyTimers flag, сохранить существующую регистрацию необходимых локальных задач.

- L46 — `public boolean legacyTimers() {`
- L47 — `return SystemJobs.legacyTimers(context.getEnvironment());`

### `SchedulerReceiverConfiguration`

[backend/runtime-composition/src/main/java/ru/hgd/sdlc/bootstrap/scheduling/SchedulerReceiverConfiguration.java](../../../../backend/runtime-composition/src/main/java/ru/hgd/sdlc/bootstrap/scheduling/SchedulerReceiverConfiguration.java)

5/8 — сохранить receiver в Worker/Standalone при scheduler.enabled=true, выключать при disabled; убрать проверку legacy-timers.

- L41 — `if (env.getProperty("hgsdlc.scheduler.legacy-timers", Boolean.class, false)) {`

### `SystemJobConfiguration`

[backend/runtime-composition/src/main/java/ru/hgd/sdlc/bootstrap/scheduling/SystemJobConfiguration.java](../../../../backend/runtime-composition/src/main/java/ru/hgd/sdlc/bootstrap/scheduling/SystemJobConfiguration.java)

5/8 — оставить локальный JobRegistry для физических таймеров; убрать cron assistant-chat-expiry, который выполняет API Scheduler.

- L11 — `if (jobs.legacyTimers()) {`

### `SystemJobs`

[backend/runtime-composition/src/main/java/ru/hgd/sdlc/bootstrap/scheduling/SystemJobs.java](../../../../backend/runtime-composition/src/main/java/ru/hgd/sdlc/bootstrap/scheduling/SystemJobs.java)

5/8 — убрать LegacyTimers selector и obsolete registrations; сохранить используемые Worker local jobs и interval contracts.

- L70 — `public static boolean legacyTimers(Environment environment) {`
- L72 — `return !scheduler && environment.getProperty("hgsdlc.scheduler.legacy-timers", Boolean.class, true);`
- L75 — `public static final class LegacyTimers implements org.springframework.context.annotation.Condition {`
- L79 — `return legacyTimers(context.getEnvironment());`

### `WorkerExecutionMode`

[backend/shared-kernel/src/main/java/ru/hgd/sdlc/application/execution/support/WorkerExecutionMode.java](../../../../backend/shared-kernel/src/main/java/ru/hgd/sdlc/application/execution/support/WorkerExecutionMode.java)

8 — удалить enum, marker и выражения выбора после перехода всех контекстов.

- L10 — `public enum WorkerExecutionMode {`
- L14 — `"#{T(ru.hgd.sdlc.application.execution.support.WorkerExecutionMode).from(environment)";`
- L20 — `private static final boolean FIXTURES_AVAILABLE = WorkerExecutionMode.class.getClassLoader()`
- L23 — `public static WorkerExecutionMode from(Environment environment) {`

### `ApplicationRoleComponentFilter`

[backend/standalone/src/main/java/ru/hgd/sdlc/bootstrap/ApplicationRoleComponentFilter.java](../../../../backend/standalone/src/main/java/ru/hgd/sdlc/bootstrap/ApplicationRoleComponentFilter.java)

8 — сохранить именно текущую V2 ролевую семантику, убрать ownedRuntime/workerSchema/legacyScheduler и исторические тестовые классы из scan restrictions.

- L81 — `ownedRuntime = WorkerExecutionMode.from(environment).managed();`
- L82 — `workerSchema = WorkerExecutionMode.from(environment).schemaV2();`
- L83 — `legacyScheduler = ru.hgd.sdlc.bootstrap.scheduling.SystemJobs.legacyTimers(environment);`

### `HgdSdlcApplication`

[backend/standalone/src/main/java/ru/hgd/sdlc/bootstrap/HgdSdlcApplication.java](../../../../backend/standalone/src/main/java/ru/hgd/sdlc/bootstrap/HgdSdlcApplication.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L158 — `"hgsdlc.scheduler.legacy-timers", "false"));`

### `OwnedGateAdmissionConfiguration`

[backend/standalone/src/main/java/ru/hgd/sdlc/bootstrap/OwnedGateAdmissionConfiguration.java](../../../../backend/standalone/src/main/java/ru/hgd/sdlc/bootstrap/OwnedGateAdmissionConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L10 — `@Conditional({WorkerExecutionMode.Managed.class, OwnedRunAdmissionConfiguration.AdmissionRole.class})`

### `OwnedRunApiConfiguration`

[backend/standalone/src/main/java/ru/hgd/sdlc/bootstrap/OwnedRunApiConfiguration.java](../../../../backend/standalone/src/main/java/ru/hgd/sdlc/bootstrap/OwnedRunApiConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L18 — `@Conditional({WorkerExecutionMode.Managed.class, OwnedRunApiConfiguration.ApiRole.class})`

### `RuntimeSchedulingConfig`

[backend/standalone/src/main/java/ru/hgd/sdlc/bootstrap/RuntimeSchedulingConfig.java](../../../../backend/standalone/src/main/java/ru/hgd/sdlc/bootstrap/RuntimeSchedulingConfig.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L26 — `this.ownedRuntime = WorkerExecutionMode.from(environment).managed();`

### `StandaloneBenchmarkConfiguration`

[backend/standalone/src/main/java/ru/hgd/sdlc/bootstrap/StandaloneBenchmarkConfiguration.java](../../../../backend/standalone/src/main/java/ru/hgd/sdlc/bootstrap/StandaloneBenchmarkConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L20 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `StandaloneTakeoverConfiguration`

[backend/standalone/src/main/java/ru/hgd/sdlc/bootstrap/StandaloneTakeoverConfiguration.java](../../../../backend/standalone/src/main/java/ru/hgd/sdlc/bootstrap/StandaloneTakeoverConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L26 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `StandaloneV2RunConfiguration`

[backend/standalone/src/main/java/ru/hgd/sdlc/bootstrap/StandaloneV2RunConfiguration.java](../../../../backend/standalone/src/main/java/ru/hgd/sdlc/bootstrap/StandaloneV2RunConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L28 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `WorkerRuntimeConfiguration`

[backend/standalone/src/main/java/ru/hgd/sdlc/bootstrap/WorkerRuntimeConfiguration.java](../../../../backend/standalone/src/main/java/ru/hgd/sdlc/bootstrap/WorkerRuntimeConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L17 — `@Conditional({WorkerExecutionMode.Managed.class, RuntimeRole.class})`
- L21 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `WorkerAssistantConversationController`

[backend/worker/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerAssistantConversationController.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerAssistantConversationController.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L30 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `WorkerBenchmarkJudgeLogController`

[backend/worker/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerBenchmarkJudgeLogController.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerBenchmarkJudgeLogController.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L25 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `WorkerBenchmarkSourceController`

[backend/worker/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerBenchmarkSourceController.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerBenchmarkSourceController.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L23 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `WorkerModelCatalogController`

[backend/worker/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerModelCatalogController.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerModelCatalogController.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L18 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `WorkerObservabilityController`

[backend/worker/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerObservabilityController.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerObservabilityController.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L31 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `WorkerWorkspaceCleanupController`

[backend/worker/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerWorkspaceCleanupController.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerWorkspaceCleanupController.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L22 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `AssistantAcpSessionStore`

[backend/worker/src/main/java/ru/hgd/sdlc/adapters/plugin/assistant/AssistantAcpSessionStore.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/adapters/plugin/assistant/AssistantAcpSessionStore.java)

7 — сохранить актуальную V2 ветвь и данные её контрактов, удалить исторические fallback/SQL/constructor flags после миграции тестов.

- L82 — `@Value(WorkerExecutionMode.V2_EXPRESSION)`

### `OwnedBenchmarkCheckout`

[backend/worker/src/main/java/ru/hgd/sdlc/application/benchmark/OwnedBenchmarkCheckout.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/application/benchmark/OwnedBenchmarkCheckout.java)

7 — сохранить актуальную V2 ветвь и данные её контрактов, удалить исторические fallback/SQL/constructor flags после миграции тестов.

- L28 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `WorkerAssistantExecutionConfiguration`

[backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerAssistantExecutionConfiguration.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerAssistantExecutionConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L50 — `|| !WorkerExecutionMode.from(environment).schemaV2();`

### `WorkerBenchmarkReadConfiguration`

[backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerBenchmarkReadConfiguration.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerBenchmarkReadConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L43 — `@Conditional(WorkerExecutionMode.V2Schema.class)`
- L55 — `|| !WorkerExecutionMode.from(environment).schemaV2();`

### `WorkerBenchmarkReportConfiguration`

[backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerBenchmarkReportConfiguration.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerBenchmarkReportConfiguration.java)

5/8 — удалить прежнее выполнение по избранию Worker; актуальная операция выполняется обработчиком db-scheduler.

- L17 — `@Conditional({WorkerExecutionMode.V2Schema.class, RuntimeRole.class, SystemJobs.LegacyTimers.class})`
- L18 — `@Import(WorkerScheduleLeadershipConfiguration.class)`
- L28 — `WorkerBenchmarkReportTimer workerBenchmarkReportTimer(BenchmarkReportPublication reports,`
- L29 — `WorkerScheduleLeadership leadership) {`
- L30 — `return new WorkerBenchmarkReportTimer(reports, leadership);`

### `WorkerBenchmarkReportReadsConfiguration`

[backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerBenchmarkReportReadsConfiguration.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerBenchmarkReportReadsConfiguration.java)

5/8 — оставить текущие read-only queries Worker, убрать NoLegacyTimers condition и старый report writer.

- L12 — `@Conditional(WorkerBenchmarkReportReadsConfiguration.NoLegacyTimers.class)`
- L15 — `static final class NoLegacyTimers implements Condition {`
- L17 — `return !SystemJobs.legacyTimers(context.getEnvironment());`

### `WorkerBenchmarkReportTimer`

[backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerBenchmarkReportTimer.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerBenchmarkReportTimer.java)

5/8 — удалить прежнее выполнение по избранию Worker; актуальная операция выполняется обработчиком db-scheduler.

- L6 — `public record WorkerBenchmarkReportTimer(BenchmarkReportPublication reports, WorkerScheduleLeadership leadership) {`

### `WorkerBenchmarkRuntimeConfiguration`

[backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerBenchmarkRuntimeConfiguration.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerBenchmarkRuntimeConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L29 — `@Conditional({WorkerExecutionMode.V2Schema.class, RuntimeRole.class})`

### `WorkerDrainConfiguration`

[backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerDrainConfiguration.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerDrainConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L30 — `@Conditional(WorkerExecutionMode.Managed.class)`
- L44 — `@Conditional(WorkerExecutionMode.Managed.class)`

### `WorkerGateConversationConfiguration`

[backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerGateConversationConfiguration.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerGateConversationConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L28 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `WorkerMetricOwnershipConfiguration`

[backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerMetricOwnershipConfiguration.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerMetricOwnershipConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L14 — `@Conditional({WorkerExecutionMode.V2Schema.class, RuntimeRole.class})`
- L18 — `ObjectProvider<WorkerScheduleLeadership> leaders) {`

### `WorkerMetricSamplingConfiguration`

[backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerMetricSamplingConfiguration.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerMetricSamplingConfiguration.java)

5/8 — сохранить worker-local metric sampler; убрать глобальный prune из Worker.

- L51 — `if (jobRegistry.legacyTimers()) {`

### `WorkerModelCatalogConfiguration`

[backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerModelCatalogConfiguration.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerModelCatalogConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L21 — `@Conditional({WorkerExecutionMode.V2Schema.class, RuntimeRole.class})`

### `WorkerObservabilityConfiguration`

[backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerObservabilityConfiguration.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerObservabilityConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L22 — `@Conditional({WorkerExecutionMode.V2Schema.class, RuntimeRole.class})`

### `WorkerOwnedDispatchConfiguration`

[backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerOwnedDispatchConfiguration.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerOwnedDispatchConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L34 — `@Conditional({WorkerExecutionMode.Managed.class, RuntimeRole.class})`

### `WorkerProcessConfiguration`

[backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerProcessConfiguration.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerProcessConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L43 — `@Conditional(WorkerExecutionMode.Managed.class)`
- L114 — `@Conditional(WorkerExecutionMode.Managed.class)`
- L133 — `@Conditional(WorkerExecutionMode.Managed.class)`
- L139 — `@Conditional(WorkerExecutionMode.Managed.class)`

### `WorkerRuntimeTimersConfiguration`

[backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerRuntimeTimersConfiguration.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerRuntimeTimersConfiguration.java)

5/8 — сохранить WorkerRegistrationSession, локальные heartbeat/queue, settings и polling handler; снять externalGatePollTimer registration.

- L45 — `@Conditional(WorkerExecutionMode.Managed.class)`
- L51 — `@Conditional(WorkerExecutionMode.Managed.class)`
- L62 — `@Conditional(WorkerExecutionMode.V2Schema.class)`
- L69 — `@Conditional({WorkerExecutionMode.V2Schema.class, LegacyTimers.class})`
- L74 — `static final class LegacyTimers implements Condition {`
- L76 — `return SystemJobs.legacyTimers(context.getEnvironment());`

### `WorkerScheduleDispatchConfiguration`

[backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerScheduleDispatchConfiguration.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerScheduleDispatchConfiguration.java)

5/8 — сохранить RuntimeStartupAdmission и применимые календарные contracts, удалить импорт legacy dispatch и election конфигурации.

- L14 — `@Conditional(SystemJobs.LegacyTimers.class)`
- L15 — `@Import({RunScheduleDispatchJob.class, WorkerScheduleLeadershipConfiguration.class})`

### `WorkerScheduleLeadershipConfiguration`

[backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerScheduleLeadershipConfiguration.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerScheduleLeadershipConfiguration.java)

5/8 — удалить прежнее выполнение по избранию Worker; актуальная операция выполняется обработчиком db-scheduler.

- L12 — `@Conditional(SystemJobs.LegacyTimers.class)`
- L13 — `class WorkerScheduleLeadershipConfiguration {`
- L15 — `WorkerScheduleLeadership workerScheduleLeadership(WorkerRegistrationSession session, WorkerRegistryRepository registry,`
- L17 — `return new WorkerScheduleLeadership(session, registry, settings::findById, transactions);`

### `WorkerSettingsConfiguration`

[backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerSettingsConfiguration.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerSettingsConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L27 — `@Conditional({WorkerExecutionMode.Managed.class, RuntimeRole.class})`

### `WorkerWakeConfiguration`

[backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerWakeConfiguration.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerWakeConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L33 — `@Conditional(WorkerExecutionMode.Managed.class)`
- L41 — `@Conditional(WorkerExecutionMode.Managed.class)`

### `WorkerWorkspaceCleanupConfiguration`

[backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerWorkspaceCleanupConfiguration.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerWorkspaceCleanupConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L27 — `@Conditional({WorkerExecutionMode.V2Schema.class, RuntimeRole.class})`

### `WorkerWorkspacePreparationConfiguration`

[backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerWorkspacePreparationConfiguration.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerWorkspacePreparationConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L34 — `@Conditional({WorkerExecutionMode.V2Schema.class, RuntimeRole.class})`

### `WorkerSchedulerConfiguration`

[backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/scheduler/WorkerSchedulerConfiguration.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/scheduler/WorkerSchedulerConfiguration.java)

8 — сохранить действующий V2 набор beans/endpoint и самостоятельные role/transport/feature predicates, удалить условия прежнего режима.

- L28 — `@Conditional(WorkerExecutionMode.V2Schema.class)`

### `WorkerSystemJobs`

[backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/worker/WorkerSystemJobs.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/worker/WorkerSystemJobs.java)

5/8 — сохранить локальные ACP process sweep, deferred cleanup и session sweep; старые Run/PR/Benchmark timers заменены db-scheduler.

- L22 — `if (SystemJobs.legacyTimers(environment)) {`
- L31 — `new Step<>(WorkerBenchmarkReportTimer.class, job -> job::publish));`

Всего файлов с прямыми непустыми совпадениями в production — 111.

## Исторические тестовые реализации и прямые consumers

Тестовые классы с enum и дополнительные альтернативные исполнители из плана. Ссылки по типу включают imports, конструкторы, моки, wiring и assertions об отсутствии класса; конкретное использование необходимо учитывать при переносе.

### `AcpCapacityScheduler`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCapacityScheduler.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCapacitySchedulerTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/ApiRoleContextTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/OwnedStandaloneRuntimePostgresTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/WorkerRoleContextTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/AiClarificationRestartIntegrationTest.java`

### `AiNodeExecutor`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/executor/AiNodeExecutor.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/PluginAdaptersConfig.java`

### `CommandNodeExecutor`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/executor/CommandNodeExecutor.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/PluginAdaptersConfig.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/CommandNodeExecutorTest.java`

### `ExternalGateNodeExecutor`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/executor/ExternalGateNodeExecutor.java`. Удалить после миграции consumers.

- Прямых Java-consumers не обнаружено; проверить регистрацию Spring.

### `HumanApprovalNodeExecutor`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/executor/HumanApprovalNodeExecutor.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/HumanApprovalNodeExecutorTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/PluginAdaptersConfig.java`

### `HumanInputNodeExecutor`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/executor/HumanInputNodeExecutor.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/HumanInputNodeExecutorTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/PluginAdaptersConfig.java`

### `LocalRunWorkerAdapter`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/executor/LocalRunWorkerAdapter.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/QueuedRunDispatchTest.java`

### `TerminalNodeExecutor`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/executor/TerminalNodeExecutor.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/PluginAdaptersConfig.java`

### `BenchmarkReportController`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/rest/benchmark/BenchmarkReportController.java`. Удалить после миграции consumers.

- Прямых Java-consumers не обнаружено; проверить регистрацию Spring.

### `BenchmarkRunController`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/rest/benchmark/BenchmarkRunController.java`. Удалить после миграции consumers.

- Прямых Java-consumers не обнаружено; проверить регистрацию Spring.

### `LegacyRuntimeController`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/rest/runtime/LegacyRuntimeController.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/rest/runtime/ReworkCommentInclusionContractTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/RuntimeArchitectureTest.java`

### `RuntimeRestMapper`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/rest/runtime/LegacyRuntimeController.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/rest/runtime/ReworkCommentInclusionContractTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapperTest.java`

### `BenchmarkDispatcher`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/BenchmarkDispatcher.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/rest/benchmark/BenchmarkRunController.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/BenchmarkCheckoutTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/BenchmarkDispatcherLifecycleTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/BenchmarkDispatcherModelTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/BenchmarkJdbcTimeBindingTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/BenchmarkLegacyTimersTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/HistoricalBenchmarkConfiguration.java`

### `BenchmarkEvidenceService`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/BenchmarkEvidenceService.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/BenchmarkEvidenceRecoveryTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/BenchmarkEvidenceWorkspaceTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/BenchmarkJdbcTimeBindingTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/BenchmarkLegacyTimersTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/HistoricalBenchmarkConfiguration.java`

### `BenchmarkJudgeService`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/BenchmarkJudgeService.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/rest/benchmark/BenchmarkReportController.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/BenchmarkEvidenceRecoveryTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/BenchmarkEvidenceWorkspaceTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/BenchmarkJdbcTimeBindingTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/BenchmarkJudgeComparativeValidationTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/BenchmarkJudgeSchemaTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/BenchmarkJudgeServiceRetryTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/BenchmarkLegacyTimersTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/HistoricalBenchmarkConfiguration.java`

### `BenchmarkReportService`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/BenchmarkReportService.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/rest/benchmark/BenchmarkReportController.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/BenchmarkDecisionTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/BenchmarkLegacyTimersTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/BenchmarkRecommendationPolicyTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/BenchmarkReportComparisonTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/WorkerBenchmarkPostgresTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/WorkerBenchmarkReportPostgresTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/HistoricalBenchmarkConfiguration.java`

### `RunStateTxService`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/RunStateTxService.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/BenchmarkDispatcher.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/BenchmarkDispatcherLifecycleTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/BenchmarkDispatcherModelTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/GateAskProcessOwnershipTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/GateDecisionService.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/GateReviewFinalizationTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/HumanApprovalNodeExecutorTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/HumanInputNodeExecutorTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/LegacyRunStepService.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/QueuedRunDispatchTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/RevisitOrchestrationService.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/RunGateOrchestrationService.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/RuntimeCommandService.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/RuntimeRoleReviewQueryTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/support/GateTransitionService.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/externalgate/service/ExternalGateResolutionService.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/externalgate/ExternalGateResolutionServiceTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/AiClarificationRestartIntegrationTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/CreateRunAtomicityIntegrationTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/OwnedRunCreationPostgresTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/OwnedRunStopPostgresTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/PerAttemptRetryIntegrationTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/PerAttemptReworkIntegrationTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/PerAttemptReworkTransitionIntegrationTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/RunCreationPostgresTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/RunStartFailurePostgresTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/RuntimeArchitectureTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/RuntimeGateDecisionServiceTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/RuntimeLifecycleMigrationTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/application/RunLifecycleServiceTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/application/RunStateTxServiceQueueTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/application/RunStateTxServiceTakeoverCompletionTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/application/RunStepServiceTest.java`

### `RuntimeRecoveryInitializer`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/RuntimeRecoveryInitializer.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/RuntimeRecoveryInitializerTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/GateReviewFinalizationTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/ApiRoleContextTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/OwnedStandaloneRuntimePostgresTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/WorkerRoleContextTest.java`

### `NodeExecutorPort`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/port/out/NodeExecutorPort.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/executor/AiNodeExecutor.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/executor/CommandNodeExecutor.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/executor/ExternalGateNodeExecutor.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/executor/HumanApprovalNodeExecutor.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/executor/HumanInputNodeExecutor.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/executor/TerminalNodeExecutor.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/NodeExecutionRouter.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/PluginAdaptersConfig.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/NodeExecutionRouterTest.java`

### `CommandNodeExecutionService`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionService.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionServiceTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/LegacyRunStepService.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/application/RunStepServiceTest.java`

### `GateDecisionService`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/GateDecisionService.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/DebugContinuationWorkerEpochTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/GateReviewFinalizationService.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/GateReviewFinalizationTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/QueuedRunDispatchTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/RuntimeCommandService.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/RuntimeCommandServiceLoggingTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/RuntimeArchitectureTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/RuntimeGateDecisionServiceTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/WorkerOwnerReadRoutingTest.java`

### `GateReviewFinalizationService`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/GateReviewFinalizationService.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/DebugContinuationWorkerEpochTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/GateDecisionService.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/GateReviewAggregationTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/GateReviewFinalizationTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/GateReviewServiceTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/QueuedRunDispatchTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/RuntimeCommandService.java`

### `LegacyRunPreparationAdapter`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/LegacyRunPreparationAdapter.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/application/RunLifecycleServiceTest.java`

### `LegacyRunStepService`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/LegacyRunStepService.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/executor/AiNodeExecutor.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/executor/CommandNodeExecutor.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/executor/ExternalGateNodeExecutor.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/executor/HumanApprovalNodeExecutor.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/executor/HumanInputNodeExecutor.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/executor/TerminalNodeExecutor.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/port/out/NodeExecutorPort.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionServiceTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/AiRetryContinuationTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionService.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionServiceTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/DebugContinuationWorkerEpochTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/GateAskProcessOwnershipTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/HumanApprovalNodeExecutorTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/HumanInputNodeExecutorTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/NodeExecutionRouter.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/QueuedRunDispatchTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/RunGateOrchestrationService.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/RuntimeCommandService.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/RuntimeCommandServiceLoggingTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/CommandNodeExecutorTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/NodeExecutionRouterTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/RunStartFailurePostgresTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/RuntimeArchitectureTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/application/RunLifecycleServiceTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/application/RunStepServiceTest.java`

### `NodeExecutionRouter`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/NodeExecutionRouter.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/LegacyRunStepService.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/NodeExecutionRouterTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/application/RunStepServiceTest.java`

### `RevisitOrchestrationService`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/RevisitOrchestrationService.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionService.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionServiceTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/GateDecisionService.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/LegacyRunStepService.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/externalgate/service/ExternalGateResolutionService.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/externalgate/ExternalGateResolutionServiceTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/PerAttemptRetryIntegrationTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/PerAttemptReworkIntegrationTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/application/RunStepServiceTest.java`

### `RunGateOrchestrationService`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/RunGateOrchestrationService.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/HumanApprovalNodeExecutorTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/HumanInputNodeExecutorTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/LegacyRunStepService.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/application/RunStepServiceTest.java`

### `RunLifecycleService`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/DebugContinuationWorkerEpochTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/GateReviewConcurrencyTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/GateReviewFinalizationTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/QueuedRunDispatchTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/RuntimeCommandService.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/RuntimeCommandServiceLoggingTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/DebugContinuationLegacyGuardTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/DebugContinuationStopIntegrationTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/RunStartFailurePostgresTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/RuntimeArchitectureTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/WorkerOwnerReadRoutingTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/WorkerOwnerRetryRoutingTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/application/RunLifecycleServiceTest.java`

### `RunWorkspaceCleanupService`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/RunWorkspaceCleanupService.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/persistence/execution/GateReviewPersistenceTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/HistoricalWorkspacePreparationConfiguration.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/GateRoleReviewRuntimeIntegrationTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/OwnedRunCreationPostgresTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/application/RunLifecycleServiceTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/application/service/RunWorkspaceCleanupServiceTest.java`

### `RuntimeCommandService`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/RuntimeCommandService.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCapacityScheduler.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCapacitySchedulerTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/executor/LocalRunWorkerAdapter.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/DebugContinuationOperationTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/DebugContinuationWorkerEpochTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/GateAskProcessOwnershipTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/GateReviewFinalizationTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/QueuedRunDispatchTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/RuntimeCommandServiceLoggingTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/externalgate/service/ExternalGateResolutionService.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/HistoricalRunContinuationConfiguration.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/WorkerGateConversationHttpTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/WorkerRoleContextTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/externalgate/ExternalGateResolutionServiceTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/AiClarificationRestartIntegrationTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/DebugContinuationRestartIntegrationTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/GateReviewControllerTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/RunCreationPostgresTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/RunStartFailurePostgresTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/RuntimeArchitectureTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/RuntimeLifecycleMigrationTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/TakeoverLostReplyTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/WorkerOwnerReadRoutingTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/WorkerOwnerRetryRoutingTest.java`

### `RuntimeQueryService`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/RuntimeQueryService.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/RuntimeRoleReviewQueryTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/assistant/AssistantPromptBuilderTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/assistant/RunContextFetcherTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/RuntimeArchitectureTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/WorkerOwnerReadRoutingTest.java`

### `WorkspaceService`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/WorkspaceService.java`. Удалить после миграции consumers.

- Прямых Java-consumers не обнаружено; проверить регистрацию Spring.

### `GateTransitionService`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/support/GateTransitionService.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/GateDecisionService.java`

### `RunGitRepositoryOperations`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/support/RunGitRepositoryOperations.java`. Удалить после миграции consumers.

- Прямых Java-consumers не обнаружено; проверить регистрацию Spring.

### `ExternalGateDispatchWorker`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/application/externalgate/service/ExternalGateDispatchWorker.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/WorkerRoleContextTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/externalgate/ExternalGateDispatchWorkerTest.java`

### `ExternalGatePollingWorker`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/application/externalgate/service/ExternalGatePollingWorker.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/RuntimeRecoveryInitializer.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/RuntimeRecoveryInitializerTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/WorkerRoleContextTest.java`

### `ExternalGateResolutionService`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/application/externalgate/service/ExternalGateResolutionService.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/application/externalgate/service/DebugContinuationExternalCallbackTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/externalgate/service/ExternalGateDispatchWorker.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/externalgate/service/ExternalGatePollingWorker.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/LegacyExternalGateCallbackConfiguration.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/externalgate/ExternalGateDispatchWorkerTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/externalgate/ExternalGateResolutionServiceTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/ExternalGateJournalPostgresTest.java`

### `ExternalGateTxService`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/application/externalgate/service/ExternalGateTxService.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/executor/ExternalGateNodeExecutor.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/externalgate/service/DebugContinuationExternalCallbackTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/externalgate/service/ExternalGateDispatchWorker.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/externalgate/service/ExternalGatePollingWorker.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/externalgate/service/ExternalGateResolutionService.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/LegacyExternalGateCallbackConfiguration.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/externalgate/ExternalGateDispatchWorkerTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/externalgate/ExternalGateExecutionGuardAndRecoveryTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/externalgate/ExternalGateResolutionServiceTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/ExternalGateJournalPostgresTest.java`
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/OwnedExternalGateCallbackPostgresTest.java`

### `HistoricalBenchmarkConfiguration`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/HistoricalBenchmarkConfiguration.java`. Удалить после миграции consumers.

- Прямых Java-consumers не обнаружено; проверить регистрацию Spring.

### `HistoricalRunContinuationConfiguration`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/HistoricalRunContinuationConfiguration.java`. Удалить после миграции consumers.

- Прямых Java-consumers не обнаружено; проверить регистрацию Spring.

### `HistoricalWorkspacePreparationConfiguration`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/HistoricalWorkspacePreparationConfiguration.java`. Удалить после миграции consumers.

- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/WorkerRuntimeCompositionTest.java`

### `LegacyExternalGateCallbackConfiguration`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/LegacyExternalGateCallbackConfiguration.java`. Удалить после миграции consumers.

- Прямых Java-consumers не обнаружено; проверить регистрацию Spring.

### `PluginAdaptersConfig`

Исходник — `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/PluginAdaptersConfig.java`. Удалить после миграции consumers.

- Прямых Java-consumers не обнаружено; проверить регистрацию Spring.


## Транзитивные контракты прежнего Scheduler

- `modules/orchestration/.../port/out/ScheduleLeadership.java` — порт старого election; реализация `WorkerScheduleLeadership`. После миграции scheduler tests удалить порт и все вызовы.
- `RunScheduleDispatchJob` — `dispatchDueSchedules()` и legacy `leadership.elect()` обслуживают прежний leader timer. `dispatchScheduled()` остаётся действующим входом, сохраняются выбор due candidates, UTC, overlap, возможность обходить заблокированные candidates, receipt и wake after commit.
- `RunScheduleService#dispatchOwnedDueSchedule` и вызываемые ветки с `ScheduleLeadership` относятся к прежнему scheduler path. `#dispatchScheduledDueSchedule` и business rules календаря остаются.
- `WorkerRegistryRepository` — прежние методы `isCurrentScheduleLeader` и election/release обслуживают старый leader; убрать их consumers, актуальные registry/heartbeat/incarnation контракты сохранить. `schedule_leader` в production changesets остаётся.
- Unit consumers `RunScheduleDispatchJobLoggingTest`, `RunScheduleDispatchJobTest`, `RuntimeStartupAdmissionTest`; integration consumers `GateRoleReviewRuntimeIntegrationTest`, `RunScheduleLeadershipPostgresTest`, `RunScheduleRuntimeIntegrationTest`. Переносить assertions на актуальный scheduler handler/receipt; старые непосредственные вызовы исключить.

## Остаточные исторические потребители, обнаруженные на шаге 7

- `RunCreator`, `RunCreatorViews`, `RunCreationFacade` и `ExternalRuntimeController` — прежний ownerless HTTP fallback, доступный при отсутствии delegated idempotency receipt. После удаления historical fixtures остался только отрицательный mock в `ApiRunCreationConfigurationTest`. Удалены порты/fallback, текущий `IdempotencyAspect` всегда делегирует предусмотренные Run creation operations через `OperationGateway`.
- `RunPublishService` — `dispatchPublish`, `publishRun`, `retryPublish`, `markInterruptedPublishFailed`, nullable `PublishExecution.fence`, direct push fallback, вызываемые только прежними прямыми unit/Git tests и друг другом. Удалены после переноса 34 исходных scenarios на текущий `publishOwned`, в котором сохраняются fenced DB updates и durable push receipt. Карта и red→green publication regression отражены в реестре и журнале.
- `NodeExecutionTxService` / `AiClarificationGateService` / `TokenUsageCaptureService`, `TokenUsageTxService` — old unfenced updates после удаления AI LegacyTransitions. Restored shared continuation prompt/audit helpers остаются; parser regressions перенесены на `captureOwnedAiTurn`, capacity cancellation test заменён действующей семантикой отсутствия attempt.
- `CodingAgentPort.MaterializationRequest.owned`, legacy ownerless `RunUserFileService.materializeUserFiles` — removed ownerless materialization, актуальные canonical/atomic/physical checks сохранены.
- `BenchmarkLocalEvidenceCleanup` — прежнее физическое удаление evidence из application layer; current durable owner cleanup обязательна.
- `ServerMetricSampleJpaRepository`, `ServerMetricSampleRepositoryImpl` — прежняя unscoped metric write/read реализация, заменена existing worker-scoped JDBC store. Hibernate mapping актуальной таблицы и мигрированная история остаются.
- `RunPrStateService` ownerless PR scan и `OwnedExternalGatePolling.pollDue()` unbounded loop — entrypoints старых local/global timers; удалить со связанными legacy scheduler registrations на шаге 8, сохранив актуальные fenced PR merge, bounded poll и scheduler invocation semantics.

## Состояние потребителей после шага 8

- `WorkerExecutionMode`, test-marker и временные mode predicates удалены; `StandaloneRunConfiguration` сохраняет current role imports. Current schema marker contract `CUTOVER/SCHEMA/COMPATIBILITY` со значением `1` остался.
- `WorkerScheduleDispatchConfiguration`, `WorkerScheduleLeadershipConfiguration`, `WorkerScheduleLeadership`, `ScheduleLeadership`, `WorkerBenchmarkReportConfiguration`, `WorkerBenchmarkReportTimer`, `BenchmarkReportLease` удалены. API/Standalone регистрируют актуальный db-scheduler, Worker исполняет адресованные задания и необходимые local timers. `SystemJobs`/JobRegistry содержат только local declarations; `legacy-timers` отсутствует в текущей конфигурации.
- `RunScheduleService` и `RunScheduleDispatchJob` используют mandatory calendar state / operation gateway / scheduler fence; ownerless dispatch и leader-only queries удалены. Worker registry совместимый `scheduleLeader` projection возвращает false, текущая фиксация owner incarnation/heartbeat сохранена, DML `schedule_leader` снят.
- `RunPrStateService` и `PublishPipelineTxService` используют текущие fenced merge operations; ownerless PR scan и obsolete repository candidates удалены. Current External Gate poll bounded по странице и времени; unbounded entrypoint удалён.
- Сохранены неизменные production changelogs, текущие DB grants и compatibility данные. `RuntimeArchitectureTest` и JAR verifier содержат negative guards по фактически удалённым типам и ресурсам.
- Фактические targeted tests и полная проверка фиксируются в [журнале](execution-journal.md); индивидуальные сценарии — в [реестре](test-scenario-registry.tsv).
