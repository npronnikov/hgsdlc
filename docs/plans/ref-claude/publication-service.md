# PublicationService — план рефакторинга

Файл: `backend/src/main/java/ru/hgd/sdlc/application/publication/PublicationService.java`  
Текущий размер: **1209 LOC**, 6+ зависимостей  
Целевой: **~280 LOC** (use-case фасад + делегирование в стратегии) + 5 новых классов

## Зависимости сейчас

```
PublicationRepository, SkillRepository, RuleRepository,
WorkflowRepository, SettingsRepository (системные настройки),
SkillPackageService
```

## Зависимости фасада после рефакторинга

```
PublicationRepository, SkillRepository, RuleRepository,
WorkflowRepository, Map<String, PublicationStrategy> strategies,
PublicationPipeline, SettingsService
```

---

## Проблема дублирования с PublicationPrPollService

`PublicationPrPollService` (372 LOC) содержит свои копии:
- `normalizeScmProvider` :280, `normalizeScmApiBaseUrl` :291 → переедут в `SettingsNormalizer`
- `runGit` :344, `truncate` :360, `resolveCatalogRepoPath` :338 → переедут в `CatalogGitClient`
- `fetchPrState` :129 → переедет в `ScmApiClient`

После фазы 1 оба сервиса используют общие `CatalogGitClient` и `ScmApiClient`.

---

## Что остаётся в PublicationService (~280 LOC)

**Публичные методы — request lifecycle:**
- `upsertSkillRequest(skillVersion, requestedBy)` :76
- `upsertRuleRequest(ruleVersion, requestedBy)` :99
- `upsertFlowRequest(flowVersion, requestedBy)` :122
- `approveSkillPublication(...)` :145 — делегирует `strategies.get("skill").approve(...)`
- `rejectSkillPublication(...)` :182
- `retrySkillPublication(...)` :213
- `approveRulePublication(...)` :233
- `rejectRulePublication(...)` :269
- `retryRulePublication(...)` :299
- `approveFlowPublication(...)` :318
- `rejectFlowPublication(...)` :354
- `retryFlowPublication(...)` :384
- `listRequests(scope)` :403
- `listJobs(scope)` :412
- `jobsByRequest(requestId)` :421

**Приватные (остаются):**
- `requireApprover(userId, scope)` :1183
- `isTeamScope(scope)` :1051

Оценочный размер: **~280 LOC**

---

## Выносится: 5 новых классов

### 1. SkillPublicationStrategy (~200 LOC) + RulePublicationStrategy (~200 LOC) + FlowPublicationStrategy (~200 LOC)

**Интерфейс:** `application/publication/PublicationStrategy<T>` (~20 LOC)  
```java
interface PublicationStrategy {
    void runPublishJob(PublicationRequest request);
    String entityType();
}
```

**Реализует:**

| Класс | Имена-кандидаты | Содержит методы | LOC |
|---|---|---|---|
| `SkillPublicationStrategy` | `SkillPublisher` | `runPublishJob` :425, `publish` :650, `writeSkillFiles` :765 | ~200 |
| `RulePublicationStrategy` | `RulePublisher` | `runPublishRuleJob` :500, `publishRule` :689, `writeRuleFiles` :834 | ~200 |
| `FlowPublicationStrategy` | `FlowPublisher` | `runPublishFlowJob` :575, `publishFlow` :727, `writeFlowFiles` :866 | ~200 |

Зависимости каждой стратегии: `PublicationRepository`, соответствующий entity-репозиторий, `PublicationPipeline`, `CatalogYamlWriter`, `SettingsService`

---

### 2. PublicationPipeline (~250 LOC)

**Имена-кандидаты:** `PublicationPipeline` | `CatalogPublishPipeline` | `PublishCoordinator`  
**Ответственность:** шаги pipeline-а независимо от типа сущности (loadSettings → syncMirror → checkoutBranch → writeFiles → commit → push → createPR).

**Зависимости:** `CatalogGitClient`, `ScmApiClient`, `CatalogYamlWriter`, `SettingsService` (или `CatalogGitSettingsProvider`)

| Метод | Тип |
|---|---|
| `run(PublicationJob, ArtifactPayload)` | публичный (оркестрирует pipeline) |
| `syncAndCheckout(settings, workDir)` | приватный (делегирует `CatalogGitClient`) |
| `commitAndPush(settings, workDir, commitMessage)` | приватный |
| `createPrIfNeeded(settings, result)` | приватный (делегирует `ScmApiClient`) |

Оценочный размер: **~250 LOC**

---

### 3. CatalogGitClient (~180 LOC)

**Имена-кандидаты:** `CatalogGitClient` | `PublicationGitCli` | расширить `CatalogGitService`  
**Ответственность:** git-CLI для catalog-repo (mirror sync + branch + commit + push), включая HTTP basic auth.

**Место:** `application/publication/CatalogGitClient.java`  
Примечание: `CatalogGitService` уже существует в `application/settings/` и содержит `syncMirror`, `runCommand`, `truncate`. Либо расширить его, либо создать новый класс в `publication/`. Рекомендуется **новый класс** в `publication/` (независимость доменов), при этом `CatalogGitService` и `CatalogGitClient` используют общий `TextUtil.truncate`.

**Зависимости:** прямой `ProcessBuilder` (без `ProcessExecutionPort` — catalog-repo вне execution-домена)

| Метод (src line) | Переезжает как |
|---|---|
| `syncMirror(repoUrl, mirrorDir, auth)` :1071 | публичный |
| `checkoutOrCreateBranch(workDir, branch)` :1081 | публичный |
| `configureGitIdentity(workDir, name, email)` :1089 | публичный |
| `pushBranch(workDir, branch, repoUrl, auth)` :1096 | публичный |
| `runGit(workDir, args)` :1152 | приватный |
| `runGitWithOutput(workDir, args)` :1156 | приватный |
| `isHttpRepoUrl(url)` :1109 | приватный |
| `encodeBasicAuth(user, token)` :1122 | приватный |
| `resolvePublishRepoPath(runId)` :1058 | приватный |
| `resolveRuntimeMirrorPath(repoUrl)` :1062 | приватный |
| `resolveCatalogRepoPath(repoUrl)` :1066 | приватный |
| `truncate(s, max)` :1173 | удаляется → `TextUtil.truncate` |

Также поглотить из `PublicationPrPollService`:
- `runGit` :344, `resolveCatalogRepoPath` :338, `truncate` :360

Оценочный размер: **~180 LOC**

---

### 4. ScmApiClient (~150 LOC)

**Имена-кандидаты:** `ScmApiClient` | `ScmHttpClient` | `RepoHostingClient`  
**Ответственность:** HTTP-вызовы к GitHub/Gitea API — создание и опрос PR.

**Место:** `application/publication/ScmApiClient.java`

**Зависимости:** `HttpClient`, `ObjectMapper`, `SettingsNormalizer` (Phase 1.15)

| Метод | Из какого файла (line) | Тип |
|---|---|---|
| `createPullRequest(settings, branch, title, body)` | PublicationService :935 | публичный |
| `fetchPrState(prUrl, settings)` | PublicationPrPollService :129 | публичный |
| `parseRepoCoordinates(repoUrl)` | PublicationService :981 | приватный |
| `parsePrUrl(prUrl)` | PublicationPrPollService :253 | приватный |
| `normalizeScmProvider(s)` | PublicationService :1127 | удаляется → `SettingsNormalizer` |
| `normalizeScmApiBaseUrl(s)` | PublicationService :1138 | удаляется → `SettingsNormalizer` |
| records `PrResult`, `RepoCoordinates` | PublicationService :1206/:1204 | переезжают |

Оценочный размер: **~150 LOC**

---

### 5. CatalogYamlWriter (~180 LOC)

**Имена-кандидаты:** `CatalogYamlWriter` | `CatalogYamlSerializer` | `PublicationYamlWriter`  
**Ответственность:** YAML-сериализация Skill/Rule/Flow в файлы catalog-repo.

**Место:** `application/publication/CatalogYamlWriter.java`

**Зависимости:** нет Spring зависимостей (pure utility); статические методы либо `@Component` без полей.

| Метод (src line) | Переезжает как |
|---|---|
| `writeSkillFiles(workDir, skill)` :765 (вызовы toYaml*) | публичный |
| `writeRuleFiles(workDir, rule)` :834 | публичный |
| `writeFlowFiles(workDir, flow)` :866 | публичный |
| `toYamlString(value)` :899 | приватный |
| `toYamlInstant(instant)` :906 | приватный |
| `toYamlLowerName(name)` :913 | приватный |
| `toYamlInlineList(list)` :920 | приватный |

Оценочный размер: **~180 LOC**

---

## Phase 0 методы (удаляются из PublicationService)

| Метод | Заменяется |
|---|---|
| `normalizeScmProvider(s)` :1127 | `SettingsNormalizer.normalizeScmProvider(s)` |
| `normalizeScmApiBaseUrl(s)` :1138 | `SettingsNormalizer.normalizeScmApiBaseUrl(s)` |
| `truncate(s, max)` :1173 | `TextUtil.truncate(s, max, "")` |
| `loadCatalogGitSettings()` :1014 + record `CatalogGitSettings` | заменяется на вызов `SettingsService` или `CatalogGitSettingsProvider` |

---

## Миграционный чеклист

- [ ] Phase 0 выполнен (TextUtil, SettingsNormalizer убраны из PublicationService)
- [ ] Phase 1.15 SettingsNormalizer создан (3 дубля normalizeScm*)
- [ ] Phase 1.14 CatalogYamlWriter создан (writeSkillFiles/writeRuleFiles/writeFlowFiles вынесены)
- [ ] Phase 1.12 CatalogGitClient создан, PublicationService и PrPollService используют его
- [ ] Phase 1.13 ScmApiClient создан, PublicationService и PrPollService используют его
- [x] Phase 2.5 PublicationPipeline + 3 стратегии созданы, PublicationService делегирует
- [x] `wc -l PublicationService.java` < 320
- [x] `wc -l PublicationPrPollService.java` — уменьшился за счёт CatalogGitClient + ScmApiClient
- [x] `./gradlew test` — зелёные
