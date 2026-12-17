# Карта публичных REST-маршрутов и доменных владельцев

Исходный инвентарь Java controller annotations содержит 274 уникальных пар HTTP method/path, включая aliases. Источник — `backend/api/src/main/java/ru/hgd/sdlc/adapters/rest` в исходной ревизии составления карты. На шаге 1 [плана Control Plane и Execution Plane](plan.md) сравнить инвентарь с фактически зарегистрированными Spring RequestMappingHandlerMapping на выбранной ревизии, включая новые маршруты. Целевой инвентарь относительно этого исходного набора составляет 275 маршрутов с добавлением `GET /api/events/runs` (новый на шаге 1.1). Сохранить media types, request/response, ошибки, query parameters, idempotency и политику доступа.

Все маршруты остаются публичными HTTP-адаптерами Control Plane по `/api/...`. Владелец в таблице — домен use case. Операции, которым нужен workspace, ACP-сессия, процесс или локальный лог, выполняются через проверяемый owner routing к Worker. Для них сохраняются существующие разрешения, проверка `workerId`/`incarnationId`, контракт ответа при недоступном владельце и streaming. Локальные Java-контракты и сохраняющийся owner routing описаны в [основном плане](plan.md#6-java-контракты-исполнения-и-локальные-события).

| Домен | Количество маршрутов в целевом инвентаре |
|---|---:|
| Identity | 18 |
| Projects | 22 |
| Catalog | 55 |
| Integrations | 27 |
| Orchestration | 87 |
| Scheduling | 8 |
| Evaluation | 23 |
| Assistant | 14 |
| Notifications | 8 |
| Analytics | 6 |
| Control Plane HTTP и композиция | 7 |
| Итого | 275 |

## Identity

| HTTP | Публичный путь | Текущий контроллер |
|---|---|---|
| PATCH | `/api/admin/teams/{teamId}` | `team/AdminTeamController.java` |
| GET | `/api/admin/teams` | `team/AdminTeamController.java` |
| POST | `/api/admin/teams` | `team/AdminTeamController.java` |
| PUT | `/api/admin/users/{userId}/password` | `auth/UserManagementController.java` |
| DELETE | `/api/admin/users/{userId}` | `auth/UserManagementController.java` |
| PATCH | `/api/admin/users/{userId}` | `auth/UserManagementController.java` |
| GET | `/api/admin/users` | `auth/UserManagementController.java` |
| POST | `/api/admin/users` | `auth/UserManagementController.java` |
| GET | `/api/auth/config` | `auth/AuthConfigController.java` |
| POST | `/api/auth/login` | `auth/AuthController.java` |
| POST | `/api/auth/logout` | `auth/AuthController.java` |
| GET | `/api/auth/me` | `auth/AuthController.java` |
| GET | `/api/auth/role-catalog` | `auth/AuthController.java` |
| PUT | `/api/settings/api-keys/{id}/projects` | `settings/ApiKeySettingsController.java` |
| POST | `/api/settings/api-keys/{id}/revoke` | `settings/ApiKeySettingsController.java` |
| GET | `/api/settings/api-keys` | `settings/ApiKeySettingsController.java` |
| POST | `/api/settings/api-keys` | `settings/ApiKeySettingsController.java` |
| GET | `/api/teams` | `team/TeamController.java` |

## Projects

| HTTP | Публичный путь | Текущий контроллер |
|---|---|---|
| GET | `/api/launch-profiles/search` | `project/LaunchProfileSearchController.java` |
| GET | `/api/launch-profiles` | `project/LaunchProfileSearchController.java` |
| POST | `/api/projects/{projectId}/archive` | `project/ProjectController.java` |
| GET | `/api/projects/{projectId}/commit-settings` | `project/ProjectController.java` |
| PATCH | `/api/projects/{projectId}/commit-settings` | `project/ProjectController.java` |
| PUT | `/api/projects/{projectId}/launch-profiles/{profileId}/product-owner-access` | `project/ProjectLaunchProfileController.java` |
| DELETE | `/api/projects/{projectId}/launch-profiles/{profileId}` | `project/ProjectLaunchProfileController.java` |
| GET | `/api/projects/{projectId}/launch-profiles/{profileId}` | `project/ProjectLaunchProfileController.java` |
| GET | `/api/projects/{projectId}/launch-profiles` | `project/ProjectLaunchProfileController.java` |
| PUT | `/api/projects/{projectId}/launch-profiles` | `project/ProjectLaunchProfileController.java` |
| DELETE | `/api/projects/{projectId}/publication-templates` | `project/ProjectController.java` |
| GET | `/api/projects/{projectId}/publication-templates` | `project/ProjectController.java` |
| PUT | `/api/projects/{projectId}/publication-templates` | `project/ProjectController.java` |
| POST | `/api/projects/{projectId}/restore` | `project/ProjectController.java` |
| GET | `/api/projects/{projectId}/rules/templates/{provider}` | `project/ProjectController.java` |
| GET | `/api/projects/{projectId}/rules` | `project/ProjectController.java` |
| PATCH | `/api/projects/{projectId}/rules` | `project/ProjectController.java` |
| DELETE | `/api/projects/{projectId}` | `project/ProjectController.java` |
| GET | `/api/projects/{projectId}` | `project/ProjectController.java` |
| PATCH | `/api/projects/{projectId}` | `project/ProjectController.java` |
| GET | `/api/projects` | `project/ProjectController.java` |
| POST | `/api/projects` | `project/ProjectController.java` |

## Catalog

| HTTP | Публичный путь | Текущий контроллер |
|---|---|---|
| GET | `/api/flows/query` | `catalog/workflow/FlowReadController.java` |
| POST | `/api/flows/validate` | `catalog/workflow/FlowValidationController.java` |
| POST | `/api/flows/{flowId}/deprecate` | `catalog/workflow/FlowController.java` |
| POST | `/api/flows/{flowId}/save` | `catalog/workflow/FlowController.java` |
| DELETE | `/api/flows/{flowId}/versions/{version}/draft` | `catalog/workflow/FlowController.java` |
| GET | `/api/flows/{flowId}/versions/{version}` | `catalog/workflow/FlowReadController.java` |
| GET | `/api/flows/{flowId}/versions` | `catalog/workflow/FlowReadController.java` |
| GET | `/api/flows/{flowId}` | `catalog/workflow/FlowReadController.java` |
| GET | `/api/flows` | `catalog/workflow/FlowReadController.java` |
| GET | `/api/product-pipeline/flows` | `productpipeline/ProductPipelineFlowController.java` |
| POST | `/api/publications/flows/{flowId}/versions/{version}/approve` | `publication/FlowPublicationApprovalController.java` |
| POST | `/api/publications/flows/{flowId}/versions/{version}/reject` | `publication/PublicationModerationController.java` |
| POST | `/api/publications/flows/{flowId}/versions/{version}/retry` | `publication/PublicationController.java` |
| POST | `/api/publications/flows/{flowId}/versions/{version}/withdraw` | `publication/PublicationModerationController.java` |
| GET | `/api/publications/jobs` | `publication/PublicationReadController.java` |
| POST | `/api/publications/requests/{requestId}/jobs/{jobId}/recover` | `publication/PublicationController.java` |
| GET | `/api/publications/requests/{requestId}/jobs` | `publication/PublicationReadController.java` |
| GET | `/api/publications/requests` | `publication/PublicationReadController.java` |
| POST | `/api/publications/skills/{skillId}/versions/{version}/approve` | `publication/PublicationController.java` |
| POST | `/api/publications/skills/{skillId}/versions/{version}/reject` | `publication/PublicationModerationController.java` |
| POST | `/api/publications/skills/{skillId}/versions/{version}/retry` | `publication/PublicationController.java` |
| POST | `/api/publications/skills/{skillId}/versions/{version}/withdraw` | `publication/PublicationModerationController.java` |
| POST | `/api/publications/subagents/{subagentId}/versions/{version}/approve` | `publication/PublicationController.java` |
| POST | `/api/publications/subagents/{subagentId}/versions/{version}/reject` | `publication/PublicationModerationController.java` |
| POST | `/api/publications/subagents/{subagentId}/versions/{version}/retry` | `publication/PublicationController.java` |
| POST | `/api/publications/subagents/{subagentId}/versions/{version}/withdraw` | `publication/PublicationModerationController.java` |
| PUT | `/api/settings/catalog/repair` | `settings/CatalogRepairController.java` |
| PUT | `/api/settings/catalog` | `settings/SettingsController.java` |
| GET | `/api/skill-templates/{provider}` | `catalog/skill/SkillTemplateController.java` |
| GET | `/api/skills/pending-publication` | `catalog/skill/SkillController.java` |
| GET | `/api/skills/query` | `catalog/skill/SkillController.java` |
| GET | `/api/skills/tags` | `catalog/skill/SkillController.java` |
| POST | `/api/skills/{skillId}/deprecate` | `catalog/skill/SkillController.java` |
| POST | `/api/skills/{skillId}/save` | `catalog/skill/SkillController.java` |
| POST | `/api/skills/{skillId}/versions/{version}/approve` | `catalog/skill/SkillController.java` |
| DELETE | `/api/skills/{skillId}/versions/{version}/draft` | `catalog/skill/SkillController.java` |
| POST | `/api/skills/{skillId}/versions/{version}/files/content` | `catalog/skill/SkillController.java` |
| GET | `/api/skills/{skillId}/versions/{version}/files` | `catalog/skill/SkillController.java` |
| POST | `/api/skills/{skillId}/versions/{version}/reject` | `catalog/skill/SkillController.java` |
| GET | `/api/skills/{skillId}/versions/{version}` | `catalog/skill/SkillController.java` |
| GET | `/api/skills/{skillId}/versions` | `catalog/skill/SkillController.java` |
| GET | `/api/skills/{skillId}` | `catalog/skill/SkillController.java` |
| GET | `/api/skills` | `catalog/skill/SkillController.java` |
| GET | `/api/subagents/pending-publication` | `catalog/subagent/SubagentController.java` |
| GET | `/api/subagents/query` | `catalog/subagent/SubagentController.java` |
| GET | `/api/subagents/tags` | `catalog/subagent/SubagentController.java` |
| POST | `/api/subagents/{subagentId}/deprecate` | `catalog/subagent/SubagentController.java` |
| POST | `/api/subagents/{subagentId}/save` | `catalog/subagent/SubagentController.java` |
| POST | `/api/subagents/{subagentId}/versions/{version}/approve` | `catalog/subagent/SubagentController.java` |
| DELETE | `/api/subagents/{subagentId}/versions/{version}/draft` | `catalog/subagent/SubagentController.java` |
| POST | `/api/subagents/{subagentId}/versions/{version}/reject` | `catalog/subagent/SubagentController.java` |
| GET | `/api/subagents/{subagentId}/versions/{version}` | `catalog/subagent/SubagentController.java` |
| GET | `/api/subagents/{subagentId}/versions` | `catalog/subagent/SubagentController.java` |
| GET | `/api/subagents/{subagentId}` | `catalog/subagent/SubagentController.java` |
| GET | `/api/subagents` | `catalog/subagent/SubagentController.java` |

## Integrations

| HTTP | Публичный путь | Текущий контроллер |
|---|---|---|
| POST | `/api/external-gates/callback/{providerType}` | `externalgate/ExternalGateCallbackController.java` |
| POST | `/api/external-gates/callback/{runId}/{gateId}` | `externalgate/ExternalGateCallbackController.java` |
| GET | `/api/external-gates/providers` | `externalgate/ExternalGateProviderController.java` |
| GET | `/api/projects/{projectId}/external-gates/adapters/callback-info` | `externalgate/ExternalGateAdapterController.java` |
| POST | `/api/projects/{projectId}/external-gates/adapters/{id}/callback-token/rotate` | `externalgate/ExternalGateAdapterController.java` |
| POST | `/api/projects/{projectId}/external-gates/adapters/{id}/test-connection` | `externalgate/ExternalGateAdapterController.java` |
| DELETE | `/api/projects/{projectId}/external-gates/adapters/{id}` | `externalgate/ExternalGateAdapterController.java` |
| GET | `/api/projects/{projectId}/external-gates/adapters/{id}` | `externalgate/ExternalGateAdapterController.java` |
| PUT | `/api/projects/{projectId}/external-gates/adapters/{id}` | `externalgate/ExternalGateAdapterController.java` |
| GET | `/api/projects/{projectId}/external-gates/adapters` | `externalgate/ExternalGateAdapterController.java` |
| POST | `/api/projects/{projectId}/external-gates/adapters` | `externalgate/ExternalGateAdapterController.java` |
| POST | `/api/projects/{projectId}/mcp-servers/render-preview` | `settings/ProjectMcpSettingsController.java` |
| PATCH | `/api/projects/{projectId}/mcp-servers/{id}/enabled` | `settings/ProjectMcpSettingsController.java` |
| DELETE | `/api/projects/{projectId}/mcp-servers/{id}` | `settings/ProjectMcpSettingsController.java` |
| PUT | `/api/projects/{projectId}/mcp-servers/{id}` | `settings/ProjectMcpSettingsController.java` |
| GET | `/api/projects/{projectId}/mcp-servers` | `settings/ProjectMcpSettingsController.java` |
| POST | `/api/projects/{projectId}/mcp-servers` | `settings/ProjectMcpSettingsController.java` |
| POST | `/api/settings/mcp-servers/render-preview` | `settings/McpSettingsController.java` |
| PATCH | `/api/settings/mcp-servers/{id}/enabled` | `settings/McpSettingsController.java` |
| DELETE | `/api/settings/mcp-servers/{id}` | `settings/McpSettingsController.java` |
| PUT | `/api/settings/mcp-servers/{id}` | `settings/McpSettingsController.java` |
| GET | `/api/settings/mcp-servers` | `settings/McpSettingsController.java` |
| POST | `/api/settings/mcp-servers` | `settings/McpSettingsController.java` |
| DELETE | `/api/settings/scm-providers/{id}` | `settings/ScmProviderSettingsController.java` |
| PATCH | `/api/settings/scm-providers/{id}` | `settings/ScmProviderSettingsController.java` |
| GET | `/api/settings/scm-providers` | `settings/ScmProviderSettingsController.java` |
| POST | `/api/settings/scm-providers` | `settings/ScmProviderSettingsController.java` |

## Orchestration

| HTTP | Публичный путь | Текущий контроллер |
|---|---|---|
| GET | `/api/external-gates/executions/{executionId}/exchanges` | `externalgate/ExternalGateRunController.java` |
| POST | `/api/external-gates/executions/{executionId}/retry-dispatch` | `externalgate/ExternalGateRunController.java` |
| POST | `/api/external/v1/runs/launch` | `external/ExternalRuntimeController.java` |
| GET | `/api/gates/inbox` | `runtime/GateCommandController.java` |
| POST | `/api/gates/{gateId}/answer-clarification` | `runtime/AiClarificationController.java` |
| POST | `/api/gates/{gateId}/approve` | `runtime/GateCommandController.java` |
| POST | `/api/gates/{gateId}/ask/stream` | `runtime/GateConversationController.java` |
| POST | `/api/gates/{gateId}/ask` | `runtime/GateConversationController.java` |
| GET | `/api/gates/{gateId}/changes` | `runtime/RunOwnerDataController.java` |
| GET | `/api/gates/{gateId}/chat/models` | `runtime/GateConversationController.java` |
| GET | `/api/gates/{gateId}/chat` | `runtime/GateConversationController.java` |
| GET | `/api/gates/{gateId}/clarification` | `runtime/AiClarificationController.java` |
| GET | `/api/gates/{gateId}/commands/{commandId}` | `runtime/GateCommandController.java` |
| GET | `/api/gates/{gateId}/diff` | `runtime/RunOwnerDataController.java` |
| POST | `/api/gates/{gateId}/request-rework` | `runtime/GateCommandController.java` |
| POST | `/api/gates/{gateId}/submit-input` | `runtime/GateCommandController.java` |
| POST | `/api/gates/{gateId}/takeover/continue` | `runtime/TakeoverController.java` |
| POST | `/api/gates/{gateId}/takeover/start` | `runtime/TakeoverController.java` |
| POST | `/api/projects/{projectId}/launch-profiles/{profileId}/runs` | `project/ProductOwnerProfileRunController.java` |
| GET | `/api/projects/{projectId}/runs` | `project/ProjectController.java` |
| POST | `/api/projects/{projectId}/runs` | `runtime/RunCreationController.java` |
| GET | `/api/runs/count` | `runtime/RuntimeController.java` |
| GET | `/api/runs/creators` | `runtime/RuntimeController.java` |
| GET | `/api/runs/debug` | `runtime/RuntimeController.java` |
| GET | `/api/runs/external-gate-preflight` | `externalgate/ExternalGatePreflightController.java` |
| POST | `/api/runs/mcp-preflight` | `runtime/RunMcpPreflightController.java` |
| POST | `/api/runs/model-preflight` | `runtime/RunModelPreflightController.java` |
| POST | `/api/runs/purge` | `runtime/RunPurgeController.java` |
| GET | `/api/runs/{runId}/artifacts/{artifactVersionId}/content` | `runtime/RunOwnerDataController.java` |
| GET | `/api/runs/{runId}/artifacts` | `runtime/RuntimeController.java` |
| GET | `/api/runs/{runId}/audit/count` | `runtime/RuntimeController.java` |
| GET | `/api/runs/{runId}/audit/query` | `runtime/RuntimeController.java` |
| GET | `/api/runs/{runId}/audit/{eventId}` | `runtime/RuntimeController.java` |
| GET | `/api/runs/{runId}/audit` | `runtime/RuntimeController.java` |
| POST | `/api/runs/{runId}/cancel` | `runtime/RunCancellationController.java` |
| GET | `/api/runs/{runId}/changes` | `runtime/RunWorkspaceReadController.java` |
| GET | `/api/runs/{runId}/debug-continuation/options` | `runtime/DebugContinuationController.java` |
| GET | `/api/runs/{runId}/debug-continuations/current` | `runtime/DebugContinuationController.java` |
| POST | `/api/runs/{runId}/debug-continuations/{operationId}/retry` | `runtime/DebugContinuationController.java` |
| POST | `/api/runs/{runId}/debug-continuations` | `runtime/DebugContinuationController.java` |
| GET | `/api/runs/{runId}/diff` | `runtime/RunWorkspaceReadController.java` |
| GET | `/api/runs/{runId}/external-gates` | `externalgate/ExternalGateRunController.java` |
| GET | `/api/runs/{runId}/failure-snapshots/availability` | `runtime/FailureSnapshotController.java` |
| GET | `/api/runs/{runId}/failure-snapshots/by-request/{requestKey}` | `runtime/FailureSnapshotController.java` |
| GET | `/api/runs/{runId}/failure-snapshots/latest` | `runtime/FailureSnapshotController.java` |
| POST | `/api/runs/{runId}/failure-snapshots/{operationId}/retry-push` | `runtime/FailureSnapshotController.java` |
| POST | `/api/runs/{runId}/failure-snapshots` | `runtime/FailureSnapshotController.java` |
| GET | `/api/runs/{runId}/file/raw` | `runtime/RunWorkspaceReadController.java` |
| GET | `/api/runs/{runId}/file` | `runtime/RunWorkspaceReadController.java` |
| PUT | `/api/runs/{runId}/file` | `runtime/RunWorkspaceWriteController.java` |
| GET | `/api/runs/{runId}/gates/current` | `runtime/GateCommandController.java` |
| GET | `/api/runs/{runId}/gates` | `runtime/GateCommandController.java` |
| GET | `/api/runs/{runId}/launch-params` | `runtime/RuntimeController.java` |
| GET | `/api/runs/{runId}/nodes/{nodeExecutionId}/log` | `runtime/RunOwnerDataController.java` |
| GET | `/api/runs/{runId}/nodes` | `runtime/RuntimeController.java` |
| GET | `/api/runs/{runId}/pr-states` | `runtime/RunOwnerDataController.java` |
| POST | `/api/runs/{runId}/publish/retry` | `runtime/RunContinuationController.java` |
| POST | `/api/runs/{runId}/recover` | `runtime/RunContinuationController.java` |
| POST | `/api/runs/{runId}/resume` | `runtime/RunContinuationController.java` |
| POST | `/api/runs/{runId}/retry` | `runtime/RunContinuationController.java` |
| GET | `/api/runs/{runId}/tree` | `runtime/RunWorkspaceReadController.java` |
| GET | `/api/runs/{runId}` | `runtime/RuntimeController.java` |
| GET | `/api/runs` | `runtime/RuntimeController.java` |
| POST | `/api/runs` | `runtime/RunCreationController.java` |
| GET | `/api/runtime/acp/processes` | `runtime/RuntimeMonitoringController.java` |
| POST | `/api/runtime/gates/{gateId}/approve` | `runtime/GateCommandController.java` |
| GET | `/api/runtime/gates/{gateId}/permissions` | `runtime/GateCommandController.java` |
| POST | `/api/runtime/gates/{gateId}/request-rework` | `runtime/GateCommandController.java` |
| POST | `/api/runtime/gates/{gateId}/review-comments/context` | `runtime/GateReviewController.java` |
| POST | `/api/runtime/gates/{gateId}/review-comments/{commentId}/replies` | `runtime/GateReviewController.java` |
| GET | `/api/runtime/gates/{gateId}/review-comments` | `runtime/GateReviewController.java` |
| POST | `/api/runtime/gates/{gateId}/review-comments` | `runtime/GateReviewController.java` |
| POST | `/api/runtime/gates/{gateId}/review-decision` | `runtime/GateReviewController.java` |
| GET | `/api/runtime/gates/{gateId}/review` | `runtime/GateReviewController.java` |
| POST | `/api/runtime/gates/{gateId}/start-review` | `runtime/GateReviewController.java` |
| POST | `/api/runtime/server-state/workers/drain` | `runtime/WorkerDrainController.java` |
| POST | `/api/runtime/server-state/workers/recovery/confirm` | `runtime/WorkerRecoveryController.java` |
| POST | `/api/runtime/server-state/workers/shutdown` | `runtime/WorkerDrainController.java` |
| GET | `/api/runtime/server-state/workers` | `runtime/ServerStateController.java` |
| GET | `/api/runtime/workspace-cleanup/log` | `runtime/RuntimeMonitoringController.java` |
| GET | `/api/runtime/workspace-cleanup` | `runtime/RuntimeMonitoringController.java` |
| GET | `/api/settings/coding-agent/check/{checkId}` | `settings/CodingAgentModelsController.java` |
| POST | `/api/settings/coding-agent/check` | `settings/CodingAgentModelsController.java` |
| GET | `/api/settings/coding-agent/models` | `settings/CodingAgentModelsController.java` |
| GET | `/api/settings/runtime/agent-command` | `settings/SettingsController.java` |
| GET | `/api/settings/runtime` | `settings/SettingsController.java` |
| PUT | `/api/settings/runtime` | `settings/SettingsController.java` |

## Scheduling

| HTTP | Публичный путь | Текущий контроллер |
|---|---|---|
| POST | `/api/run-schedules/{scheduleId}/pause` | `runtime/RunScheduleController.java` |
| POST | `/api/run-schedules/{scheduleId}/resume` | `runtime/RunScheduleController.java` |
| POST | `/api/run-schedules/{scheduleId}/trigger` | `runtime/RunScheduleController.java` |
| DELETE | `/api/run-schedules/{scheduleId}` | `runtime/RunScheduleController.java` |
| PATCH | `/api/run-schedules/{scheduleId}` | `runtime/RunScheduleController.java` |
| GET | `/api/run-schedules` | `runtime/RunScheduleController.java` |
| POST | `/api/run-schedules` | `runtime/RunScheduleController.java` |
| GET | `/api/settings/jobs` | `settings/SettingsController.java` |

## Evaluation

| HTTP | Публичный путь | Текущий контроллер |
|---|---|---|
| DELETE | `/api/benchmark/baskets/{id}/cases/{caseId}` | `benchmark/BenchmarkBasketController.java` |
| GET | `/api/benchmark/baskets/{id}/cases/{sourceRunId}/health` | `benchmark/BenchmarkBasketController.java` |
| POST | `/api/benchmark/baskets/{id}/cases` | `benchmark/BenchmarkBasketController.java` |
| POST | `/api/benchmark/baskets/{id}/copy` | `benchmark/BenchmarkBasketController.java` |
| GET | `/api/benchmark/baskets/{id}` | `benchmark/BenchmarkBasketController.java` |
| POST | `/api/benchmark/baskets` | `benchmark/BenchmarkBasketController.java` |
| POST | `/api/benchmark/benchmarks/{id}/runs` | `benchmark/BenchmarkDefinitionController.java` |
| DELETE | `/api/benchmark/benchmarks/{id}` | `benchmark/BenchmarkDefinitionController.java` |
| GET | `/api/benchmark/benchmarks/{id}` | `benchmark/BenchmarkDefinitionController.java` |
| PUT | `/api/benchmark/benchmarks/{id}` | `benchmark/BenchmarkDefinitionController.java` |
| GET | `/api/benchmark/benchmarks` | `benchmark/BenchmarkDefinitionController.java` |
| POST | `/api/benchmark/benchmarks` | `benchmark/BenchmarkDefinitionController.java` |
| GET | `/api/benchmark/judge-defaults` | `benchmark/BenchmarkReportReadController.java` |
| GET | `/api/benchmark/projects/{projectId}/sources` | `benchmark/BenchmarkBasketController.java` |
| POST | `/api/benchmark/runs/{id}/cases/{caseId}/cancel` | `benchmark/BenchmarkCommandController.java` |
| GET | `/api/benchmark/runs/{id}/cases/{caseId}/evaluations/{evaluationId}/log` | `benchmark/BenchmarkJudgeLogController.java` |
| POST | `/api/benchmark/runs/{id}/cases/{caseId}/judge/retry` | `benchmark/BenchmarkCommandController.java` |
| GET | `/api/benchmark/runs/{id}/cases/{caseId}` | `benchmark/BenchmarkReportReadController.java` |
| POST | `/api/benchmark/runs/{id}/recommendations/{recommendationId}/decisions` | `benchmark/BenchmarkCommandController.java` |
| GET | `/api/benchmark/runs/{id}/report` | `benchmark/BenchmarkReportReadController.java` |
| DELETE | `/api/benchmark/runs/{id}` | `benchmark/BenchmarkRunDeletionController.java` |
| GET | `/api/benchmark/runs/{id}` | `benchmark/BenchmarkRunReadController.java` |
| GET | `/api/benchmark/runs` | `benchmark/BenchmarkRunReadController.java` |

## Assistant

| HTTP | Публичный путь | Текущий контроллер |
|---|---|---|
| GET | `/api/assistant/capabilities` | `assistant/AssistantProposalController.java` |
| GET | `/api/assistant/chat/models` | `assistant/AssistantController.java` |
| GET | `/api/assistant/conversations/{id}/chat/models` | `assistant/AssistantController.java` |
| POST | `/api/assistant/conversations/{id}/chat/stream` | `assistant/AssistantStreamController.java` |
| POST | `/api/assistant/conversations/{id}/chat` | `assistant/AssistantController.java` |
| GET | `/api/assistant/conversations/{id}/messages` | `assistant/AssistantController.java` |
| POST | `/api/assistant/conversations/{id}/rename` | `assistant/AssistantController.java` |
| DELETE | `/api/assistant/conversations/{id}` | `assistant/AssistantController.java` |
| GET | `/api/assistant/conversations` | `assistant/AssistantController.java` |
| POST | `/api/assistant/conversations` | `assistant/AssistantController.java` |
| GET | `/api/assistant/events` | `assistant/AssistantProposalController.java` |
| GET | `/api/assistant/proposals/pending` | `assistant/AssistantProposalController.java` |
| POST | `/api/assistant/proposals/{id}/decide` | `assistant/AssistantProposalController.java` |
| GET | `/api/assistant/proposals` | `assistant/AssistantProposalController.java` |

## Notifications

| HTTP | Публичный путь | Текущий контроллер |
|---|---|---|
| DELETE | `/api/projects/{projectId}/webhooks/outbound/{id}` | `webhook/WebhookController.java` |
| GET | `/api/projects/{projectId}/webhooks/outbound/{id}` | `webhook/WebhookController.java` |
| PUT | `/api/projects/{projectId}/webhooks/outbound/{id}` | `webhook/WebhookController.java` |
| GET | `/api/projects/{projectId}/webhooks/outbound` | `webhook/WebhookController.java` |
| POST | `/api/projects/{projectId}/webhooks/outbound` | `webhook/WebhookController.java` |
| GET | `/api/projects/{projectId}/webhooks/settings` | `webhook/WebhookController.java` |
| PUT | `/api/projects/{projectId}/webhooks/settings` | `webhook/WebhookController.java` |
| GET | `/api/runs/{runId}/outbound-records` | `webhook/WebhookController.java` |

## Analytics

| HTTP | Публичный путь | Текущий контроллер |
|---|---|---|
| GET | `/api/analytics/members/runs` | `analytics/AnalyticsController.java` |
| GET | `/api/analytics/options` | `analytics/AnalyticsController.java` |
| GET | `/api/analytics/projects/{projectId}/autonomy` | `analytics/AnalyticsController.java` |
| GET | `/api/analytics/teams` | `analytics/AnalyticsController.java` |
| GET | `/api/overview` | `dashboard/OverviewController.java` |
| GET | `/api/runtime/server-state/metrics` | `runtime/ServerStateController.java` |

## Control Plane HTTP и композиция

| HTTP | Публичный путь | Текущий контроллер |
|---|---|---|
| GET | `/api/app-logs/stream` | `settings/AppLogsController.java` |
| GET | `/api/events/runs` | `events/RunEventStreamController.java` (новый) |
| GET | `/api/health` | `system/HealthController.java` |
| PUT | `/api/settings/first-run/model` | `settings/FirstRunSetupController.java` |
| GET | `/api/settings/first-run` | `settings/FirstRunSetupController.java` |
| GET | `/api/settings/publish-modes` | `settings/SettingsController.java` |
| GET | `/api/system/version` | `system/AppVersionController.java` |

## Правила составных операций

- `/api/events/runs` обслуживает Event Stream в Control Plane. Авторизованные компактные проекции Run предоставляет Orchestration. Все реплики Control Plane получают уведомления об изменениях; доставка клиенту выполняется репликой его SSE-соединения. Начальный snapshot, сравнение ревизий, фильтры, переподключение и масштабирование чтения определены в [разделе 8.1](plan.md#81-событийная-модель-и-масштабирование-чтения).
- `GET /api/settings/runtime`, `GET /api/settings/publish-modes` и `GET /api/settings/first-run` используют композицию узких read-контрактов Orchestration, Projects, Identity, Catalog и Integrations по фактическим полям. Runtime settings принадлежат Orchestration; изменение model при первом запуске делегируется тому же runtime use case.
- `GET /api/settings/jobs` — Scheduling и диагностические сведения о локальных таймерах Worker.
- CRUD проектов и launch profiles принадлежат Projects. `/api/projects/{projectId}/runs` (GET/POST) и запуск по product-owner profile принадлежат Orchestration с проверкой доступа и слепком профиля через Projects и Catalog.
- Catalog использует для `/api/product-pipeline/flows` необходимые настройки runtime через read-контракт Orchestration.
- `GET /api/runs/{runId}/outbound-records` — Notifications проверяет авторизованную связь Run/project через Orchestration и читает свою историю доставки.
- `/api/overview`, `/api/analytics/**`, метрики используют read models Analytics и необходимые авторизованные данные других доменов через определённые query-контракты.
- `/api/auth/login`, logout, me и API-key management используют Identity. Генерация/возврат credential и проверка прав сохраняют существующие контракты.
- Внешние Gate callbacks принадлежат Integrations на границе проверки external credential; Orchestration атомарно принимает результат Gate и адресно будит владельца. Сохраняются текущие idempotency, aliases и контракт callback response.
- Workspace, raw files, diff, PR state, node logs, benchmark evidence/log, Assistant и Gate chat/stream направляются к актуальному владельцу с проверкой actor, Run/Conversation/Benchmark binding и поколения Worker. Control Plane читает сохранённые бизнес-метаданные при недоступном Worker.
- Control Plane выдаёт SPA/assets, сведения о версии и readiness/liveness/health. Они учитываются отдельно от controller annotations; `/api/app-logs/stream` обслуживает авторизованный выбор источника логов.
