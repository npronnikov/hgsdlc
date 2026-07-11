# Multirepo Runtime Container Layout Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Rework HG SDLC runtime so each run workspace is a container with one or more git repositories as child folders, while existing flows continue to work without adding repository access fields to the flow model.

**Architecture:** `runRoot` becomes the runtime/agent container and repository folders are explicit children: `runRoot/main`, `runRoot/backend`, `runRoot/frontend`, `runRoot/analytics`. Flow nodes do not declare `write_repos`, `context_repos`, or repository permissions. Project-scope paths are resolved by a new workspace path resolver: in multirepo workspaces `backend/src/App.java` means repo `backend`, path `src/App.java`; old unprefixed paths like `src/App.java` resolve to the primary repo for compatibility.

**Tech Stack:** Java 21, Spring Boot, JPA/Hibernate, Liquibase SQL changelogs, JUnit 5/Mockito/Testcontainers, React/Vite frontend.

---

## Краткое Резюме

Делаем единый multirepo-capable runtime layout без флага "старое/новое" и без новых flow-полей для контекстности репозиториев. Репозитории становятся обычными папками workspace, flow продолжает описывать ожидаемые файлы через `scope: project`, а новый resolver понимает, к какому repository относится путь. Главный риск - текущий код считает `projectRoot` единственным git root; поэтому миграция вводит `RunWorkspaceRepositoryService` и `ProjectWorkspacePathResolver`, а затем переводит git review, artifacts validation, editor, checkpoint и publish на repo-aware операции.

## Пересмотренные Архитектурные Решения

- **Флага layout version не добавляем.** Runtime постепенно переводится на единый container layout. Совместимость текущих flow достигается не флагом, а правилами path resolution.
- **Flow не знает про "context repo" и "write repo".** Не добавляем `write_repos`, `context_repos`, `target_repo` или подобные поля. Состав репозиториев - свойство Project/Run workspace, не workflow.
- **Project-scope path становится workspace-relative.** В multirepo workspace `scope: project, path: backend/src/A.java` указывает на repo `backend`. Старый `path: src/A.java` резолвится в primary repo.
- **Glob paths в multirepo должны быть явными.** Для `scope: project` glob вроде `backend/src/**/*.java` валиден. Ambiguous glob `**/*.java` в multirepo запрещается или явно резолвится только в primary по compatibility policy; рекомендуемый вариант - запрещать валидацией runtime.
- **Git lifecycle всегда per-repo.** `git -C runRoot/backend ...`, `git -C runRoot/frontend ...`. В корне контейнера нет `.git`.
- **Agent CWD всегда run container.** Агент видит все выбранные repo как sibling folders и может менять связанные backend/frontend файлы за один AI invocation.
- **Validation идет через paths, а не через repo permissions.** Если flow ждет `produced_artifacts: backend/openapi.yaml`, runtime проверяет файл в `runRoot/backend/openapi.yaml`.
- **Diff/API возвращают два пути.** `path` остается repo-relative для git, `workspace_path` показывает путь от `runRoot`, например `backend/src/App.java`.
- **Текущие flow работают.** Их `scope: project, path: src/...` автоматически относится к primary repo. Для новых multirepo flow лучше писать явные prefixes: `backend/src/...`, `frontend/src/...`, `analytics/...`.

## Целевой Layout

Даже single-repo run использует container shape:

```text
{workspaceRoot}/{runId}/
  .hgsdlc/          runtime logs, prompts, artifacts
  AGENTS.md         platform rules for agent
  .codex/           or .claude/
  main/             primary git repository from projects.repo_url
    .git/
    src/
```

Multirepo run:

```text
{workspaceRoot}/{runId}/
  .hgsdlc/
  AGENTS.md
  .codex/
  main/             primary repo
    .git/
  analytics/        linked repo
    .git/
  backend/          linked repo
    .git/
  frontend/         linked repo
    .git/
```

## Path Semantics

### Run Scope

Unchanged:

```yaml
produced_artifacts:
  - scope: run
    path: report.md
```

Resolved under:

```text
runRoot/.hgsdlc/nodes/{node}/attempt-{n}/report.md
```

### Project Scope, Current Flow Compatibility

Existing flow:

```yaml
expected_mutations:
  - scope: project
    path: src/main/java/App.java
```

Resolved as:

```text
repoSlug = main
repoRelativePath = src/main/java/App.java
absolutePath = runRoot/main/src/main/java/App.java
workspacePath = main/src/main/java/App.java
```

### Project Scope, New Multirepo Flow

New flow:

```yaml
expected_mutations:
  - scope: project
    path: backend/src/main/java/ApiController.java
  - scope: project
    path: frontend/src/pages/Dashboard.jsx

produced_artifacts:
  - scope: project
    path: analytics/output/funnel.json
```

Resolved as:

```text
backend/src/main/java/ApiController.java
  repoSlug = backend
  repoRelativePath = src/main/java/ApiController.java
  absolutePath = runRoot/backend/src/main/java/ApiController.java

frontend/src/pages/Dashboard.jsx
  repoSlug = frontend
  repoRelativePath = src/pages/Dashboard.jsx
  absolutePath = runRoot/frontend/src/pages/Dashboard.jsx

analytics/output/funnel.json
  repoSlug = analytics
  repoRelativePath = output/funnel.json
  absolutePath = runRoot/analytics/output/funnel.json
```

## New Core Value Objects

```java
public record RunRepositoryWorkspace(
        String slug,
        String label,
        Path root,
        String repoUrl,
        String targetBranch,
        String workBranch,
        String baseHeadSha,
        boolean primary
) {}
```

```java
public record ProjectWorkspacePathResolution(
        String originalPath,
        String workspacePath,
        String repoSlug,
        Path repoRoot,
        String repoRelativePath,
        Path absolutePath,
        boolean explicitRepoPrefix,
        boolean glob
) {}
```

Slug rules:

- Primary repo slug is `main`.
- Extra repo slug must match `[A-Za-z0-9][A-Za-z0-9._-]{0,63}`.
- Reserved slugs: `.`, `..`, `.git`, `.hgsdlc`, `.codex`, `.claude`, `main`.
- Extra repo folder name equals slug.

---

# File Responsibility Map

## Database / Domain

- `backend/src/main/resources/db/changelog/075-multirepo-runtime.sql` - new project linked repos and run repository snapshots. No `workspace_layout_version`.
- `backend/src/main/resources/db/changelog/db.changelog-master.yaml` - include changelog 075.
- `backend/src/main/java/ru/hgd/sdlc/domain/project/ProjectRepositoryRef.java` - linked repository configured on a project.
- `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunRepositoryEntity.java` - per-run repository snapshot and publish status.

## Persistence Ports / Adapters

- `backend/src/main/java/ru/hgd/sdlc/application/project/port/out/ProjectRepositoryRefRepository.java` - project repo catalog port.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/RunRepositoryRepository.java` - run repo snapshot port.
- `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/project/ProjectRepositoryRefJpaRepository.java`
- `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/project/ProjectRepositoryRefRepositoryImpl.java`
- `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunRepositoryJpaRepository.java`
- `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunRepositoryRepositoryImpl.java`

## Runtime Workspace

- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspacePaths.java` - run root, run scope root, agent CWD, primary repo root.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunRepositoryWorkspace.java` - repo workspace value object.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunRepositoryWorkspaceService.java` - resolves all repositories for a run.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ProjectWorkspacePathResolution.java` - path resolution value object.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ProjectWorkspacePathResolver.java` - maps `scope: project` paths to repo roots and repo-relative paths.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java` - clone primary and selected linked repos as children of run container.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/WorkBranchService.java` - clone/checkout a specific repo root.

## Flow / Prompt / Execution

- `backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/FlowValidator.java` - keep flow schema unchanged; only syntax validation remains.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/AgentPromptBuilder.java` - include repository manifest and project path convention.
- `backend/src/main/resources/runtime/prompt-template.md` - add `{repositories_section}` token.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java` - materialize agent scaffolding under `runRoot`.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java` - agent CWD = run root.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionService.java` - command CWD = run root.

## Artifact And Mutation Validation

- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ArtifactPathResolver.java` - use `ProjectWorkspacePathResolver` for project scope.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ArtifactMaterializer.java` - materialize project-scope artifacts into resolved repo path.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ProducedArtifactPaths.java` - report workspace paths.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/StrictChangedGlobValidationStrategy.java` - validate multirepo project globs.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/NodeExecutionSupportService.java` - snapshots expected mutations through workspace path resolver.

## Git Review / Gate / Editor

- `backend/src/main/java/ru/hgd/sdlc/application/execution/result/GitChangeEntry.java` - add `repoSlug`, `repoLabel`, `workspacePath`.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/result/GateDiffResult.java` - add `repoSlug`, `workspacePath`.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/result/RunFileDiffResult.java` - add `repoSlug`, `workspacePath`.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/result/RunFileContentResult.java` - add `repoSlug`, `workspacePath`.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/result/RunCodeTreeResult.java` - add repo root metadata.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunGitReviewCore.java` - iterate repos and build repo-aware diffs.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/GitReviewService.java`
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCodeViewService.java`
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCodeEditService.java`
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/GatePayloadBuilder.java`
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`

## Checkpoint / Rework / Publish

- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CheckpointService.java` - checkpoint each repo.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RevisitWorkspaceService.java` - restore each repo.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/GateApproveCommitService.java` - handoff commits per repo.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunBranchSyncService.java` - commit/push/reset/clean per repo.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java` - publish changed repos, skip clean repos.

## Project / Launch API

- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectController.java` - CRUD for linked repositories.
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectRestMapper.java`
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java` - optional `repository_slugs` on run create.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunCommand.java` - selected repo slugs.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java` - create run repository snapshots.

## Frontend

- `frontend/src/components/code/gateCodeDataSource.js` - pass `repo_slug` or `workspace_path` in diff/raw requests.
- `frontend/src/components/code/runCodeDataSource.js`
- `frontend/src/components/code/ChangedFilesList.jsx` - group changes by repo.
- `frontend/src/components/code/CodeFileTree.jsx` - show repo roots.
- `frontend/src/components/code/CodeChangesWorkbench.jsx` - selected item has `{repo_slug, path, workspace_path}`.
- `frontend/src/components/run/RunCodeEditor.jsx`
- `frontend/src/pages/ProjectSettings.jsx` - manage linked repositories.
- `frontend/src/pages/RunLaunch.jsx` / `ProductPipelineMvp.jsx` - select linked repos if needed.

---

# Phase 0 - Characterization And Compatibility Baseline

## Task 0.1: Characterize Current Flow Path Semantics (medium)

**Цель:** До рефактора зафиксировать, что текущие flow используют `scope: project` относительно одного repo root, и эти flow должны продолжить работать после переноса primary в `main/`.

**Files:**

- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunWorkspaceBootstrapTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/service/RunCodeViewServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunGitReviewCoreTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/ExpectedMutationsGlobValidationTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/GlobProducedArtifactSnapshotTest.java`

**Steps:**

- [ ] Add a characterization test for current project-scope plain path.

```java
@Test
void projectScopePlainPathCurrentlyResolvesInsideProjectRoot() {
    RunEntity run = existingSingleRepoRun();

    Path resolved = runWorkspacePaths.resolvePath(run, "project", "src/App.java");

    assertEquals(runWorkspacePaths.resolveProjectRoot(run).resolve("src/App.java"), resolved);
}
```

- [ ] Add a characterization test for current project-scope glob.

```java
@Test
void projectScopeGlobCurrentlyUsesProjectRootAsBase() {
    Path base = runWorkspacePaths.resolveGlobBase(run, execution, "project");

    assertEquals(runWorkspacePaths.resolveProjectRoot(run), base);
}
```

- [ ] Add a characterization test that git changes are currently repo-relative.

```java
@Test
void gitChangesUseRepositoryRelativePath() {
    write(projectRoot.resolve("src/App.java"), "changed");

    List<GitChangeEntry> changes = core.listGitChanges(run);

    assertTrue(changes.stream().anyMatch(c -> c.path().equals("src/App.java")));
}
```

**Check:**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.ExpectedMutationsGlobValidationTest" --tests "ru.hgd.sdlc.runtime.GlobProducedArtifactSnapshotTest" --tests "ru.hgd.sdlc.application.execution.service.RunGitReviewCoreTest"
```

**Commit:**

```bash
git add backend/src/test/java/ru/hgd/sdlc/runtime/application/RunWorkspaceBootstrapTest.java backend/src/test/java/ru/hgd/sdlc/runtime/application/service/RunCodeViewServiceTest.java backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunGitReviewCoreTest.java backend/src/test/java/ru/hgd/sdlc/runtime/ExpectedMutationsGlobValidationTest.java backend/src/test/java/ru/hgd/sdlc/runtime/GlobProducedArtifactSnapshotTest.java
git commit -m "test(runtime): characterize project path semantics"
```

---

# Phase 1 - Database And Domain Foundation

## Task 1.1: Add Linked Repository And Run Repository Schema (high)

**Цель:** Добавить catalog links and per-run snapshots без layout flag и без read/write ролей.

**Files:**

- Create: `backend/src/main/resources/db/changelog/075-multirepo-runtime.sql`
- Modify: `backend/src/main/resources/db/changelog/db.changelog-master.yaml`

**Schema:**

```sql
CREATE TABLE project_repositories (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    slug VARCHAR(64) NOT NULL,
    label VARCHAR(255) NOT NULL,
    repo_url VARCHAR(512) NOT NULL,
    default_branch VARCHAR(255) NOT NULL,
    sort_order INT NOT NULL DEFAULT 0,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    resource_version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_project_repositories_project_slug UNIQUE (project_id, slug),
    CONSTRAINT chk_project_repositories_slug CHECK (slug ~ '^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$')
);

CREATE INDEX idx_project_repositories_project_id
    ON project_repositories(project_id);

CREATE TABLE run_repositories (
    id UUID PRIMARY KEY,
    run_id UUID NOT NULL REFERENCES runs(id) ON DELETE CASCADE,
    slug VARCHAR(64) NOT NULL,
    label VARCHAR(255) NOT NULL,
    repo_url VARCHAR(512) NOT NULL,
    target_branch VARCHAR(255) NOT NULL,
    work_branch VARCHAR(255) NOT NULL,
    base_head_sha VARCHAR(64),
    primary_repo BOOLEAN NOT NULL DEFAULT FALSE,
    checkout_status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    checkout_error TEXT,
    publish_commit_sha VARCHAR(64),
    push_status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    pr_status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    publish_status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    publish_error_step VARCHAR(64),
    publish_error TEXT,
    pr_url VARCHAR(1024),
    pr_number INT,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    resource_version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_run_repositories_run_slug UNIQUE (run_id, slug),
    CONSTRAINT chk_run_repositories_slug CHECK (slug ~ '^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$')
);

CREATE INDEX idx_run_repositories_run_id
    ON run_repositories(run_id);

CREATE UNIQUE INDEX uq_run_repositories_one_primary
    ON run_repositories(run_id)
    WHERE primary_repo = TRUE;
```

**Master changelog include:**

```yaml
- include:
    file: db/changelog/075-multirepo-runtime.sql
```

**Important decisions:**

- No `workspace_layout_version`.
- No `role`, `access_mode`, `READ_ONLY`, `WRITABLE`, `CONTEXT`.
- Primary repo is represented in `run_repositories` as slug `main`, `primary_repo=true`.
- Existing publish fields on `runs` remain for compatibility and mirror primary/aggregate publish status.

**Check:**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RuntimeLifecycleMigrationTest"
```

**Commit:**

```bash
git add backend/src/main/resources/db/changelog/075-multirepo-runtime.sql backend/src/main/resources/db/changelog/db.changelog-master.yaml
git commit -m "feat(runtime): add repository workspace schema"
```

## Task 1.2: Add Domain Entities Without Layout Enum (medium)

**Цель:** Представить new tables в домене без `RunWorkspaceLayoutVersion`.

**Files:**

- Create: `backend/src/main/java/ru/hgd/sdlc/domain/project/ProjectRepositoryRef.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunRepositoryEntity.java`

**ProjectRepositoryRef skeleton:**

```java
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "project_repositories")
public class ProjectRepositoryRef {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(nullable = false, length = 64)
    private String slug;

    @Column(nullable = false, length = 255)
    private String label;

    @Column(name = "repo_url", nullable = false, length = 512)
    private String repoUrl;

    @Column(name = "default_branch", nullable = false, length = 255)
    private String defaultBranch;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "resource_version", nullable = false)
    private long resourceVersion;
}
```

**RunRepositoryEntity skeleton:**

```java
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "run_repositories")
public class RunRepositoryEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "run_id", nullable = false)
    private UUID runId;

    @Column(nullable = false, length = 64)
    private String slug;

    @Column(nullable = false, length = 255)
    private String label;

    @Column(name = "repo_url", nullable = false, length = 512)
    private String repoUrl;

    @Column(name = "target_branch", nullable = false, length = 255)
    private String targetBranch;

    @Column(name = "work_branch", nullable = false, length = 255)
    private String workBranch;

    @Column(name = "base_head_sha", length = 64)
    private String baseHeadSha;

    @Column(name = "primary_repo", nullable = false)
    private boolean primaryRepo;

    @Enumerated(EnumType.STRING)
    @Column(name = "publish_status", nullable = false, length = 32)
    @Builder.Default
    private RunPublishStatus publishStatus = RunPublishStatus.PENDING;

    @Enumerated(EnumType.STRING)
    @Column(name = "push_status", nullable = false, length = 32)
    @Builder.Default
    private RunPublishStatus pushStatus = RunPublishStatus.PENDING;

    @Enumerated(EnumType.STRING)
    @Column(name = "pr_status", nullable = false, length = 32)
    @Builder.Default
    private RunPublishStatus prStatus = RunPublishStatus.PENDING;

    @Column(name = "publish_commit_sha", length = 64)
    private String publishCommitSha;

    @Column(name = "publish_error_step", length = 64)
    private String publishErrorStep;

    @Column(name = "publish_error", columnDefinition = "TEXT")
    private String publishError;

    @Column(name = "pr_url", length = 1024)
    private String prUrl;

    @Column(name = "pr_number")
    private Integer prNumber;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "resource_version", nullable = false)
    private long resourceVersion;
}
```

**Check:**

```bash
cd backend && ./gradlew compileJava
```

**Commit:**

```bash
git add backend/src/main/java/ru/hgd/sdlc/domain/project/ProjectRepositoryRef.java backend/src/main/java/ru/hgd/sdlc/domain/execution/RunRepositoryEntity.java
git commit -m "feat(runtime): model repository workspaces"
```

## Task 1.3: Add Persistence Ports And Adapters (medium)

**Цель:** Сервисы должны читать linked repos and run repo snapshots.

**Files:**

- Create: `backend/src/main/java/ru/hgd/sdlc/application/project/port/out/ProjectRepositoryRefRepository.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/RunRepositoryRepository.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/project/ProjectRepositoryRefJpaRepository.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/project/ProjectRepositoryRefRepositoryImpl.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunRepositoryJpaRepository.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunRepositoryRepositoryImpl.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/runtime/RunRepositoryTest.java`

**RunRepositoryRepository port:**

```java
public interface RunRepositoryRepository {
    List<RunRepositoryEntity> findByRunIdOrderByPrimaryRepoDescSlugAsc(UUID runId);
    Optional<RunRepositoryEntity> findByRunIdAndSlug(UUID runId, String slug);
    Optional<RunRepositoryEntity> findPrimaryByRunId(UUID runId);
    RunRepositoryEntity save(RunRepositoryEntity entity);
    List<RunRepositoryEntity> saveAll(List<RunRepositoryEntity> entities);
}
```

**ProjectRepositoryRefRepository port:**

```java
public interface ProjectRepositoryRefRepository {
    List<ProjectRepositoryRef> findByProjectIdOrderBySortOrderAscSlugAsc(UUID projectId);
    Optional<ProjectRepositoryRef> findByProjectIdAndSlug(UUID projectId, String slug);
    ProjectRepositoryRef save(ProjectRepositoryRef ref);
    void deleteByProjectIdAndSlug(UUID projectId, String slug);
}
```

**Test cases:**

- Save/list project refs ordered by `sort_order`, then slug.
- Save/list run repos with primary first.
- Unique `(run_id, slug)` is enforced.
- Unique primary per run is enforced.

**Check:**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RunRepositoryTest"
```

**Commit:**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/project/port/out/ProjectRepositoryRefRepository.java backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/RunRepositoryRepository.java backend/src/main/java/ru/hgd/sdlc/adapters/persistence/project backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution backend/src/test/java/ru/hgd/sdlc/runtime/RunRepositoryTest.java
git commit -m "feat(runtime): persist repository workspace snapshots"
```

---

# Phase 2 - Project Links And Run Repository Snapshot

## Task 2.1: Add Project Linked Repository API (medium)

**Цель:** В настройках проекта можно добавить ссылки на repos: analytics/backend/frontend.

**Files:**

- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectRestMapper.java`
- Create/Modify: `backend/src/main/java/ru/hgd/sdlc/application/project/ProjectRepositoryRefService.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/adapters/rest/project/ProjectControllerTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/project/ProjectServiceTest.java`

**REST contract:**

```http
GET /api/projects/{projectId}/repositories
POST /api/projects/{projectId}/repositories
PUT /api/projects/{projectId}/repositories/{slug}
DELETE /api/projects/{projectId}/repositories/{slug}
```

**Request:**

```json
{
  "slug": "analytics",
  "label": "Analytics",
  "repo_url": "git@github.com:org/analytics.git",
  "default_branch": "main",
  "sort_order": 10
}
```

**Validation rules:**

```java
private static final Pattern REPO_SLUG = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");
private static final Set<String> RESERVED = Set.of(".", "..", ".git", ".hgsdlc", ".codex", ".claude", "main");
```

Reject blank slug, reserved slug, invalid pattern, blank repo URL, blank default branch, duplicate slug.

**Check:**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.adapters.rest.project.ProjectControllerTest" --tests "ru.hgd.sdlc.application.project.ProjectServiceTest"
```

**Commit:**

```bash
git add backend/src/main/java/ru/hgd/sdlc/adapters/rest/project backend/src/main/java/ru/hgd/sdlc/application/project backend/src/test/java/ru/hgd/sdlc/adapters/rest/project/ProjectControllerTest.java backend/src/test/java/ru/hgd/sdlc/application/project/ProjectServiceTest.java
git commit -m "feat(project): manage linked repositories"
```

## Task 2.2: Snapshot Repositories On Run Creation Without Layout Flag (high)

**Цель:** Каждый run получает `run_repositories`: primary `main` плюс selected linked repos. `workspace_layout` в API не нужен.

**Files:**

- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunCommand.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CreateRunValidator.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/execution/support/CreateRunValidatorTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java`

**API request addition:**

```java
public record RunCreateRequest(
        @JsonProperty("project_id") UUID projectId,
        ...
        @JsonProperty("repository_slugs") List<String> repositorySlugs
) {}
```

**Behavior:**

- Primary repo is always included as slug `main`.
- If `repository_slugs` is omitted or empty, run includes only primary repo.
- If `repository_slugs` is present, all listed slugs must exist in `project_repositories`.
- No `workspace_layout` request field.
- No `workspace_layout_version` stored on `runs`.

**Run snapshot creation:**

```java
RunRepositoryEntity primary = RunRepositoryEntity.builder()
        .id(UUID.randomUUID())
        .runId(run.getId())
        .slug("main")
        .label(project.getName())
        .repoUrl(project.getRepoUrl())
        .targetBranch(run.getTargetBranch())
        .workBranch(run.getWorkBranch())
        .primaryRepo(true)
        .createdAt(now)
        .updatedAt(now)
        .build();
```

Extra repos:

```java
RunRepositoryEntity extra = RunRepositoryEntity.builder()
        .id(UUID.randomUUID())
        .runId(run.getId())
        .slug(ref.getSlug())
        .label(ref.getLabel())
        .repoUrl(ref.getRepoUrl())
        .targetBranch(ref.getDefaultBranch())
        .workBranch(run.getWorkBranch())
        .primaryRepo(false)
        .createdAt(now)
        .updatedAt(now)
        .build();
```

**Check:**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.support.CreateRunValidatorTest" --tests "ru.hgd.sdlc.runtime.RuntimeControllerTest"
```

**Commit:**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunCommand.java backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/CreateRunValidator.java backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java backend/src/test/java/ru/hgd/sdlc/application/execution/support/CreateRunValidatorTest.java backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java
git commit -m "feat(runtime): snapshot run repositories"
```

---

# Phase 3 - Workspace And Project Path Resolution

## Task 3.1: Move Runtime Paths To Container + Primary Repo (high)

**Цель:** `runRoot` becomes container, primary repository root becomes `runRoot/main`.

**Files:**

- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspacePaths.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunRepositoryWorkspace.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunRepositoryWorkspaceService.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunRepositoryWorkspaceServiceTest.java`

**RunWorkspacePaths changes:**

```java
public Path resolveRunWorkspaceRoot(RunEntity run) {
    ...
}

public Path resolveRunScopeRoot(Path runWorkspaceRoot) {
    return runWorkspaceRoot.resolve(".hgsdlc").toAbsolutePath().normalize();
}

public Path resolvePrimaryRepositoryRoot(RunEntity run) {
    return resolveRunWorkspaceRoot(run).resolve("main").toAbsolutePath().normalize();
}

public Path resolveRepositoryRoot(RunEntity run, String slug) {
    return resolveRunWorkspaceRoot(run).resolve(slug).toAbsolutePath().normalize();
}

public Path resolveAgentWorkingDirectory(RunEntity run) {
    return resolveRunWorkspaceRoot(run);
}

/**
 * Compatibility: existing callers asking for projectRoot get primary repo root.
 */
public Path resolveProjectRoot(RunEntity run) {
    return resolvePrimaryRepositoryRoot(run);
}

public Path resolveProjectScopeRoot(Path runWorkspaceRoot) {
    return runWorkspaceRoot.resolve("main").toAbsolutePath().normalize();
}
```

**RunRepositoryWorkspaceService behavior:**

- Load `run_repositories`.
- If missing for an old DB row during transition, synthesize primary repo from `Project`.
- Return primary first, then extras by slug.

**Test cases:**

- `resolveRunWorkspaceRoot(run)` is container.
- `resolveRunScopeRoot(runRoot)` is `runRoot/.hgsdlc`.
- `resolveProjectRoot(run)` is `runRoot/main`.
- `resolveRepositoryRoot(run, "backend")` is `runRoot/backend`.
- Agent CWD is `runRoot`.

**Check:**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunRepositoryWorkspaceServiceTest"
```

**Commit:**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspacePaths.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunRepositoryWorkspace.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunRepositoryWorkspaceService.java backend/src/test/java/ru/hgd/sdlc/runtime/application/RunRepositoryWorkspaceServiceTest.java
git commit -m "feat(runtime): resolve repository workspace roots"
```

## Task 3.2: Add ProjectWorkspacePathResolver (high)

**Цель:** Correctly resolve `scope: project` paths into a repository and a repo-relative path.

**Files:**

- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ProjectWorkspacePathResolution.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ProjectWorkspacePathResolver.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspacePaths.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/runtime/application/ProjectWorkspacePathResolverTest.java`

**Resolver API:**

```java
public ProjectWorkspacePathResolution resolveProjectPath(RunEntity run, String rawPath) {
    return resolveProjectPath(run, rawPath, ProjectPathKind.PLAIN);
}

public ProjectWorkspacePathResolution resolveProjectGlob(RunEntity run, String rawPath) {
    return resolveProjectPath(run, rawPath, ProjectPathKind.GLOB);
}
```

**Resolution rules:**

1. Reject null/blank.
2. Reject absolute path.
3. Normalize separators to `/`.
4. Reject `..` escape.
5. Split first segment.
6. If first segment is known repo slug:
   - `repoSlug = firstSegment`
   - `repoRelativePath = remainingPath`
   - `explicitRepoPrefix = true`
7. If first segment is not a known repo slug:
   - `repoSlug = main`
   - `repoRelativePath = originalPath`
   - `explicitRepoPrefix = false`
8. For glob paths in runs with more than one repo:
   - if no explicit repo prefix, throw `PATH_POLICY_VIOLATION`;
   - message: `Multirepo project glob must start with repository slug: **/*.java`.

**Skeleton:**

```java
public ProjectWorkspacePathResolution resolveProjectPath(
        RunEntity run,
        String rawPath,
        ProjectPathKind kind
) {
    String normalized = normalize(rawPath);
    List<RunRepositoryWorkspace> repos = repositoryWorkspaceService.resolveRepositories(run);
    Map<String, RunRepositoryWorkspace> bySlug = repos.stream()
            .collect(Collectors.toMap(RunRepositoryWorkspace::slug, Function.identity()));

    String first = firstSegment(normalized);
    boolean explicit = bySlug.containsKey(first);

    if (kind == ProjectPathKind.GLOB && repos.size() > 1 && !explicit) {
        throw new RunStepService.NodeFailureException(
                "PATH_POLICY_VIOLATION",
                "Multirepo project glob must start with repository slug: " + rawPath,
                false
        );
    }

    RunRepositoryWorkspace repo = explicit
            ? bySlug.get(first)
            : repositoryWorkspaceService.resolvePrimary(run);
    String repoRelativePath = explicit ? removeFirstSegment(normalized) : normalized;
    Path absolute = repo.root().resolve(repoRelativePath).normalize();
    if (!absolute.startsWith(repo.root())) {
        throw new RunStepService.NodeFailureException("PATH_POLICY_VIOLATION", "Path escapes repository root: " + rawPath, false);
    }
    return new ProjectWorkspacePathResolution(
            rawPath,
            explicit ? normalized : repo.slug() + "/" + normalized,
            repo.slug(),
            repo.root(),
            repoRelativePath,
            absolute,
            explicit,
            kind == ProjectPathKind.GLOB
    );
}
```

**Test cases:**

- `src/App.java` -> `main`, `src/App.java`.
- `backend/src/App.java` -> `backend`, `src/App.java`.
- `backend/../frontend/a.txt` rejected.
- `unknown/path.txt` -> `main`, `unknown/path.txt`.
- `backend/src/**/*.java` -> backend glob.
- `**/*.java` with only primary repo -> main.
- `**/*.java` with multiple repos -> `PATH_POLICY_VIOLATION`.

**Check:**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.ProjectWorkspacePathResolverTest"
```

**Commit:**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/ProjectWorkspacePathResolution.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/ProjectWorkspacePathResolver.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspacePaths.java backend/src/test/java/ru/hgd/sdlc/runtime/application/ProjectWorkspacePathResolverTest.java
git commit -m "feat(runtime): resolve project paths across repositories"
```

## Task 3.3: Bootstrap Container Repositories (high)

**Цель:** Clone primary into `main/`, linked repos into `{slug}/`, and materialize runtime files outside git repos.

**Files:**

- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/WorkBranchService.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunWorkspaceBootstrapTest.java`

**WorkBranchService core method:**

```java
public CommandResult runGitCheckout(RunEntity run, RunRepositoryWorkspace repo) {
    return runGitCheckout(run, repo.root(), repo.repoUrl(), repo.targetBranch(), repo.workBranch());
}
```

**Bootstrap behavior:**

```java
Path runRoot = runWorkspacePaths.resolveRunWorkspaceRoot(run);
workspacePort.createDirectories(runWorkspacePaths.resolveRunScopeRoot(runRoot));

for (RunRepositoryWorkspace repo : repositoryWorkspaceService.resolveRepositories(run)) {
    CommandResult checkout = workBranchService.runGitCheckout(run, repo);
    String baseHeadSha = workBranchService.readGitHead(run, repo.root());
    runRepositoryTxService.markCheckoutCompleted(run.getId(), repo.slug(), baseHeadSha);
}

materializeProjectRules(run, project, runRoot);
materializeAgentSettingsJson(run, runRoot);
```

**Remove/avoid old hacks:**

- Do not put `.hgsdlc` inside any repo.
- Do not patch repo `.gitignore` for runtime metadata.
- Do not use `:(top,exclude).hgsdlc/**` for new per-repo commits.

**Test cases:**

```java
@Test
void bootstrapClonesPrimaryIntoMainAndExtrasAsSiblings() {
    bootstrap.ensureWorkspace(run, project);

    Path runRoot = paths.resolveRunWorkspaceRoot(run);
    assertFalse(Files.exists(runRoot.resolve(".git")));
    assertTrue(Files.exists(runRoot.resolve(".hgsdlc")));
    assertTrue(Files.exists(runRoot.resolve("main/.git")));
    assertTrue(Files.exists(runRoot.resolve("backend/.git")));
    assertTrue(Files.exists(runRoot.resolve("frontend/.git")));
}
```

```java
@Test
void bootstrapMaterializesAgentRulesAtContainerRoot() {
    bootstrap.ensureWorkspace(run, project);

    Path runRoot = paths.resolveRunWorkspaceRoot(run);
    assertTrue(Files.exists(runRoot.resolve("AGENTS.md")));
    assertFalse(Files.exists(runRoot.resolve("main/AGENTS.md")));
}
```

**Check:**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunWorkspaceBootstrapTest"
```

**Commit:**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/WorkBranchService.java backend/src/test/java/ru/hgd/sdlc/runtime/application/RunWorkspaceBootstrapTest.java
git commit -m "feat(runtime): bootstrap repository container workspaces"
```

---

# Phase 4 - Artifact And Mutation Validation

## Task 4.1: Route `scope: project` Through ProjectWorkspacePathResolver (high)

**Цель:** Produced artifacts, expected mutations and materialized project files must resolve to correct repo folders.

**Files:**

- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ArtifactPathResolver.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ArtifactMaterializer.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ProducedArtifactPaths.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/NodeExecutionSupportService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/StrictChangedGlobValidationStrategy.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/ExpectedMutationsGlobValidationTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/GlobProducedArtifactSnapshotTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/GlobArtifactRefDbResolutionTest.java`

**Expected mutation snapshot behavior:**

```java
ProjectWorkspacePathResolution resolved = projectWorkspacePathResolver.resolveProjectPath(run, requirement.getPath());
Path absolute = resolved.absolutePath();
String workspacePath = resolved.workspacePath();
```

**Produced artifact behavior:**

```yaml
produced_artifacts:
  - scope: project
    path: analytics/output/report.json
```

Runtime checks:

```text
exists(runRoot/analytics/output/report.json)
artifact workspace path = analytics/output/report.json
repo_slug = analytics
repo_relative_path = output/report.json
```

**Glob mutation behavior:**

Valid:

```yaml
expected_mutations:
  - scope: project
    path: backend/src/**/*.java
```

Invalid for multi-repo run:

```yaml
expected_mutations:
  - scope: project
    path: "**/*.java"
```

Error:

```text
PATH_POLICY_VIOLATION: Multirepo project glob must start with repository slug: **/*.java
```

**Compatibility behavior:**

Existing plain path:

```yaml
expected_mutations:
  - scope: project
    path: src/main/java/App.java
```

Resolves to:

```text
main/src/main/java/App.java
```

**Check:**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.ExpectedMutationsGlobValidationTest" --tests "ru.hgd.sdlc.runtime.GlobProducedArtifactSnapshotTest" --tests "ru.hgd.sdlc.runtime.GlobArtifactRefDbResolutionTest"
```

**Commit:**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/ArtifactPathResolver.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/ArtifactMaterializer.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/ProducedArtifactPaths.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/NodeExecutionSupportService.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/StrictChangedGlobValidationStrategy.java backend/src/test/java/ru/hgd/sdlc/runtime/ExpectedMutationsGlobValidationTest.java backend/src/test/java/ru/hgd/sdlc/runtime/GlobProducedArtifactSnapshotTest.java backend/src/test/java/ru/hgd/sdlc/runtime/GlobArtifactRefDbResolutionTest.java
git commit -m "feat(runtime): validate project artifacts across repositories"
```

---

# Phase 5 - Prompt And Node Execution

## Task 5.1: Add Repository Manifest To Prompt Without Access Semantics (medium)

**Цель:** Агенту надо объяснить структуру workspace, но не надо навязывать flow-level permissions.

**Files:**

- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/AgentPromptBuilder.java`
- Modify: `backend/src/main/resources/runtime/prompt-template.md`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/AgentPromptBuilderTest.java`

**Prompt section:**

```markdown
## Repositories

Your working directory is the run container.
The following git repositories are available as child directories:

- main -> ./main (primary)
- analytics -> ./analytics
- backend -> ./backend
- frontend -> ./frontend

Project-scope paths in flow artifacts and expected mutations are workspace-relative:
- backend/src/App.java means ./backend/src/App.java
- frontend/src/App.jsx means ./frontend/src/App.jsx
- old unprefixed paths such as src/App.java refer to the primary repository ./main/src/App.java

Do not modify .hgsdlc or agent runtime folders.
HG SDLC handles git commits, pushes and pull requests after the run.
```

**No prompt content:**

- Do not mention `write_repos`.
- Do not mention `context_repos`.
- Do not say a repo is read-only unless the system later has a real permission model.

**Check:**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.AgentPromptBuilderTest"
```

**Commit:**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/AgentPromptBuilder.java backend/src/main/resources/runtime/prompt-template.md backend/src/test/java/ru/hgd/sdlc/runtime/application/AgentPromptBuilderTest.java
git commit -m "feat(runtime): describe repository workspace in prompts"
```

## Task 5.2: Run AI And Command Nodes From Container Root (high)

**Цель:** A single AI or command node can edit `backend/` and `frontend/` in one invocation because CWD is `runRoot`.

**Files:**

- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionService.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/CodexCodingAgentStrategyTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/ClaudeCodingAgentStrategyTest.java`

**MaterializationRequest change:**

```java
public record MaterializationRequest(
        RunEntity run,
        FlowModel flowModel,
        NodeModel node,
        NodeExecutionEntity execution,
        List<Map<String, Object>> resolvedContext,
        Path projectRoot,
        Path workingRoot,
        Path nodeExecutionRoot,
        List<AgentPromptBuilder.WorkflowProgressEntry> workflowProgress,
        AgentSessionCommandMode sessionCommandMode,
        String sessionId,
        String model
) {}
```

**Runtime behavior:**

```java
Path projectRoot = runWorkspacePaths.resolveProjectRoot(run);      // runRoot/main
Path workingRoot = runWorkspacePaths.resolveAgentWorkingDirectory(run); // runRoot

materializeWorkspaceSettings(run, workingRoot);

agentInvocationContext = strategy.materializeWorkspace(new CodingAgentPort.MaterializationRequest(
        run,
        flowModel,
        node,
        execution,
        resolvedContext,
        projectRoot,
        workingRoot,
        runWorkspacePaths.resolveNodeExecutionRoot(run, execution),
        workflowProgress,
        agentSessionSelection.commandMode(),
        agentSessionSelection.sessionId(),
        node.getModel()
));
```

**CodingAgentPort behavior:**

```java
Path root = request.workingRoot().resolve("." + codingAgent());
Path promptPath = request.nodeExecutionRoot().resolve("prompt.md");
return new AgentInvocationContext(
        request.workingRoot(),
        command,
        promptPath,
        skillsRoot,
        stdoutPath,
        stderrPath,
        promptPackage
);
```

**Test cases:**

- Agent invocation working dir is `runRoot`.
- Agent files are under `runRoot/.codex` or `runRoot/.claude`.
- Project root placeholder still resolves to `runRoot/main` if command templates use `{{PROJECT_ROOT}}`.
- Command node can write `backend/file.txt` and `frontend/file.txt` in one command.

**Check:**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.AiNodeExecutionServiceTest" --tests "ru.hgd.sdlc.application.execution.service.CommandNodeExecutionServiceTest" --tests "ru.hgd.sdlc.adapters.plugin.agent.CodexCodingAgentStrategyTest" --tests "ru.hgd.sdlc.adapters.plugin.agent.ClaudeCodingAgentStrategyTest"
```

**Commit:**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionService.java backend/src/test/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionServiceTest.java backend/src/test/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionServiceTest.java backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/CodexCodingAgentStrategyTest.java backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/ClaudeCodingAgentStrategyTest.java
git commit -m "feat(runtime): execute nodes from workspace container"
```

---

# Phase 6 - Git Review, Gate Diff, And API Paths

## Task 6.1: Add Repo Metadata And Workspace Path To Change Results (medium)

**Цель:** API must expose both git-relative path and workspace-relative path.

**Files:**

- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/GitChangeEntry.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/GateDiffResult.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/RunFileDiffResult.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/RunFileContentResult.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeApiContractTest.java`

**GitChangeEntry:**

```java
public record GitChangeEntry(
        String repoSlug,
        String repoLabel,
        String path,
        String workspacePath,
        String status,
        int added,
        int removed,
        boolean binary,
        boolean produced
) {}
```

**REST response:**

```java
public record GitChangeResponse(
        @JsonProperty("repo_slug") String repoSlug,
        @JsonProperty("repo_label") String repoLabel,
        @JsonProperty("path") String path,
        @JsonProperty("workspace_path") String workspacePath,
        @JsonProperty("status") String status,
        @JsonProperty("added") int added,
        @JsonProperty("removed") int removed,
        @JsonProperty("is_binary") boolean binary,
        @JsonProperty("produced") boolean produced
) {}
```

Example:

```json
{
  "repo_slug": "backend",
  "repo_label": "Backend",
  "path": "src/main/java/Api.java",
  "workspace_path": "backend/src/main/java/Api.java",
  "status": "modified"
}
```

**Compatibility:** For primary repo change, `workspace_path` is `main/src/...`, while old clients can keep using `path`.

**Check:**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RuntimeApiContractTest"
```

**Commit:**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/result backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeApiContractTest.java
git commit -m "feat(runtime): expose repository paths in review API"
```

## Task 6.2: Make RunGitReviewCore Iterate Repositories (high)

**Цель:** list changes and build diffs per repo.

**Files:**

- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunGitReviewCore.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/GitReviewService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/GatePayloadBuilder.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunGitReviewCoreTest.java`

**Core method shape:**

```java
private CommandResult runGitQuery(RunEntity run, RunRepositoryWorkspace repo, List<String> command) {
    return gitCommandRunner.runGitCommand(run.getId(), command, repo.root(), stdoutPath, stderrPath);
}
```

**List changes:**

```java
public List<GitChangeEntry> listGitChanges(RunEntity run) {
    List<GitChangeEntry> result = new ArrayList<>();
    for (RunRepositoryWorkspace repo : repositoryWorkspaceService.resolveRepositories(run)) {
        result.addAll(listGitChanges(run, repo));
    }
    return result;
}
```

**Diff request options:**

Support both forms:

```http
GET /api/gates/{gateId}/diff?repo_slug=backend&path=src/App.java
GET /api/gates/{gateId}/diff?workspace_path=backend/src/App.java
```

If both are present, `repo_slug + path` wins. If neither repo slug nor workspace path contains known repo prefix, resolve to primary.

**Test cases:**

- Changes in `backend` and `frontend` appear with correct repo metadata.
- Same `src/App.java` in two repos can be diffed separately.
- `workspace_path=frontend/src/App.jsx` resolves to frontend.
- `path=src/App.java` without repo resolves to main.

**Check:**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.RunGitReviewCoreTest"
```

**Commit:**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunGitReviewCore.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/GitReviewService.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/GatePayloadBuilder.java backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunGitReviewCoreTest.java
git commit -m "feat(runtime): review repository changes"
```

---

# Phase 7 - Run Code Editor API

## Task 7.1: Make Tree/File/Diff/Save Workspace-Path Aware (high)

**Цель:** Code editor can browse repo roots and edit files in any repo.

**Files:**

- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCodeViewService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCodeEditService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/RunCodeTreeResult.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/RunTreeNode.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/service/RunCodeViewServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RunCodeEditorEndpointTest.java`

**API options:**

```http
GET /api/runs/{runId}/tree
GET /api/runs/{runId}/tree?repo_slug=backend&path=src
GET /api/runs/{runId}/file?workspace_path=frontend/src/App.jsx
GET /api/runs/{runId}/diff?repo_slug=backend&path=src/main/java/App.java
PUT /api/runs/{runId}/file?workspace_path=frontend/src/App.jsx
```

**Root tree response:**

```json
{
  "workspace_ready": true,
  "path": "",
  "nodes": [
    {"name": "main", "kind": "repo", "repo_slug": "main", "workspace_path": "main", "expandable": true},
    {"name": "backend", "kind": "repo", "repo_slug": "backend", "workspace_path": "backend", "expandable": true},
    {"name": "frontend", "kind": "repo", "repo_slug": "frontend", "workspace_path": "frontend", "expandable": true}
  ]
}
```

**Save behavior:**

- `workspace_path=frontend/src/App.jsx` writes to `runRoot/frontend/src/App.jsx`.
- `path=src/App.java` without repo writes to primary `runRoot/main/src/App.java`.
- Reject escape paths after repo resolution.

**Check:**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.service.RunCodeViewServiceTest" --tests "ru.hgd.sdlc.runtime.RunCodeEditorEndpointTest"
```

**Commit:**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCodeViewService.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCodeEditService.java backend/src/main/java/ru/hgd/sdlc/application/execution/result backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java backend/src/test/java/ru/hgd/sdlc/runtime/application/service/RunCodeViewServiceTest.java backend/src/test/java/ru/hgd/sdlc/runtime/RunCodeEditorEndpointTest.java
git commit -m "feat(runtime): edit files by workspace path"
```

---

# Phase 8 - Checkpoint, Revisit, Handoff

## Task 8.1: Checkpoint Every Repository (high)

**Цель:** Retry/rework can restore all repos, not only primary.

**Files:**

- Modify: `backend/src/main/resources/db/changelog/075-multirepo-runtime.sql` if still in same PR, otherwise add `076-node-repo-checkpoints.sql`.
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/NodeExecutionEntity.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CheckpointService.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/CheckpointServiceQuarantineTest.java`

**Schema addition:**

```sql
ALTER TABLE node_executions
    ADD COLUMN pre_attempt_repo_refs_json TEXT;
```

**JSON shape:**

```json
{
  "main": {
    "checkpoint_ref": "refs/hgdlc/checkpoints/{runId}/{nodeId}/main/base",
    "checkpoint_sha": "abc"
  },
  "backend": {
    "checkpoint_ref": "refs/hgdlc/checkpoints/{runId}/{nodeId}/backend/base",
    "checkpoint_sha": "def"
  }
}
```

**Checkpoint behavior:**

- Iterate `RunRepositoryWorkspaceService.resolveRepositories(run)`.
- Create checkpoint ref in each repo.
- Existing `preAttemptSha` stores primary repo SHA for compatibility.
- `preAttemptRepoRefsJson` stores all repo refs.

**Check:**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.CheckpointServiceQuarantineTest"
```

**Commit:**

```bash
git add backend/src/main/resources/db/changelog backend/src/main/java/ru/hgd/sdlc/domain/execution/NodeExecutionEntity.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/CheckpointService.java backend/src/test/java/ru/hgd/sdlc/runtime/application/CheckpointServiceQuarantineTest.java
git commit -m "feat(runtime): checkpoint all run repositories"
```

## Task 8.2: Restore Every Repository On Revisit/Rework (high)

**Цель:** Rework restores the full workspace state.

**Files:**

- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RevisitWorkspaceService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/ReworkKeepProducedArtifactsTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunStepServiceTest.java`

**Restore command per repo:**

```bash
git -C {repoRoot} reset --hard {checkpointSha}
git -C {repoRoot} clean -fd
git -C {repoRoot} checkout {workBranch}
```

**Important:** No `.hgsdlc` exclusion is needed because `.hgsdlc` is outside all repos.

**Check:**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.ReworkKeepProducedArtifactsTest" --tests "ru.hgd.sdlc.runtime.application.RunStepServiceTest"
```

**Commit:**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/RevisitWorkspaceService.java backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java backend/src/test/java/ru/hgd/sdlc/runtime/ReworkKeepProducedArtifactsTest.java backend/src/test/java/ru/hgd/sdlc/runtime/application/RunStepServiceTest.java
git commit -m "feat(runtime): restore repository checkpoints"
```

---

# Phase 9 - Per-Repo Publish

## Task 9.1: Refactor Branch Sync To Repository Operations (high)

**Цель:** Branch sync API accepts a repository workspace.

**Files:**

- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunBranchSyncService.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunBranchSyncServiceTest.java`

**New methods:**

```java
public void ensureOnWorkBranch(RunEntity run, RunRepositoryWorkspace repo)
public void configureLocalGitIdentity(RunEntity run, RunRepositoryWorkspace repo)
public Optional<String> createSnapshotCommitIfNeeded(RunEntity run, RunRepositoryWorkspace repo, String message)
public void pushWorkBranch(RunEntity run, RunRepositoryWorkspace repo, String remoteName)
public String resolveHead(RunEntity run, RunRepositoryWorkspace repo)
public void resetHard(RunEntity run, RunRepositoryWorkspace repo, String commitSha)
public void clean(RunEntity run, RunRepositoryWorkspace repo)
public boolean isClean(RunEntity run, RunRepositoryWorkspace repo)
```

**Compatibility wrappers:**

```java
public void ensureOnWorkBranch(RunEntity run) {
    ensureOnWorkBranch(run, repositoryWorkspaceService.resolvePrimary(run));
}
```

**Commit command:**

```bash
git -C {repoRoot} add -A -- .
git -C {repoRoot} commit -m "{message}"
```

No `.hgsdlc` exclusion.

**Check:**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunBranchSyncServiceTest"
```

**Commit:**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunBranchSyncService.java backend/src/test/java/ru/hgd/sdlc/runtime/application/RunBranchSyncServiceTest.java
git commit -m "refactor(runtime): sync branches per repository"
```

## Task 9.2: Publish Changed Repositories (high)

**Цель:** Publish commits/pushes/opens PRs for every dirty repo and skips clean repos.

**Files:**

- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/RunRepositoryRepository.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunPublishServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/execution/PublishPipelineTxServiceTest.java`

**Algorithm:**

```java
for (RunRepositoryWorkspace repo : repositoryWorkspaceService.resolveRepositories(run)) {
    if (branchSyncService.isClean(run, repo)) {
        runRepositoryTxService.markPublishSkipped(run.getId(), repo.slug());
        continue;
    }
    branchSyncService.configureLocalGitIdentity(run, repo);
    String commitSha = branchSyncService.createSnapshotCommitIfNeeded(run, repo, message)
            .orElse(branchSyncService.resolveHead(run, repo));
    branchSyncService.pushWorkBranch(run, repo, remoteName);
    PrResult pr = createPrIfNeeded(run, repo, commitSha);
    runRepositoryTxService.markPublishSucceeded(run.getId(), repo.slug(), commitSha, pr);
}
mirrorPrimaryStatusToRunsTable(run);
aggregateRunPublishStatus(run);
```

**PR template variables:**

```text
${repo.slug}
${repo.label}
${repo.target_branch}
${repo.work_branch}
```

**Check:**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunPublishServiceTest" --tests "ru.hgd.sdlc.application.execution.PublishPipelineTxServiceTest"
```

**Commit:**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/RunRepositoryRepository.java backend/src/test/java/ru/hgd/sdlc/runtime/application/RunPublishServiceTest.java backend/src/test/java/ru/hgd/sdlc/application/execution/PublishPipelineTxServiceTest.java
git commit -m "feat(runtime): publish changed repositories"
```

---

# Phase 10 - Frontend Multirepo UX

## Task 10.1: Make Code Workbench Workspace-Path Aware (medium)

**Цель:** UI keeps repo slug and workspace path separately from repo-relative path.

**Files:**

- Modify: `frontend/src/components/code/gateCodeDataSource.js`
- Modify: `frontend/src/components/code/runCodeDataSource.js`
- Modify: `frontend/src/components/code/useCodeWorkbench.js`
- Modify: `frontend/src/components/code/ChangedFilesList.jsx`
- Modify: `frontend/src/components/code/CodeChangesWorkbench.jsx`
- Modify: related tests.

**Change object:**

```js
{
  repo_slug: 'backend',
  repo_label: 'Backend',
  path: 'src/main/java/App.java',
  workspace_path: 'backend/src/main/java/App.java',
  status: 'modified'
}
```

**Stable key:**

```js
export function changeKey(change) {
  return change.workspace_path || `${change.repo_slug || 'main'}:${change.path || ''}`;
}
```

**Diff call:**

```js
const params = new URLSearchParams();
if (change.workspace_path) params.set('workspace_path', change.workspace_path);
else {
  params.set('repo_slug', change.repo_slug || 'main');
  params.set('path', change.path || '');
}
```

**Check:**

```bash
cd frontend && npm run build
```

**Commit:**

```bash
git add frontend/src/components/code/gateCodeDataSource.js frontend/src/components/code/runCodeDataSource.js frontend/src/components/code/useCodeWorkbench.js frontend/src/components/code/ChangedFilesList.jsx frontend/src/components/code/CodeChangesWorkbench.jsx frontend/src/components/code/*.test.*
git commit -m "ui(runtime): support workspace paths in code review"
```

## Task 10.2: Add Linked Repos To Project Settings And Run Launch (medium)

**Цель:** User can configure linked repos and choose which ones to include in run.

**Files:**

- Modify: `frontend/src/pages/ProjectSettings.jsx`
- Modify: `frontend/src/pages/RunLaunch.jsx`
- Modify: `frontend/src/pages/ProductPipelineMvp.jsx`
- Modify tests next to those pages.

**Run launch payload:**

```json
{
  "repository_slugs": ["analytics", "backend", "frontend"]
}
```

No `workspace_layout`.

**Check:**

```bash
cd frontend && npm run build
```

**Commit:**

```bash
git add frontend/src/pages/ProjectSettings.jsx frontend/src/pages/RunLaunch.jsx frontend/src/pages/ProductPipelineMvp.jsx frontend/src/pages/*.test.jsx
git commit -m "ui(project): configure linked repository runs"
```

---

# Phase 11 - End-To-End Runtime Scenarios

## Task 11.1: Add Integration Test For Analytics Then Backend+Frontend (high)

**Цель:** Проверить главный сценарий: сначала analytics artifact, потом связанные backend/frontend изменения одной нодой.

**Files:**

- Create: `backend/src/test/java/ru/hgd/sdlc/runtime/MultirepoRuntimeIntegrationTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/support/RuntimeIntegrationTestBase.java` if helpers are needed.

**Flow example without repo access fields:**

```yaml
nodes:
  - id: analytics
    type: command
    command_engine: shell
    command_spec:
      command: "mkdir -p analytics/output && printf '{\"metric\":42}\n' > analytics/output/funnel.json"
    produced_artifacts:
      - scope: project
        path: analytics/output/funnel.json
    on_success:
      transition: implement

  - id: implement
    type: command
    command_engine: shell
    command_spec:
      command: "printf 'api change\n' > backend/api.txt && printf 'ui change\n' > frontend/ui.txt"
    expected_mutations:
      - scope: project
        path: backend/api.txt
      - scope: project
        path: frontend/ui.txt
    on_success:
      transition: review

  - id: review
    type: human_approval
    gate_kind: code_review
```

**Assertions:**

- `runRoot/.git` does not exist.
- `runRoot/main/.git`, `runRoot/analytics/.git`, `runRoot/backend/.git`, `runRoot/frontend/.git` exist.
- Produced artifact `analytics/output/funnel.json` is detected.
- Expected mutations in backend and frontend are detected.
- Gate changes include `repo_slug=backend` and `repo_slug=frontend`.

**Check:**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.MultirepoRuntimeIntegrationTest"
```

**Commit:**

```bash
git add backend/src/test/java/ru/hgd/sdlc/runtime/MultirepoRuntimeIntegrationTest.java backend/src/test/java/ru/hgd/sdlc/runtime/support/RuntimeIntegrationTestBase.java
git commit -m "test(runtime): cover multirepo workspace flow"
```

## Task 11.2: Add Integration Test For Ambiguous Glob Failure (medium)

**Цель:** Убедиться, что multirepo validation требует repo prefix for project globs.

**Files:**

- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/MultirepoRuntimeIntegrationTest.java`

**Flow fragment:**

```yaml
expected_mutations:
  - scope: project
    path: "**/*.java"
```

**Expected result:**

```text
PATH_POLICY_VIOLATION: Multirepo project glob must start with repository slug
```

**Check:**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.MultirepoRuntimeIntegrationTest"
```

**Commit:**

```bash
git add backend/src/test/java/ru/hgd/sdlc/runtime/MultirepoRuntimeIntegrationTest.java
git commit -m "test(runtime): reject ambiguous multirepo globs"
```

---

# Phase 12 - Documentation And Rollout

## Task 12.1: Document Multirepo Workspace Paths (low)

**Files:**

- Create: `docs/runtime/multirepo-runtime.md`
- Modify: `docs/plans/2026-07-03-multirepo-runtime-concept.md` if marking superseded.

**Content:**

```markdown
# Multirepo Runtime

## Workspace layout

## Project linked repositories

## Run repository selection

## Project-scope path rules

### Compatibility
src/App.java -> main/src/App.java

### Explicit repository paths
backend/src/App.java -> backend repo

### Glob rules
backend/src/**/*.java is valid
**/*.java is rejected when multiple repos are selected

## Gate review

## Publish
```

**Commit:**

```bash
git add docs/runtime/multirepo-runtime.md docs/plans/2026-07-03-multirepo-runtime-concept.md
git commit -m "docs(runtime): explain multirepo workspace paths"
```

## Task 12.2: Full Regression Run (medium)

**Commands:**

```bash
cd backend && ./gradlew test
cd frontend && npm run build
```

**Manual smoke:**

1. Configure project linked repos: analytics, backend, frontend.
2. Launch run with selected repository slugs.
3. Confirm workspace:

```text
runRoot/.hgsdlc
runRoot/main/.git
runRoot/analytics/.git
runRoot/backend/.git
runRoot/frontend/.git
```

4. Run flow with:

```yaml
produced_artifacts:
  - scope: project
    path: analytics/output/funnel.json

expected_mutations:
  - scope: project
    path: backend/api.txt
  - scope: project
    path: frontend/ui.txt
```

5. Confirm gate groups changes by repo.
6. Confirm publish skips clean repos and publishes dirty repos.

---

# Dependency Order

1. Phase 0: characterize current path semantics.
2. Phase 1: schema/domain/persistence.
3. Phase 2: project links and run repository snapshots.
4. Phase 3: container paths, repo workspaces, project path resolver, bootstrap.
5. Phase 4: artifact/mutation validation.
6. Phase 5: prompt and node execution from container.
7. Phase 6: git review and gate diff.
8. Phase 7: run code editor.
9. Phase 8: checkpoint/rework/handoff.
10. Phase 9: publish.
11. Phase 10: frontend UX.
12. Phase 11: end-to-end tests.
13. Phase 12: docs/regression.

---

# Risk Register

| Risk | Probability | Impact | Mitigation |
|------|-------------|--------|------------|
| Existing flows with `src/...` paths break after primary moves to `main/` | high | high | `ProjectWorkspacePathResolver` maps unprefixed plain project paths to primary repo |
| Ambiguous globs match wrong repo | high | medium | Require repo prefix for project-scope globs when run has more than one repo |
| Current code keeps using `resolveProjectRoot(run)` and misses extra repos | high | high | Migrate git review, publish, checkpoint, editor to `RunRepositoryWorkspaceService` |
| Same file path exists in multiple repos | high | medium | API carries `repo_slug`, `path`, and `workspace_path` |
| `.hgsdlc` accidentally committed | low | medium | `.hgsdlc` is outside repos in container layout |
| Existing persisted runs created before `run_repositories` table have no snapshots | medium | medium | `RunRepositoryWorkspaceService` synthesizes primary repo from `Project` when snapshots are absent |
| Frontend loses selected file due to same repo-relative path in two repos | medium | medium | UI stable key uses `workspace_path` |
| Partial publish succeeds in one repo and fails in another | medium | high | Persist per-repo publish status and aggregate run status |

---

# Critical Implementation Notes

## 1. Do Not Add Flow Repo Permission Fields

Do not add:

```yaml
write_repos:
context_repos:
target_repo:
```

Repositories are represented by workspace paths:

```yaml
path: backend/src/main/java/App.java
path: frontend/src/App.jsx
path: analytics/output/report.json
```

## 2. Keep Git Paths Repo-Relative

Internally:

```java
repoSlug = "backend"
path = "src/main/java/App.java"
workspacePath = "backend/src/main/java/App.java"
```

Never pass `backend/src/main/java/App.java` to `git -C runRoot/backend show HEAD:path`.

## 3. Compatibility Rule

For project-scope plain paths:

```text
src/App.java -> main/src/App.java
```

For project-scope globs in multirepo:

```text
backend/src/**/*.java -> ok
**/*.java -> reject
```

## 4. Agent CWD Is Container Root

```text
cwd = runRoot
```

This is what lets one AI node change backend and frontend together.

## 5. Publish Skips Clean Repos

No empty PRs for clean repositories.

---

# Final Acceptance Criteria

- [ ] No `workspace_layout_version` column or `RunWorkspaceLayoutVersion` enum exists.
- [ ] No `write_repos`, `context_repos`, or repo permission fields are added to `NodeModel`.
- [ ] Run workspace root is a container, not a git repo.
- [ ] Primary repo is cloned into `runRoot/main`.
- [ ] Linked repos are cloned into `runRoot/{slug}`.
- [ ] Agent and command nodes execute with CWD `runRoot`.
- [ ] Existing flow path `scope: project, path: src/App.java` resolves to `runRoot/main/src/App.java`.
- [ ] New flow path `scope: project, path: backend/src/App.java` resolves to `runRoot/backend/src/App.java`.
- [ ] Project-scope glob without repo prefix is rejected when multiple repos are selected.
- [ ] Produced artifacts can be validated in a specific repo via path prefix.
- [ ] Expected mutations can be validated in specific repos via path prefix.
- [ ] Gate changes include `repo_slug`, repo-relative `path`, and `workspace_path`.
- [ ] Run Code Editor can browse and edit files in each selected repo.
- [ ] Checkpoint/rework restores all repositories.
- [ ] Publish commits/pushes/creates PRs per dirty repository and skips clean repositories.
- [ ] `cd backend && ./gradlew test` passes.
- [ ] `cd frontend && npm run build` passes.
> Depends on Phase 0: `docs/superpowers/plans/2026-07-10-phase-0-single-repo-container-runtime.md`.
> Phase 0 establishes container layout with a single primary repository in `main/`.
