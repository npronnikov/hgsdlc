# Рефакторинг God-классов — индекс

Полный план: `/Users/nick/.claude/plans/context-backend-majestic-pony.md`

## Порядок фаз (жёсткий)

```
Phase 0 — shared helpers (нулевой риск)
  0.1 TextUtil
  0.2 JsonPayloads
  0.3 CommandResult (record)
  0.4 RunWorkspacePaths
  0.5 WorkspaceFs
  0.6 ArtifactPathResolver
  0.7 HumanInputArtifactResolver + HumanInputEditableArtifact (record)
  0.8 RunGitCommandRunner

Phase 1 — тематические модули (средний риск)
  Execution:
    1.1  NodeCheckpointService          ← RunStepService
    1.2  GitReviewService (расширить)   ← RunStepService git-status block
    1.3  StepSummaryService             ← RunStepService
    1.4  GatePayloadBuilder             ← RunStepService
    1.5  ArtifactMaterializer           ← RunStepService
    1.6  RunWorkspaceBootstrap          ← RunLifecycleService
    1.7  WorkBranchService              ← RunLifecycleService
    1.8  CreateRunValidator             ← RunLifecycleService
    1.9  GateCheckpointRollback         ← GateDecisionService
    1.10 GateSubmissionValidator        ← GateDecisionService
    1.11 GateStepSummaryBuilder         ← GateDecisionService
  Publication:
    1.12 CatalogGitClient               ← PublicationService
    1.13 ScmApiClient                   ← PublicationService + PrPollService
    1.14 CatalogYamlWriter              ← PublicationService
  Settings:
    1.15 SettingsNormalizer             ← SettingsService
    1.16 AgentTemplateLoader            ← SettingsService
    1.17 LegacyGitPasswordMigration     ← SettingsService → bootstrap/

Phase 2 — расщепление оркестраторов (высокий риск)
  2.1 RuntimeStepTxService → 5 TX-сервисов
  2.2 RunStepService → slim orchestrator + AiNodeExecutor + CommandNodeExecutor
  2.3 RunLifecycleService → slim (~250 LOC)
  2.4 GateDecisionService → slim (~250 LOC)
  2.5 PublicationService → slim + 3 стратегии + PublicationPipeline
  2.6 SettingsService → slim + SystemSettingStore + RuntimeSettingsAssembler
```

## Файлы per-class

| Файл | God-класс | Текущий LOC | Целевой LOC |
|---|---|---|---|
| [run-step-service.md](run-step-service.md) | RunStepService | 2579 | ~250 + 6 collaborators |
| [runtime-step-tx-service.md](runtime-step-tx-service.md) | RuntimeStepTxService | 1120 | удалён → 5 TX-сервисов |
| [run-lifecycle-service.md](run-lifecycle-service.md) | RunLifecycleService | 1081 | ~250 + 3 collaborators |
| [gate-decision-service.md](gate-decision-service.md) | GateDecisionService | 1022 | ~250 + 3 collaborators |
| [publication-service.md](publication-service.md) | PublicationService | 1209 | ~280 + 5 классов |
| [settings-service.md](settings-service.md) | SettingsService | 1016 | ~200 + 4 класса |

## Phase 0 backbone — потребители

Все Phase 0 helpers используются несколькими классами. Создавать в этом порядке:

```
domain/shared/util/TextUtil.java
application/execution/result/CommandResult.java          (public record)
application/execution/result/HumanInputEditableArtifact.java (public record)
application/execution/support/JsonPayloads.java
application/execution/support/RunWorkspacePaths.java
application/execution/support/WorkspaceFs.java
application/execution/support/ArtifactPathResolver.java
application/execution/support/HumanInputArtifactResolver.java
application/execution/support/RunGitCommandRunner.java
```

После создания каждого: удалить дубли из RunStepService, RunLifecycleService, GateDecisionService, RuntimeStepTxService, GateAskService, NodeLogService, RunPublishService, GitReviewService.

## Acceptance-критерии Phase 0

```bash
git grep -nE 'private (Path|void|String|long|boolean) (resolveRunWorkspaceRoot|resolveProjectScopeRoot|resolveRunScopeRoot|writeFile|createDirectories|truncate|toJson|mapOf|trimToNull|normalize)\b' \
  backend/src/main/java/ru/hgd/sdlc/application/execution \
  backend/src/main/java/ru/hgd/sdlc/application/settings \
  backend/src/main/java/ru/hgd/sdlc/application/publication | wc -l
# → 0

cd backend && ./gradlew test
```
