# Инвентаризация исходной архитектуры

Исходная ревизия `9bc3af60e` (документы сохранены в `6ce614cf2`). Данные схемы получены чтением системного каталога локального PostgreSQL 16 (`pg_class`, `pg_indexes`, `pg_constraint`) 18 декабря 2026 г. без запроса бизнес-данных. JPA mappings и imports сопоставлены с исходниками Java. SQL references определяются по именам таблиц в классах с JDBC/native queries и служат указателем для ручной проверки, в том числе динамического SQL.

## Владельцы persistence

Владельцы отражают целевое распределение. `system_settings` и `idempotency_keys` содержат записи нескольких доменов, владение устанавливается по ключу и операции. `external_gate_execution`, callback receipt и binding участвуют в транзакциях Orchestration; credentials и adapter configuration принадлежат Integrations. `run_schedules` перейдёт в Scheduling. FK сохраняются.

| Объект | Владелец | JPA mapping | JDBC / native references | FK → | Индексы |
|---|---|---|---|---|---|
| `agent_model_catalog` | Orchestration | — | `WorkerModelCatalogStoreImpl` | — | 1 |
| `api_key_allowed_projects` | Identity | `ApiKeyEntity` | — | `api_keys` | 1 |
| `api_keys` | Identity | `ApiKeyEntity` | — | — | 5 |
| `artifact_versions` | Orchestration | `ArtifactVersionEntity` | — | — | 5 |
| `assistant_chat_messages` | Assistant | `AssistantChatMessageEntity` | — | `assistant_conversations` | 3 |
| `assistant_conversations` | Assistant | `AssistantConversationEntity` | `AssistantConversationCleanupImpl`, `AssistantConversationOwnerStoreImpl`, `GateChatStoreImpl`, `WorkerWorkspaceCleanupExecutor` | `run_workers`, `users` | 3 |
| `assistant_proposals` | Assistant | `AssistantProposalEntity` | — | `assistant_conversations`, `users` | 3 |
| `audit_event_seq` (sequence) | Orchestration | — | — | — | 0 |
| `audit_events` | Orchestration | `AuditEventEntity` | `BenchmarkProcessMetrics`, `OwnedWorkspaceRetentionStoreImpl` | — | 7 |
| `auth_bootstrap_state` | Identity | `AuthBootstrapState` | — | `users` | 1 |
| `benchmark_basket_cases` | Evaluation | — | `BenchmarkBasketService`, `BenchmarkDefinitionService`, `BenchmarkRunService`, `RunCleanupTxService` | `benchmark_baskets`, `runs` | 3 |
| `benchmark_baskets` | Evaluation | — | `BenchmarkBasketService`, `BenchmarkDefinitionService` | `projects` | 2 |
| `benchmark_case_evidence` | Evaluation | — | `BenchmarkDeletionService`, `BenchmarkJudgeLogLookup`, `BenchmarkJudgeRetry`, `BenchmarkReportQueries`, `OwnedBenchmarkEvidenceService`, `OwnedBenchmarkJudgeRepository` | `benchmark_run_cases` | 2 |
| `benchmark_comparison_snapshots` | Evaluation | — | `BenchmarkDefinitionService`, `BenchmarkDeletionService`, `BenchmarkReportPublication`, `BenchmarkReportQueries` | `benchmark_runs` | 2 |
| `benchmark_evaluations` | Evaluation | — | `BenchmarkDeletionService`, `BenchmarkJudgeLogLookup`, `BenchmarkReportPublication`, `BenchmarkReportQueries`, `OwnedBenchmarkJudgeRepository`, `OwnedBenchmarkShutdownRepository` | `benchmark_judge_configs`, `benchmark_run_cases` | 3 |
| `benchmark_judge_configs` | Evaluation | — | `BenchmarkDeletionService`, `BenchmarkReportQueries`, `BenchmarkRunService`, `CatalogExecutionSnapshots`, `OwnedBenchmarkJudgeRepository` | `benchmark_runs` | 1 |
| `benchmark_process_metrics` | Evaluation | — | `BenchmarkReportQueries`, `OwnedBenchmarkEvidenceService` | `benchmark_run_cases` | 2 |
| `benchmark_recommendations` | Evaluation | — | `BenchmarkDefinitionService`, `BenchmarkDeletionService`, `BenchmarkRecommendationDecision`, `BenchmarkReportPublication`, `BenchmarkReportQueries` | `benchmark_comparison_snapshots`, `benchmark_runs` | 2 |
| `benchmark_run_cases` | Evaluation | — | `BenchGatePolicyService`, `BenchmarkDefinitionService`, `BenchmarkDeletionService`, `BenchmarkGateOwnership`, `BenchmarkJudgeLogLookup`, `BenchmarkJudgeRetry`, `BenchmarkReportPublication`, `BenchmarkReportQueries`, `BenchmarkRunCompletion`, `BenchmarkRunQueries`, `BenchmarkRunService`, `OwnedBenchmarkCaseStop`, `OwnedBenchmarkDispatchRepository`, `OwnedBenchmarkEvidenceService`, `OwnedBenchmarkJudgeRepository`, `OwnedBenchmarkShutdownRepository`, `RunCleanupTxService`, `WorkerWorkspaceCleanupExecutor` | `benchmark_runs`, `run_workers`, `runs` | 5 |
| `benchmark_runs` | Evaluation | — | `BenchGatePolicyService`, `BenchmarkDefinitionService`, `BenchmarkDeletionService`, `BenchmarkGateOwnership`, `BenchmarkJudgeLogLookup`, `BenchmarkJudgeRetry`, `BenchmarkRecommendationDecision`, `BenchmarkReportPublication`, `BenchmarkReportQueries`, `BenchmarkRunCompletion`, `BenchmarkRunQueries`, `BenchmarkRunService`, `CatalogExecutionSnapshots`, `OwnedBenchmarkCaseStop`, `OwnedBenchmarkDispatchRepository`, `OwnedBenchmarkEvidenceService`, `OwnedBenchmarkJudgeRepository`, `OwnedBenchmarkShutdownRepository` | `benchmark_baskets`, `benchmark_judge_configs`, `benchmarks`, `projects` | 4 |
| `benchmark_user_decisions` | Evaluation | — | `BenchmarkDefinitionService`, `BenchmarkDeletionService`, `BenchmarkRecommendationDecision` | `benchmark_recommendations` | 2 |
| `benchmarks` | Evaluation | — | `BenchmarkBasketService`, `BenchmarkDefinitionService`, `BenchmarkDeletionService` | `benchmark_baskets`, `projects` | 3 |
| `catalog_operation_lease` (migration, отсутствует в локальной БД) | Catalog | — | `CatalogOperationLeaseStoreImpl` | — | 0 |
| `databasechangelog` | Liquibase | — | — | — | 0 |
| `databasechangeloglock` | Liquibase | — | — | — | 1 |
| `debug_continuations` | Orchestration | `DebugContinuationEntity` | `CatalogExecutionSnapshots`, `OwnedWorkspaceRetentionStoreImpl`, `RunCleanupTxService`, `RunWorkerQueueRepositoryImpl` | `runs` | 3 |
| `external_adapter_config` | Integrations | `ExternalAdapterConfigEntity` | `ExternalGatePurgeRepositoryImpl` | `projects` | 3 |
| `external_gate_callback` | Orchestration | `ExternalGateCallbackEntity` | `ExternalGatePurgeRepositoryImpl` | `external_gate_execution`, `runs` | 3 |
| `external_gate_exchange` | Orchestration | `ExternalGateExchangeEntity` | `ExternalGatePurgeRepositoryImpl` | `external_gate_execution` | 4 |
| `external_gate_execution` | Orchestration | `ExternalGateExecutionEntity` | `ExternalGateDispatchRecoveryRepositoryImpl`, `ExternalGatePurgeRepositoryImpl`, `OwnedExternalGateCallbackRepositoryImpl`, `RunWorkerQueueRepositoryImpl` | `external_gate_exchange`, `run_external_gate_binding`, `runs` | 6 |
| `external_gate_secrets` | Integrations | `ExternalGateSecretEntity` | — | — | 1 |
| `failure_snapshot_operations` | Orchestration | `FailureSnapshotOperationEntity` | `OwnedWorkspaceRetentionStoreImpl`, `RunCleanupTxService` | `runs` | 4 |
| `flows` | Catalog | `FlowVersion` | `CatalogService`, `FirstRunCatalogReaderImpl`, `WorkflowJpaRepository` | — | 8 |
| `gate_conversation_link` | Orchestration | `GateConversationLink` | `GateChatStoreImpl` | — | 1 |
| `gate_instances` | Orchestration | `GateInstanceEntity` | `AnalyticsRunJpaRepository`, `BenchmarkGateOwnership`, `BenchmarkProcessMetrics`, `GateChatStoreImpl` | — | 4 |
| `gate_review_comments` | Orchestration | `GateReviewCommentEntity` | — | `gate_instances`, `gate_review_cycles` | 4 |
| `gate_review_cycles` | Orchestration | `GateReviewCycleEntity` | — | `gate_instances` | 3 |
| `gate_review_replies` | Orchestration | `GateReviewReplyEntity` | — | `gate_review_comments` | 3 |
| `gate_review_slots` | Orchestration | `GateReviewSlotEntity` | — | `gate_review_cycles` | 2 |
| `idempotency_keys` | По операции (ключ и receipt принадлежат инициатору команды) | `IdempotencyRecord` | `IdempotencyJpaRepository` | — | 3 |
| `mcp_server_secrets` | Integrations | `McpServerSecretEntity` | — | `mcp_server_settings` | 1 |
| `mcp_server_settings` | Integrations | `McpServerSettingEntity` | — | `projects` | 3 |
| `node_executions` | Orchestration | `NodeExecutionEntity` | `BenchmarkGateOwnership`, `BenchmarkProcessMetrics`, `ExternalGateDispatchRecoveryRepositoryImpl`, `OwnedGateInputRepositoryImpl`, `RunWorkerQueueRepositoryImpl` | — | 4 |
| `outbound_hook` | Notifications | `OutboundHookEntity` | — | `projects` | 3 |
| `outbound_hook_record` | Notifications | `OutboundHookRecordEntity` | — | `outbound_hook`, `runs` | 2 |
| `project_launch_profile` | Projects | `ProjectLaunchProfileEntity` | — | `projects` | 3 |
| `project_publication_templates` | Projects | `ProjectPublicationTemplates` | — | `projects` | 1 |
| `project_repositories` | Projects | `ProjectRepositoryEntity` | — | — | 3 |
| `projects` | Projects | `Project` | `AnalyticsRunJpaRepository`, `RunCleanupTxService` | `scm_providers`, `teams` | 5 |
| `publication_approvals` | Catalog | `PublicationApproval` | — | `publication_requests` | 2 |
| `publication_jobs` | Catalog | `PublicationJob` | `CatalogPublicationStateStoreImpl`, `CatalogService` | `publication_requests` | 3 |
| `publication_requests` | Catalog | `PublicationRequest` | `CatalogPublicationStateStoreImpl`, `CatalogService` | — | 3 |
| `run_external_gate_binding` | Orchestration | `RunExternalGateBindingEntity` | `ExternalGatePurgeRepositoryImpl` | `external_adapter_config`, `runs` | 3 |
| `run_input_files` | Orchestration | — | `OwnedGateInputRepositoryImpl`, `OwnedRunCreationRepositoryImpl` | `gate_instances`, `runs` | 2 |
| `run_outbound_hook` | Notifications | `RunOutboundHookEntity` | — | `outbound_hook`, `runs` | 3 |
| `run_purge_audit` | Orchestration | — | `RunCleanupTxService` | — | 2 |
| `run_repositories` | Orchestration | `RunRepositoryEntity` | `RunRepositoryJpaRepository` | — | 3 |
| `run_schedules` | Scheduling | `RunScheduleEntity` | `OwnedRunScheduleStateImpl`, `RunCleanupTxService`, `RunWorkerQueueRepositoryImpl` | — | 3 |
| `run_workers` | Orchestration | — | `AssistantConversationCleanupImpl`, `BenchmarkDeletionService`, `BenchmarkGateOwnership`, `ExternalGateDispatchRecoveryRepositoryImpl`, `OwnedBenchmarkDispatchRepository`, `OwnedBenchmarkEvidenceService`, `OwnedBenchmarkJudgeRepository`, `RunWorkerQueueRepositoryImpl`, `WorkerMetricSampleRepositoryImpl`, `WorkerModelCatalogStoreImpl`, `WorkerRegistryRepositoryImpl`, `WorkspaceCleanupQueueImpl` | — | 3 |
| `run_workspace_cleanup_log` | Orchestration | `RunWorkspaceCleanupLogEntity` | `OwnedWorkspaceRetentionStoreImpl`, `RunWorkspaceCleanupLogRepositoryImpl` | — | 3 |
| `runs` | Orchestration | `RunEntity` | `AnalyticsRunJpaRepository`, `BenchmarkGateOwnership`, `BenchmarkReportQueries`, `BenchmarkRunQueries`, `BenchmarkRunService`, `CatalogExecutionSnapshots`, `ExternalGateDispatchRecoveryRepositoryImpl`, `GateChatStoreImpl`, `OwnedBenchmarkDispatchRepository`, `OwnedBenchmarkEvidenceService`, `OwnedBenchmarkShutdownRepository`, `OwnedGateInputRepositoryImpl`, `OwnedRunCreationRepositoryImpl`, `OwnedWorkspaceRetentionStoreImpl`, `RunCleanupTxService`, `RunWorkerQueueRepositoryImpl`, `RunWorkspaceCleanupLogRepositoryImpl`, `WorkerMetricSampleRepositoryImpl`, `WorkerWorkspaceCleanupExecutor` | `gate_instances`, `run_workers` | 9 |
| `scm_providers` | Integrations | `ScmProviderConfig` | — | — | 3 |
| `sessions` | Identity | `AuthSession` | `AssistantConversationCleanupImpl` | `users` | 4 |
| `skill_files` | Catalog | `SkillFileEntity` | `CatalogService` | `skills` | 3 |
| `skills` | Catalog | `SkillVersion` | `CatalogService`, `FirstRunCatalogReaderImpl`, `SkillJpaRepository` | — | 8 |
| `subagents` | Catalog | `SubagentVersion` | `CatalogService`, `FirstRunCatalogReaderImpl`, `SubagentJpaRepository` | — | 3 |
| `system_settings` | По пространству ключей (Orchestration, Catalog, Identity, Projects, Integrations, Scheduling) | `SystemSetting` | `WorkerModelCatalogStoreImpl`, `WorkerSchemaMarkers` | — | 1 |
| `tags` | Catalog | `TagEntity` | — | — | 1 |
| `teams` | Identity | `Team` | — | — | 4 |
| `user_identity_links` | Identity | `IdentityLinkEntity` | — | `users` | 5 |
| `user_roles` | Identity | `User` | — | `users` | 2 |
| `users` | Identity | `User` | `UserJpaRepository` | `teams` | 5 |
| `worker_metric_samples` | Analytics | — | `WorkerMetricSampleRepositoryImpl` | — | 2 |
| `workspace_cleanup_jobs` | Orchestration | — | `WorkspaceCleanupQueueImpl` | `run_workers` | 1 |

## Прямые импорты repository между областями

Текущие области пакетов используются как точка входа для дальнейшей декомпозиции. Записи включают адаптеры композиции и импорты публичных портов; наличие импорта само по себе не доказывает нарушение будущей границы.

| Откуда | Репозиторий в области | Число пар class / repository |
|---|---|---|
| `analytics` | `auth` | 1 |
| `analytics` | `project` | 1 |
| `analytics` | `team` | 1 |
| `assistant` | `auth` | 1 |
| `assistant` | `execution` | 15 |
| `assistant` | `project` | 1 |
| `assistant` | `settings` | 3 |
| `auth` | `team` | 2 |
| `authz` | `execution` | 4 |
| `authz` | `project` | 1 |
| `authz` | `team` | 1 |
| `benchmark` | `auth` | 1 |
| `benchmark` | `catalog` | 4 |
| `benchmark` | `execution` | 46 |
| `benchmark` | `project` | 2 |
| `catalog` | `project` | 1 |
| `catalog` | `settings` | 1 |
| `composition` | `assistant` | 11 |
| `composition` | `auth` | 16 |
| `composition` | `benchmark` | 5 |
| `composition` | `catalog` | 23 |
| `composition` | `execution` | 132 |
| `composition` | `externalgate` | 15 |
| `composition` | `idempotency` | 4 |
| `composition` | `project` | 21 |
| `composition` | `publication` | 5 |
| `composition` | `serverstate` | 6 |
| `composition` | `settings` | 25 |
| `composition` | `team` | 6 |
| `composition` | `webhook` | 6 |
| `dashboard` | `project` | 1 |
| `execution` | `auth` | 3 |
| `execution` | `catalog` | 11 |
| `execution` | `externalgate` | 7 |
| `execution` | `idempotency` | 2 |
| `execution` | `project` | 24 |
| `execution` | `settings` | 12 |
| `execution` | `team` | 1 |
| `execution` | `webhook` | 1 |
| `externalgate` | `catalog` | 2 |
| `externalgate` | `execution` | 23 |
| `project` | `catalog` | 2 |
| `project` | `execution` | 2 |
| `project` | `externalgate` | 1 |
| `publication` | `catalog` | 15 |
| `publication` | `settings` | 1 |
| `serverstate` | `execution` | 11 |
| `serverstate` | `settings` | 1 |
| `settings` | `catalog` | 3 |
| `settings` | `project` | 3 |
| `webhook` | `execution` | 1 |
| `webhook` | `project` | 2 |

Подробности зависимостей между бизнес-областями (composition учитывается отдельно в списке Spring-конфигураций):

### analytics → auth

- `TeamAnalyticsService` → `UserRepository`

### analytics → project

- `TeamAnalyticsService` → `ProjectRepository`

### analytics → team

- `TeamAnalyticsService` → `TeamRepository`

### assistant → auth

- `AssistantChatService` → `AuthSessionRepository`

### assistant → execution

- `AssistantConversationAccess` → `Identity`
- `AssistantConversationAccess` → `Registration`
- `AssistantConversationOwnership` → `ExecutionRunRepository`
- `AssistantConversationOwnership` → `Identity`
- `AssistantConversationOwnership` → `Registration`
- `AssistantConversationOwnership` → `RunWorkerQueueRepository`
- `AssistantConversationOwnership` → `State`
- `AssistantConversationOwnership` → `WorkerRegistryRepository`
- `FlowDebugPageContextResolver` → `DebugContinuationRepository`
- `GateChatStoreImpl` → `Identity`
- `GateChatStoreImpl` → `State`
- `GateChatStoreImpl` → `WorkerRegistryRepository`
- `ProjectPageContextResolver` → `RepositoryRulesBootstrapSection`
- `RunContextFetcher` → `ExecutionNodeExecutionRepository`
- `RunContextFetcher` → `RunRepositoryEntity`

### assistant → project

- `ProjectPageContextResolver` → `ProjectRepositoryResult`

### assistant → settings

- `AssistantConversationOwnership` → `SettingsRepository`
- `AssistantModelCatalog` → `SettingsRepository`
- `WorkerAssistantSessionSettings` → `SettingsRepository`

### auth → team

- `SeedUserInitializer` → `TeamRepository`
- `UserManagementService` → `TeamRepository`

### authz → execution

- `AuthorizationService` → `ExecutionAuditEventRepository`
- `AuthorizationService` → `ExecutionGateInstanceRepository`
- `AuthorizationService` → `ExecutionRunRepository`
- `AuthorizationService` → `ExecutionRunScheduleRepository`

### authz → project

- `AuthorizationService` → `ProjectRepository`

### authz → team

- `AuthorizationService` → `TeamRepository`

### benchmark → auth

- `BenchmarkSourceAccess` → `UserRepository`

### benchmark → catalog

- `BenchmarkJudgeCatalog` → `SkillRepository`
- `BenchmarkJudgeCatalog` → `SubagentRepository`
- `BenchmarkJudgeResources` → `SkillRepository`
- `BenchmarkRunService` → `WorkflowRepository`

### benchmark → execution

- `BenchmarkBasketService` → `ExecutionRunRepository`
- `BenchmarkBasketService` → `Identity`
- `BenchmarkBasketService` → `RunRepositoryEntity`
- `BenchmarkBasketService` → `RunRepositoryRepository`
- `BenchmarkCaseOwnership` → `Entry`
- `BenchmarkCaseOwnership` → `Identity`
- `BenchmarkCaseOwnership` → `RunWorkerQueueRepository`
- `BenchmarkCaseOwnership` → `State`
- `BenchmarkCaseOwnership` → `WorkerRegistryRepository`
- `BenchmarkGateOwnership` → `Identity`
- `BenchmarkGateOwnership` → `State`
- `BenchmarkGateOwnership` → `WorkerRegistryRepository`
- `BenchmarkJudgeLogFiles` → `Identity`
- `BenchmarkJudgeLogFiles` → `State`
- `BenchmarkJudgeLogFiles` → `WorkerRegistryRepository`
- `BenchmarkLocalSourceReader` → `Identity`
- `BenchmarkRunService` → `ExecutionRunRepository`
- `BenchmarkRunService` → `Identity`
- `BenchmarkSourceInspector` → `ExecutionRunRepository`
- `BenchmarkSourceInspector` → `Identity`
- `BenchmarkSourceInspector` → `RunRepositoryEntity`
- `BenchmarkSourceInspector` → `RunRepositoryRepository`
- `BenchmarkSourceReader` → `Identity`
- `BenchmarkSourceWorkspace` → `Identity`
- `OwnedBenchmarkCheckout` → `Identity`
- `OwnedBenchmarkDispatchRepository` → `Identity`
- `OwnedBenchmarkDispatchRepository` → `WorkerRegistryRepository`
- `OwnedBenchmarkDispatcher` → `ExecutionRunRepository`
- `OwnedBenchmarkDispatcher` → `Identity`
- `OwnedBenchmarkDispatcher` → `RunRepositoryEntity`
- `OwnedBenchmarkDispatcher` → `RunRepositoryRepository`
- `OwnedBenchmarkEvidenceService` → `ExecutionRunRepository`
- `OwnedBenchmarkEvidenceService` → `Identity`
- `OwnedBenchmarkEvidenceService` → `RunRepositoryEntity`
- `OwnedBenchmarkEvidenceService` → `RunRepositoryRepository`
- `OwnedBenchmarkEvidenceService` → `State`
- `OwnedBenchmarkEvidenceService` → `WorkerRegistryRepository`
- `OwnedBenchmarkGateApproval` → `Identity`
- `OwnedBenchmarkJudge` → `ExecutionRunRepository`
- `OwnedBenchmarkJudge` → `RunWorkerQueueRepository`
- `OwnedBenchmarkJudge` → `State`
- `OwnedBenchmarkJudge` → `WorkerRegistryRepository`
- `OwnedBenchmarkJudgeRepository` → `Identity`
- `OwnedBenchmarkJudgeRepository` → `WorkerRegistryRepository`
- `OwnedBenchmarkShutdownRepository` → `Identity`
- `OwnedBenchmarkShutdownRepository` → `WorkerRegistryRepository`

### benchmark → project

- `BenchmarkRunService` → `ProjectRepository`
- `OwnedBenchmarkDispatchRepository` → `ProjectRepository`

### catalog → project

- `FlowValidator` → `RepositoryAlias`

### catalog → settings

- `McpFlowReferenceValidator` → `McpServerSettingsRepository`

### dashboard → project

- `OverviewService` → `ProjectRepository`

### execution → auth

- `GateAskService` → `UserRepository`
- `GateReviewRoleCandidates` → `UserRepository`
- `ReviewDisplayNames` → `UserRepository`

### execution → catalog

- `CatalogExecutionSnapshots` → `SkillRepository`
- `CatalogExecutionSnapshots` → `SubagentRepository`
- `CatalogExecutionSnapshots` → `WorkflowRepository`
- `CodingAgentPort` → `SkillRepository`
- `CodingAgentPort` → `SubagentRepository`
- `DebugContinuationQueryService` → `WorkflowRepository`
- `DebugFlowCompatibilityService` → `WorkflowRepository`
- `RunCreationPreparationService` → `WorkflowRepository`
- `RunLaunchParamsService` → `WorkflowRepository`
- `RunMcpPreflightService` → `WorkflowRepository`
- `RunModelPreflightService` → `WorkflowRepository`

### execution → externalgate

- `OwnedRunCrashRecoveryTxService` → `RunExternalGateBindingRepository`
- `RunCleanupService` → `RunExternalGateBindingRepository`
- `RunCleanupTxService` → `ExternalGatePurgeRepository`
- `RunCleanupTxService` → `RunExternalGateBindingRepository`
- `RunManualRetryTxService` → `RunExternalGateBindingRepository`
- `RunRecoveryTxService` → `ExternalGateExecutionRepository`
- `RunRecoveryTxService` → `OwnedExternalGateCallbackRepository`

### execution → idempotency

- `GateReviewRequestReceiptService` → `IdempotencyRepository`
- `RunScheduleService` → `IdempotencyRepository`

### execution → project

- `FailureSnapshotGitService` → `ProjectRepository`
- `FlowSnapshotPathNormalizer` → `RepositoryAlias`
- `GateAssigneePolicy` → `ProjectRepository`
- `GateReviewRoleCandidates` → `ProjectRepository`
- `MultirepoFlowPathService` → `RepositoryAlias`
- `RepositoryRulesBootstrapSection` → `RepositoryAlias`
- `RunBranchSyncService` → `ProjectRepository`
- `RunCleanupTxService` → `ProjectRepository`
- `RunCreationGuard` → `ProjectRepository`
- `RunCreationPreparationService` → `ProjectRepository`
- `RunCreationPreparationService` → `ProjectRepositoryEntity`
- `RunCreationPreparationService` → `RepositoryAlias`
- `RunCreationService` → `ProjectRepository`
- `RunGitReviewRefs` → `ProjectRepository`
- `RunLaunchParamsService` → `ProjectRepositoryEntity`
- `RunLaunchParamsService` → `ProjectRepositoryRefRepository`
- `RunPrStateService` → `ProjectRepository`
- `RunPublishService` → `ProjectRepository`
- `RunRepositorySelectionService` → `ProjectRepositoryEntity`
- `RunRepositorySelectionService` → `ProjectRepositoryRefRepository`
- `RunScheduleService` → `ProjectRepository`
- `RunWorkspaceBootstrap` → `ProjectRepository`
- `RunWorkspacePaths` → `RepositoryAlias`
- `WorkBranchService` → `ProjectRepository`

### execution → settings

- `CodingAgentCheckService` → `SettingsRepository`
- `McpSettingsResolver` → `McpServerSettingsRepository`
- `McpWorkspaceMaterializer` → `McpServerSecretRepository`
- `OwnedCommandNodeExecutionService` → `SettingsRepository`
- `RunCreationGuard` → `SettingsRepository`
- `RunModelResolutionService` → `SettingsRepository`
- `RunWorkerQueueRepositoryImpl` → `SettingsRepository`
- `SharedWorkerModelCatalog` → `SettingsRepository`
- `WorkerOperatorDrain` → `SettingsRepository`
- `WorkerOperatorRecovery` → `SettingsRepository`
- `WorkerRegistryRepositoryImpl` → `SettingsRepository`
- `WorkerRouteDirectory` → `SettingsRepository`

### execution → team

- `GateAssigneePolicy` → `TeamRepository`

### execution → webhook

- `RunLaunchParamsService` → `WebhookRepository`

### externalgate → catalog

- `ExternalGatePreflightService` → `WorkflowRepository`
- `ExternalGateScheduleBindingService` → `WorkflowRepository`

### externalgate → execution

- `ExternalGateBindingService` → `ExecutionRunRepository`
- `ExternalGateCallbackService` → `ExecutionNodeExecutionRepository`
- `ExternalGateDispatchRecovery` → `Identity`
- `ExternalGateDispatchRecovery` → `RunWorkerQueueRepository`
- `ExternalGateDispatchRecoveryRepository` → `Identity`
- `ExternalGateDispatchRecoveryRepositoryImpl` → `Identity`
- `ExternalGateDispatchRetry` → `ExecutionNodeExecutionRepository`
- `ExternalGateDispatchRetry` → `ExecutionRunRepository`
- `ExternalGateOpenTxService` → `ExecutionNodeExecutionRepository`
- `ExternalGateOpenTxService` → `ExecutionRunRepository`
- `ExternalGateOpenTxService` → `ExecutionRunScheduleRepository`
- `ExternalGateOpenTxService` → `RunWorkerQueueRepository`
- `ExternalGateRequestParameterService` → `RunRepositoryRepository`
- `ExternalGateRunPreparation` → `RunRepositoryWorkspaceService`
- `OwnedExternalGateCallbackResolver` → `ExecutionNodeExecutionRepository`
- `OwnedExternalGateCallbackResolver` → `ExecutionRunRepository`
- `OwnedExternalGateCallbackResolver` → `Identity`
- `OwnedExternalGateCallbackResolver` → `RunWorkerQueueRepository`
- `OwnedExternalGatePolling` → `RunWorkerQueueRepository`
- `OwnedExternalGateWork` → `ExecutionNodeExecutionRepository`
- `OwnedExternalGateWork` → `ExecutionRunRepository`
- `OwnedExternalGateWork` → `Identity`
- `OwnedExternalGateWork` → `RunWorkerQueueRepository`

### project → catalog

- `ProductOwnerFlowEligibility` → `WorkflowRepository`
- `ProjectLaunchProfileService` → `WorkflowRepository`

### project → execution

- `ProjectAutonomyService` → `ExecutionGateInstanceRepository`
- `ProjectAutonomyService` → `ExecutionRunRepository`

### project → externalgate

- `ProjectLaunchProfileService` → `ExternalAdapterConfigRepository`

### publication → catalog

- `CatalogYamlWriter` → `SkillRepository`
- `DirectFlowPublicationService` → `WorkflowRepository`
- `FlowApprovalTransactions` → `WorkflowRepository`
- `PublicationModerationService` → `SkillRepository`
- `PublicationModerationService` → `SubagentRepository`
- `PublicationModerationService` → `WorkflowRepository`
- `PublicationPipeline` → `SkillRepository`
- `PublicationPipeline` → `SubagentRepository`
- `PublicationPipeline` → `WorkflowRepository`
- `PublicationService` → `SkillRepository`
- `PublicationService` → `SubagentRepository`
- `PublicationService` → `WorkflowRepository`
- `PublicationTxService` → `SkillRepository`
- `PublicationTxService` → `SubagentRepository`
- `PublicationTxService` → `WorkflowRepository`

### publication → settings

- `PublicationPrPollService` → `SettingsRepository`

### serverstate → execution

- `LocalWorkerMetricOwnership` → `Identity`
- `LocalWorkerObservability` → `Identity`
- `RuntimeMonitoringService` → `RunWorkspaceCleanupLogRepository`
- `WorkerLiveObservability` → `Identity`
- `WorkerLiveObservability` → `Route`
- `WorkerLiveObservability` → `RunWorkerQueueRepository`
- `WorkerMetricSampleRepositoryImpl` → `Identity`
- `WorkerMetricSampleRepositoryImpl` → `WorkerRegistryRepository`
- `WorkerObservabilityProbe` → `Identity`
- `WorkerObservabilityProbe` → `WorkerRegistryRepository`
- `WorkerObservabilityTransport` → `Route`

### serverstate → settings

- `ServerMetricQueryService` → `SettingsRepository`

### settings → catalog

- `CatalogUpsertService` → `SkillRepository`
- `CatalogUpsertService` → `SubagentRepository`
- `CatalogUpsertService` → `WorkflowRepository`

### settings → project

- `PublishModeAvailabilityService` → `ProjectRepository`
- `ScmProviderConfigService` → `ProjectRepository`
- `ScmProviderUsageService` → `ProjectRepositoryEntity`

### webhook → execution

- `HookDispatchService` → `ExecutionRunRepository`

### webhook → project

- `HookDispatchService` → `ProjectRepository`
- `HookManagementService` → `ProjectRepository`

## Spring-композиция и транзакционные точки

В существующем `CorePersistenceConfiguration` применяются общие `@EntityScan` и `@EnableJpaRepositories`; role-specific imports определяют API/Worker use cases. Для разбиения нужны доменные конфигурации с выборочными scan/import и общий transaction manager.

| Модуль | Конфигурации | `@Transactional` по области |
|---|---|---|
| `api` | `ApiApplication`, `ApiAssistantConfiguration`, `ApiAuthConfiguration`, `ApiBenchmarkAuthoringConfiguration`, `ApiBenchmarkCommandConfiguration`, `ApiBenchmarkReadConfiguration`, `ApiBenchmarkReportReadConfiguration`, `ApiCatalogConfiguration`, `ApiDashboardConfiguration`, `ApiExternalAdapterConfiguration`, `ApiExternalGateCallbackConfiguration`, `ApiGateCommandConfiguration`, `ApiGateConversationConfiguration`, `ApiIdempotencyConfiguration`, `ApiRunCancellationConfiguration`, `ApiRunCreationConfiguration`, `ApiRunPreflightConfiguration`, `ApiRunPurgeConfiguration`, `ApiRunReadConfiguration`, `ApiRunWorkspaceConfiguration`, `ApiRuntimeSettingsConfiguration`, `ApiServerStateConfiguration`, `ApiWorkerDrainConfiguration`, `ApiWorkerModelCatalogConfiguration`, `WebMvcConfig`, `WorkerOwnerReadConfiguration`, `ApiAgentCatalogAuthoringConfiguration`, `ApiDebugContinuationConfiguration`, `ApiFlowAuthoringConfiguration`, `ApiGateConversationRoutesConfiguration`, `ApiLaunchProfileConfiguration`, `ApiModuleConfiguration`, `ApiTakeoverConfiguration` | composition: 2, execution: 1, settings: 4 |
| `core` | `AgentCatalogPersistenceConfiguration`, `AssistantConversationConfiguration`, `AssistantPersistenceConfiguration`, `BenchmarkAuthoringConfiguration`, `BenchmarkOwnerReadQueriesConfiguration`, `CoreIdempotencyConfiguration`, `CoreModuleConfiguration`, `CorePersistenceConfiguration`, `CoreRuntimeSupportConfiguration`, `ExternalGateCallbackConfiguration`, `McpRendererConfiguration`, `OidcAuthConfig`, `OwnedRunAdmissionConfiguration`, `OwnedRunRecoveryConfiguration`, `PublicationPersistenceConfiguration`, `RoleRunScheduleConfiguration`, `RunCreationConfiguration`, `RunCreationTransactionConfiguration`, `RunLaunchDataConfiguration`, `RunModelCatalogConfiguration`, `ScmReadConfiguration`, `SecurityConfig`, `ServerMetricPersistenceConfiguration`, `WebhookPersistenceConfiguration`, `WorkerObservabilityHttpConfiguration`, `WorkerSchemaRuntimeConfiguration`, `SystemJobConfiguration` | analytics: 1, assistant: 25, auth: 21, benchmark: 16, catalog: 43, dashboard: 1, execution: 160, externalgate: 15, idempotency: 10, project: 17, publication: 41, serverstate: 6, settings: 30, team: 4, webhook: 5 |
| `standalone` | `ExecutionSettingsConfiguration`, `HgdSdlcApplication`, `OwnedGateAdmissionConfiguration`, `OwnedRunApiConfiguration`, `PersistenceAdaptersConfig`, `RuntimeSchedulingConfig`, `StandaloneBenchmarkConfiguration`, `StandaloneTakeoverConfiguration`, `StandaloneV2RunConfiguration`, `WorkerRuntimeConfiguration` |  |
| `worker` | `CodingAgentStrategyConfiguration`, `OwnedRunStopCompletionConfiguration`, `ProcessExecutionConfiguration`, `WorkerAgentStrategyConfiguration`, `WorkerApplication`, `WorkerAssistantExecutionConfiguration`, `WorkerAssistantPageContextConfiguration`, `WorkerAssistantRuntimeConfiguration`, `WorkerAssistantWorkspaceConfiguration`, `WorkerBenchmarkAssistantConfiguration`, `WorkerBenchmarkExecutionConfiguration`, `WorkerBenchmarkReadConfiguration`, `WorkerBenchmarkReportConfiguration`, `WorkerBenchmarkRuntimeConfiguration`, `WorkerDebugContinuationConfiguration`, `WorkerDrainConfiguration`, `WorkerGateApprovalCommitConfiguration`, `WorkerGateApprovalTransactionConfiguration`, `WorkerGateAskConfiguration`, `WorkerGateContextConfiguration`, `WorkerGateConversationConfiguration`, `WorkerGateDecisionPreparationConfiguration`, `WorkerGateInputConfiguration`, `WorkerGateReviewConfiguration`, `WorkerHumanGateOpeningConfiguration`, `WorkerMcpConfiguration`, `WorkerMetricOwnershipConfiguration`, `WorkerMetricSamplingConfiguration`, `WorkerModelCatalogConfiguration`, `WorkerNodeExecutionConfiguration`, `WorkerObservabilityConfiguration`, `WorkerOwnedDispatchConfiguration`, `WorkerProcessConfiguration`, `WorkerPromptConfiguration`, `WorkerRunLifecycleConfiguration`, `WorkerRunWorkspaceConfiguration`, `WorkerRuntimeTimersConfiguration`, `WorkerScheduleDispatchConfiguration`, `WorkerScheduleLeadershipConfiguration`, `WorkerSettingsConfiguration`, `WorkerTakeoverConfiguration`, `WorkerWakeConfiguration`, `WorkerWorkspaceCleanupConfiguration`, `WorkerWorkspaceFilesystemConfiguration`, `WorkerWorkspacePreparationConfiguration`, `WorkerHttpConfiguration`, `WorkerModuleConfiguration` | benchmark: 15, composition: 0, execution: 143, externalgate: 16, serverstate: 0 |

## Границы исполнения и HTTP

- API: `RunCreationTxService`, `GateTxService`, `GateInputTxService`, recovery/command acceptance, `RunReadQueryService`; REST обёртки приведены в [карте маршрутов](rest-routes.md). Сохраняемые бизнес-данные доступны при недоступном Worker.
- Worker: `OwnedRunDispatcher`, `RunStepService`, `RunNodeTransitionTxService`, `GateDecisionTxService`, native supervisor, ACP, Git/Shell, локальный workspace и owner-specific HTTP. `RunActivityRegistry` и `WorkerRunProcesses` ограничивают доступ к workspace и запуск процессов по допуску/поколению.
- `deploy/k8s/worker-postgres.sql` уже ограничивает изменение пользователей и ключей настроек, но содержит grants на календарь, каталоговые tags, adapters и другие существующие глобальные операции. Права уточняются после переноса владельцев.
- Master Liquibase: один `backend/core/src/main/resources/db/changelog/db.changelog-master.yaml`; последняя исходная миграция `151-remove-worker-catalog-owner.sql`.
