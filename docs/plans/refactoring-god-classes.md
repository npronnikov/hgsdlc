# Refactoring God Classes — Backend

## Context

В backend накопилось ~10 классов >700 LOC, в которых смешаны несколько ответственностей. Самые тяжёлые — `RunStepService` (2419 LOC, 14 зависимостей) и `RuntimeStepTxService` (1208 LOC, 36 `@Transactional` методов на 4 разных агрегата). Между `RunStepService` / `RunLifecycleService` / `GateDecisionService` буквально дублируются helper-блоки: workspace-path utils, file IO, `truncate`/`toJson`, `resolveProducedArtifactPath`, `HumanInputEditableArtifact` — 3–4 копии каждого. В `application/catalog/{skill,rule,workflow}` — три структурно одинаковых сервиса с побайтно совпадающим versioning-pipeline. План раскалывает эти классы поэтапно: сначала бесшовные выносы shared-utility (нулевой риск), затем тематические модули (git, артефакты, human-input), и только в конце — расщепление оркестраторов на специализированные handlers.

Цели: сократить топ-классы до 200–400 LOC, чтобы соответствовали соседям в `application/execution/service/` (`GateAskService` 280, `RunPublishService` 650, `NodeLogService` 281). Не вводить новые абстракции «на будущее» — только под конкретный дубль/смешение.

## Инвентарь God Classes (backend)

| Класс | LOC | Deps | Главная проблема |
|---|---|---|---|
| [RunStepService.java](backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunStepService.java) | 2419 | 14 | оркестрация + AI/command-handlers + артефакты + git checkpoint + git diff + step-summary parsing |
| [PublicationService.java](backend/src/main/java/ru/hgd/sdlc/application/publication/PublicationService.java) | 1209 | 6 | request/lifecycle + git CLI + HTTP/SCM + YAML serialization + settings loader |
| [RuntimeStepTxService.java](backend/src/main/java/ru/hgd/sdlc/application/execution/RuntimeStepTxService.java) | 1208 | 6 | 36 Tx-методов на 4 разных агрегата (Run / NodeExecution / Gate / Publish) |
| [RunLifecycleService.java](backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java) | 1084 | 15 | lifecycle commands + workspace bootstrap + git checkout/branch + recovery loop + validators |
| [SettingsService.java](backend/src/main/java/ru/hgd/sdlc/application/settings/SettingsService.java) | 1016 | 1 | typed-config-facade + normalizers + classpath template loader + legacy migration + composite use-cases |
| [GateDecisionService.java](backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateDecisionService.java) | 978 | 10 | 3 публичных метода + git rollback + human-input validation + дубль workspace-utils |
| [SkillService.java](backend/src/main/java/ru/hgd/sdlc/application/catalog/skill/SkillService.java) | 858 | 4 | дубль versioning-pipeline с RuleService/FlowService |
| [BenchmarkService.java](backend/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkService.java) | 828 | 14 | case-CRUD + run-orchestration + verdict-pipeline + synthetic FlowModel + artifact-resolver |
| [FlowService.java](backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/FlowService.java) | 745 | 6 | дубль versioning + `validateReferences` утёк сюда из FlowValidator |
| [RuleService.java](backend/src/main/java/ru/hgd/sdlc/application/catalog/rule/RuleService.java) | 666 | 3 | дубль versioning-pipeline |
| [FlowValidator.java](backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/FlowValidator.java) | 666 | 0 | большой, но единая ответственность — оставляем, только дополняем |

---

## Этап 1 — Shared utilities (низкий риск, ~1 PR)

Цель: убрать побайтные дубликаты helpers. Никакой смены поведения, чистый extract.

### 1.1 Утилиты — два пакета по природе зависимости

**`domain/shared/util/`** — только pure Java, без Spring и без Jackson (ArchUnit: `domain` не должен зависеть от `com.fasterxml.**`). Там уже живут `ChecksumUtil`, `SemverUtil`.
- `TextUtils` ← `truncate(String,int)` (RunStepService:993, GateDecisionService:921, RunLifecycleService:1052, RuntimeStepTxService:1153), `trimToNull`, `normalize`
- `MapUtils` ← `mapOf(Object... keyValues)` (RunStepService:2110, RunLifecycleService:1015, GateDecisionService:931, RuntimeStepTxService:1171)

**`application/shared/util/`** — только то, что требует Jackson (и потому не может идти в `domain`):
- `JsonUtils` ← `toJson(Object)` (RunStepService:2174, RunLifecycleService:989, RuntimeStepTxService:1163) — использует `ObjectMapper.writeValueAsString`

> **Не смешивать**: Jackson-зависимые классы в `domain/` сломают `ArchitectureTest` (правило `domainMustNotDependOnSpringJacksonOrOuterLayers`). `ru.hgd.sdlc.common.**` — legacy-пакет, запрещённый тем же тестом (правило `codebaseMustNotDependOnLegacyPackages`).

Поиск всех копий: `grep -nE "private (static )?String (truncate|toJson|trimToNull)"` по `application/`.

### 1.2 Создать `application/execution/workspace/RunWorkspacePathResolver`

Методы зависят от `RunEntity`/`NodeExecutionEntity` (доменные сущности) и потому остаются в `application`, а не в `domain`.

- Обе перегрузки `resolveRunWorkspaceRoot` (RunStepService:1606/1618, GateDecisionService:721/733, RunLifecycleService:765/777)
- `resolveProjectScopeRoot`, `resolveRunScopeRoot`, `resolveNodeExecutionRoot`
- `resolvePath`, `resolveGlobBase`, `relativizePath`, `isGlobPattern`

> `WorkspaceFileIo` **не создавать** — file I/O уже абстрагирован через `WorkspacePort` (`application/shared/port/out/`) + `DefaultWorkspaceAdapter` (`adapters/plugin/shared/`). Задача: заменить inline file-вызовы в god-классах на инжекцию `WorkspacePort`.

### 1.3 Создать `application/execution/artifact/ArtifactPathResolver`
- `resolveProducedArtifactPath` (RunStepService:1712, GateDecisionService:768)
- `resolveArtifactRefPath`, `resolveArtifactRefGlobMatch`, `artifactKeyForPath`, `artifactKeyForGlobMatch`, `toArtifactScope`, `defaultScope`, `isProducedArtifactDeclared`, `validateGlobArtifact`, record `GlobMatch`

### Verification (этап 1)
- `./gradlew test` — все Spring-тесты должны зелёным проходить без правок
- `ArchitectureTest` (ArchUnit) — новые пакеты не должны нарушать слоёвых правил
- `git diff` по 4 экзекьюшн-классам показывает только удаление дубликатов и инжект новых компонентов

**Ожидание:** -800/-1000 LOC из `RunStepService` / `RunLifecycleService` / `GateDecisionService` / `RuntimeStepTxService`.

---

## Этап 2 — Catalog versioning policy (низкий риск)

Цель: убрать тройной дубль versioning-pipeline между Skill/Rule/Flow сервисами.

### 2.1 `application/catalog/shared/`
- `CatalogVersioningPolicy` ← `parseVersion`, `parseVersionSafe`, `nextMinor`, `releaseVersion`, `resolveBaseMajor`, `findMaxPublishedMajor`, `findMaxPublishedMinorForMajor`, `resolveDraftVersion`, `resolvePublishVersion`, `bumpDraftVersion`. Параметризовать через интерфейс `VersionedCatalogEntity`.
- `CatalogScopeValidator` ← `parseScope`, `validateIdForScope`, константы `TEAM_SCOPE`/`ORGANIZATION_SCOPE`/`*_ID_PATTERN`
- `CatalogTagsNormalizer` ← `normalizeTags`, `normalizePlatformCode`, `normalizeFilter`, `normalizeKindFilter`, `normalizeOptional`

Источники в [SkillService.java:502-860](backend/src/main/java/ru/hgd/sdlc/application/catalog/skill/SkillService.java#L502-L860), [RuleService.java:356-666](backend/src/main/java/ru/hgd/sdlc/application/catalog/rule/RuleService.java#L356-L666), [FlowService.java:553-745](backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/FlowService.java#L553-L745).

### 2.2 Перенести `validateReferences` из `FlowService:487` в `FlowReferenceValidator` (новый класс рядом с `FlowValidator`), внедряемый в `FlowValidator`. Сохранить `FlowValidator` единой точкой входа.

### Verification
- Существующие тесты `SkillServiceTest`, `RuleServiceTest`, `FlowServiceTest` зелёные без правок
- `./gradlew test --tests "*Catalog*"` зелёное

**Ожидание:** Skill/Rule/Flow сервисы сжимаются до 350–500 LOC, ~600 LOC дубликата удаляется.

---

## Этап 3 — Domain modules для execution (средний риск)

Цель: вытащить когерентные тематические подсистемы из `RunStepService` / `RunLifecycleService` / `GateDecisionService`. Каждый подэтап — отдельный PR с тестами.

### 3.1 `application/execution/git/`
- `GitCheckpointService` ← `createCheckpointBeforeExecution` ([RunStepService.java:1319-1499](backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunStepService.java#L1319-L1499)) + `rollbackWorkspaceToCheckpoint` ([GateDecisionService.java:458-587](backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateDecisionService.java#L458-L587)) + `configureCheckpointGitIdentity` + `runGitCommand` / `ensureGitCommandSuccess` / `parseCheckpointSha`
- `GitChangeReporter` ← всё git-diff-сэмплирование для gate payload: [RunStepService.java:1911-2182](backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunStepService.java#L1911-L2182) (`listGitChanges`, `readUntrackedNumstat`, `expandGitPaths`, `runGitQuery`, `parseGitStatusPaths`, `parseGitNumstat`, `inferGitStatus`, `normalizeNumstatPath`, record `GitNumstat`)
- `RunGitBootstrap` ← `runGitCheckout`, `prepareWorkBranch`, `runGitOrThrow`, `executeGitCommand`, `readGitHead`, `ensureRuntimeMetadataIgnored`, `writeContextManifest` ([RunLifecycleService.java:425-826](backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java#L425-L826))

Все три класса используют существующий `ProcessExecutionPort` — наружных изменений не требуется.

### 3.2 `application/execution/artifact/`
- `ArtifactMaterializer` ← `materializeDeclaredArtifacts`, `renderArtifactContent`, `validateNodeOutputs`, `snapshotMutations`, `snapshotGlobProducedArtifacts`, `recordArtifactVersion` (унифицировать с `GateDecisionService.recordArtifactVersion:669` и `RuntimeStepTxService.recordArtifactVersion:1048`)

### 3.3 `application/execution/gate/`
- `HumanInputValidator` ← `resolveHumanInputEditableArtifacts` (RunStepService:1501 + GateDecisionService:339, ОДИН-В-ОДИН), `validateHumanInputOutputs` (GateDecisionService:308), `validateSubmittedArtifact`, `isFileEmptyOrBlank`, record `HumanInputEditableArtifact` (дублируется в обоих файлах)
- `GatePayloadBuilder` ← `buildGatePayload` ([RunStepService.java:658-727](backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunStepService.java#L658-L727)), `appendGitSummaryPayload`, `resolveReworkDiscardAvailability`, `resolveGateContextArtifacts`, `resolveHumanInputOutputArtifacts`, `createHumanInputOutputFiles`, `firstAllowedRole`

### 3.4 `application/execution/ai/`
- `StepSummaryParser` ← `extractStepSummary*` ([RunStepService.java:2287-2378](backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunStepService.java#L2287-L2378)), `parseAndValidateStepSummary`, `resolveAiReworkDecision`, `isAiReworkRequested`, `extractFirstAction`, `resolveStepSummaryPath`, record `AiReworkDecision`

### Verification
- Каждый новый сервис покрыть unit-тестом (без `@SpringBootTest` где можно — pure helpers)
- Регресс: `./gradlew test` зелёный, особенно `RunStepServiceTest`, `GateDecisionServiceTest`, `RunLifecycleServiceTest`
- Снэпшот-тесты прогнать с `-Druntime.snapshot.update=false` — не должно быть расхождений

**Ожидание:** RunStepService падает с 2419 → ~700 LOC; GateDecisionService 978 → ~350 LOC; RunLifecycleService 1084 → ~500 LOC.

---

## Этап 4 — Расщепление оркестраторов (высокий риск)

После этапа 3 топ-классы уже сильно похудели. На этом этапе раскалываем то, что осталось, по оси «один сервис — одна ответственность».

### 4.1 RunStepService — перенести логику в существующие node-executors

`AiNodeExecutor` и `CommandNodeExecutor` **уже существуют** в `adapters/plugin/executor/` как тонкие делегаторы в `RunStepService`. Задача — развернуть делегирование: перенести логику из `RunStepService` в сами классы, а `RunStepService` больше не трогать из executors.

- **`AiNodeExecutor`** ← перенести из `RunStepService`: `executeAiNode` (283–510), `selectAgentSession` (1271), `resolveCodingAgentStrategy` (638), `resolveAiRetryPolicy` (256), `scheduleAutoRetryIfEligible` (188), `countConsecutiveRetryableFailures` (240), `canResumePreviousSession` (2389), `loadWorkflowProgress` (2256), records `AgentSessionSelection`/`RetryPolicy`
- **`CommandNodeExecutor`** ← перенести: `executeCommandNode` (512), `resolveCommandArgs` (903), `executeCommand` (922), `runProcess` (962), record `CommandResult`

> `AiNodeExecutor` и `CommandNodeExecutor` живут в `adapters/plugin/executor/` (там уже находятся). Новые классы не создаём — только наполняем логикой. Регистрация в `NodeExecutionRouter` уже настроена.

После: `RunStepService` остаётся только `processRunStep` / `executeCurrentNode` / `processCurrentNode` / `applyTransition` / `failRun` / `skipOrOpenGate` / `completeTerminalNode` — ~250 LOC чистого оркестратора.

### 4.2 Расщепить `RuntimeStepTxService` по агрегатам
36 `@Transactional` методов разделить на 5 классов в `application/execution/tx/`:
- `RunTxService` — Run lifecycle (createRun:56, markRunStarted:126, cancelRun:151, applyTransition:622, completeRun:652, failRun:1019, giveUpRun:957, reset*:908/933)
- `NodeExecutionTxService` — NodeExecution (createNodeExecution:187, mark*:212/226/268/297, assignAgentSession:524)
- `GateTxService` — Gate (openGate:318, mark*:364, submitGateInput:391, approveGate:406, requestRework:438, stage/consume*:482-598)
- `PublishTxService` — Publish (markRunWaitingPublish:691, markPublish*:743-880, resetPublishForRetry:987)
- `AuditTxService` — `appendAudit`, `appendAuditInternal`, `logAuditEvent`, `recordArtifactVersion`

Внедряются в `RunStepService` / `RunLifecycleService` / `GateDecisionService` / `RunPublishService` точечно — каждый сервис видит только нужные tx-агрегаты.

### 4.3 RunLifecycleService — извлечь validators/resolvers
В `application/execution/run/`:
- `CreateRunCommandValidator` ← `validateCreateRunCommand` ([RunLifecycleService.java:723](backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java#L723))
- `RunPublishConfigResolver` ← `resolvePublishMode`, `resolvePrCommitStrategy`, `validatePublishModeAvailability`, `resolveWorkBranch`, `resolveRunCodingAgent`, `normalizeBranch`, `redactRepoUrl` (889–966)
- `RunRecoveryRunner` ← `recoverActiveRuns` (285) + `runTickSafely` (299), либо интегрировать в существующий `RuntimeRecoveryInitializer`

### 4.4 PublicationService — расщепить по тематикам
- `application/publication/yaml/CatalogYamlSerializer` ← `writeSkillFiles` (765), `writeRuleFiles` (834), `writeFlowFiles` (866), `toYamlString`/`toYamlInstant`/`toYamlLowerName`/`toYamlInlineList` (899–933)
- `adapters/publication/git/GitCli` (новый outbound) ← `runGit`/`runGitWithOutput` (1152/1156), `syncMirror` (1071), `checkoutOrCreateBranch` (1081), `configureGitIdentity` (1089), `pushBranch` (1096), `resolvePublishRepoPath`/`resolveRuntimeMirrorPath`/`resolveCatalogRepoPath` (1058–1066, дубль в `PublicationPrPollService:338`), `isHttpRepoUrl`/`encodeBasicAuth`. **Также убирает дубль из `PublicationPrPollService`.**
- `adapters/publication/scm/ScmClient` (новый outbound port; impl `GitHubScmClient`, `GiteaScmClient`) ← `createPullRequest` (935), `parseRepoCoordinates` (981), `normalizeScmProvider`/`normalizeScmApiBaseUrl` (1127/1138, дубли в PrPollService:280/291 и SettingsService:763/774). Удаляет `HttpClient`-инлайн.
  > ⚠️ **Поведенческая дивергенция**: `PublicationService.normalizeScmProvider` кидает исключение на неизвестный провайдер; `PublicationPrPollService.normalizeScmProvider` молча возвращает GitHub по умолчанию. Аналогично `normalizeScmApiBaseUrl` — разная строгость валидации. При слиянии в `ScmClient` выбрать каноничное поведение (рекомендуется вариант из `PublicationService` — строгий) и проверить тестами.
- `PublicationLifecycleService` ← approve/reject/retry × 3 (PubSvc 145–401)
- `CatalogPublishExecutor` ← `runPublishJob*` + `publish*` (425–727); параметризовать через strategy по типу артефакта
- `application/settings/CatalogGitSettingsLoader` ← `loadCatalogGitSettings` (1014), `valueOrDefault` (1042) — убрать дубль из `PublicationPrPollService:302`

После: `PublicationService` сжимается до request-orchestration слоя ~250 LOC.

### 4.5 SettingsService — расщепить по доменам ключей
В `application/settings/`:
- `RuntimeSettingsService` — `runtime.*` keys (методы 161–270, 327–425, getRuntimeSettings:426/updateRuntimeSettings:514)
- `CatalogSettingsService` — `catalog.*` keys (277–298, updateCatalogSettings:626)
- `AgentSettingsRegistry` — per-agent методы 173–243 + key-builders 883–903 + defaults 913–953 (`defaultAgentLaunchCommand`, `defaultAgentInitCommand`, `loadClasspathResource`)
- `SettingsNormalizer` — нормализаторы 745–940
- `LegacySettingsMigrator` — `migrateLegacyGitPasswordToScmToken` (793), вызов на старте

Существующие callers видят фасад `SettingsService` (delegates) на время миграции, потом фасад убирается.

### 4.6 BenchmarkService — расщепить по use-cases
В `application/benchmark/`:
- `BenchmarkCaseService` — `createCase` (×2), `deleteCase` (×2), `listCases`
- `BenchmarkRunService` — `startRun` (×2), `rerun` (×2), `getBenchmarkRun`, `listRunsByCase`, `listAllRuns`
- `BenchmarkVerdictService` — `submitVerdict` (×2), `checkAndTransitionToWaitingComparison`, `recomputeDiffs`, `applyDiffs`, `approveRunGate`
- `BenchmarkFlowAssembler` — `buildFlow` (635) — синтетический FlowModel
- `BenchmarkArtifactResolver` — `resolveArtifact*`, `resolveSkillByReference`, `resolveRuleByReference`, `resolveEffectiveCodingAgent`

### Verification (этап 4)
- Каждый PR этапа 4 — отдельно тестируется и мерджится; не сливать в один большой коммит
- Полный регресс: `./gradlew test`
- Snapshot-тесты runtime — `./gradlew test -Druntime.snapshot.update=false`, никаких расхождений
- Smoke-тест в Postgres-режиме: `docker compose -f deploy/compose.dev.yaml up -d && SPRING_PROFILES_ACTIVE=postgres ./gradlew bootRun`, прогнать создание flow → run → gate-approve → publish-request от руки или через REST
- ArchUnit `ArchitectureTest` — не нарушать слоёвые правила (`adapters.publication.*` не должно жить в `application/`)

---

## Принципы исполнения

1. **Каждый этап — отдельный PR**, низкорисковые этапы 1–2 — желательно за один спринт.
2. **Без новых абстракций «впрок»**: `AbstractCatalogService<T>` не вводим, пока не доказана польза. Композиция (delegated services) предпочтительнее наследования.
3. **Тесты не переписываем** на этапах 1–3 — extract должен быть поведенчески прозрачен.
4. **DI-зависимости считаем на каждом шаге**: после 4.5 ни один класс не должен иметь >8 зависимостей.
5. **Пакеты — по фиче, не по типу**: `execution/git/`, `execution/artifact/`, `execution/gate/`, не `execution/util/everything/`.
6. **Исходники держим на CLAUDE.md-конвенциях**: `record`-DTO внутри классов где уместно, исключения из `ru.hgd.sdlc.common.*`.

## Метрики успеха

| Класс | До | Цель |
|---|---|---|
| RunStepService | 2419 | ≤ 300 |
| RuntimeStepTxService | 1208 | расщеплён, каждый ≤ 350 |
| RunLifecycleService | 1084 | ≤ 350 |
| PublicationService | 1209 | ≤ 300 |
| SettingsService | 1016 | расщеплён, каждый ≤ 350 |
| GateDecisionService | 978 | ≤ 350 |
| BenchmarkService | 828 | расщеплён, каждый ≤ 300 |
| Skill/Rule/FlowService | 858/666/745 | ≤ 400 каждый |

Никаких новых файлов >500 LOC не создавать.
