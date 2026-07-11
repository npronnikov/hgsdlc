# Phase 1 Multirepo Support Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add full multirepository project/run support while preserving existing single-repository flows and runtime behavior.

**Architecture:** Project repositories become first-class project configuration, and selected repositories are copied into immutable `run_repositories` snapshots at run creation. Flow source uses `alias:path` only for `multirepository=true`; run snapshots normalize those paths to real workspace paths `alias/path`, so existing runtime artifact/editor code can operate on actual folders. Git operations execute per repository but emit one audit event per operation with a `repositories` detail array.

**Tech Stack:** Java 21, Spring Boot, JPA/Hibernate, Liquibase SQL changelogs, JUnit 5/Mockito/Testcontainers, React/Vite, Ant Design.

---

## Current Code Facts To Preserve

- Phase 0 already uses container layout for new runs: `runRoot/main`, `.hgsdlc` under `runRoot`, and agent/command CWD as `runRoot`.
- `ProjectWorkspacePathResolver` currently assumes every project path belongs to primary repo `main`; do not turn it into a parser for `alias:path`. Parse and replace `alias:path` before persisting the run snapshot.
- `RunCodeViewService` and `RunCodeEditService` already resolve workspace paths from `runRoot` first. They likely need only diff/change metadata integration, not a rewrite of read/save path handling.
- `RunStateTxService.createRun` stores one `baseHeadSha` on `runs`; keep it as single-repo compatibility, but make Phase 1 truth live in `run_repositories.base_head_sha`.
- `RunGitReviewCore`, `CheckpointService`, `GateApproveCommitService`, `RunBranchSyncService`, `RunPublishService`, `RevisitWorkspaceService`, and `HumanTakeoverService` still use one `resolveProjectRoot(run)` path and must become repository-aware.

## Canonical Path Rules

- Flow source/catalog/editor for `multirepository=true`: `alias:path/inside/repo`.
- Runtime run snapshot after launch: `alias/path/inside/repo`.
- `alias` is also the checkout folder name. Do not add or expose `checkout_dir`.
- Single-repository flows keep working with `scope=project path=src/App.java`; Phase 0 normalizer turns this into `main/src/App.java`.
- Multirepo flow paths like `backend:src/**/*.java` are mandatory in source YAML. Runtime snapshot rewrites them to selected repository aliases, for example `api/src/**/*.java`.

## File Responsibility Map

### Database And Domain

- Create: `backend/src/main/resources/db/changelog/075-multirepo-repositories.sql`
  - Adds `project_repositories` and `run_repositories`.
  - Backfills `project_repositories(alias='main')` from existing `projects.repo_url/default_branch`.
- Modify: `backend/src/main/resources/db/changelog/db.changelog-master.yaml`
  - Includes changelog 075 after 074.
- Create: `backend/src/main/java/ru/hgd/sdlc/domain/project/ProjectRepositoryEntity.java`
  - Project repository config; `alias` is checkout folder.
- Create: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunRepositoryEntity.java`
  - Immutable repository snapshot for a run; includes per-repo base head and publish metadata.
- Create: `backend/src/main/java/ru/hgd/sdlc/domain/project/RepositoryAlias.java`
  - Shared alias validation and URL-to-alias derivation.

### Persistence Ports And Adapters

- Create: `backend/src/main/java/ru/hgd/sdlc/application/project/port/out/ProjectRepositoryRefRepository.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/RunRepositoryRepository.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/project/ProjectRepositoryRefJpaRepository.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/project/ProjectRepositoryRefRepositoryImpl.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunRepositoryJpaRepository.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunRepositoryRepositoryImpl.java`

### Project API

- Modify: `backend/src/main/java/ru/hgd/sdlc/application/project/ProjectService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/project/command/CreateProjectCommand.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/project/command/UpdateProjectCommand.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/project/result/ProjectResult.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/project/result/ProjectSummaryResult.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectCreateRequest.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectUpdateRequest.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectResponse.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectSummaryResponse.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectRestMapper.java`

### Flow Validation And Snapshot

- Modify: `backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/FlowValidator.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/MultirepoFlowPathService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/FlowSnapshotPathNormalizer.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunCommand.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CreateRunValidator.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`

### Runtime Repository Workspace

- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunRepositoryWorkspace.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunRepositoryWorkspaceService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ProjectWorkspacePathResolver.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/WorkBranchService.java`

### Git Lifecycle

- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunGitRepositoryOperations.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunGitReviewCore.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CheckpointService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RevisitWorkspaceService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/GateApproveCommitService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunBranchSyncService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/HumanTakeoverService.java`

### Gate And Code API

- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/GitChangeEntry.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/RepositoryChangesResult.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/GateChangesResult.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/GateDiffResult.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/RunCodeChangesResult.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/GitReviewService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCodeViewService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`

### Frontend

- Modify: `frontend/src/pages/Projects.jsx`
- Modify: `frontend/src/pages/ProjectSettings.jsx`
- Modify: `frontend/src/pages/ProductPipelineMvp.jsx`
- Modify: `frontend/src/pages/RunLaunch.jsx`
- Modify: `frontend/src/components/flow/FlowMetaPanel.jsx`
- Modify: `frontend/src/components/flow/NodeEditPanel.jsx`
- Modify: `frontend/src/utils/flowValidator.js`
- Modify: `frontend/src/components/code/gateCodeDataSource.js`
- Modify: `frontend/src/components/code/runCodeDataSource.js`
- Modify: `frontend/src/components/code/useCodeWorkbench.js`
- Modify: `frontend/src/components/code/CodeChangesWorkbench.jsx`
- Modify: `frontend/src/components/code/ChangedFilesList.jsx`
- Modify: `frontend/src/components/run/gate/useGate.js`
- Modify: `frontend/src/components/run/gate/gateUtils.js`

---

## Task 1: Schema And Entity Baseline

**Files:**
- Create: `backend/src/main/resources/db/changelog/075-multirepo-repositories.sql`
- Modify: `backend/src/main/resources/db/changelog/db.changelog-master.yaml`
- Create: `backend/src/main/java/ru/hgd/sdlc/domain/project/RepositoryAlias.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/domain/project/ProjectRepositoryEntity.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunRepositoryEntity.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeLifecycleMigrationTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/project/RepositoryAliasTest.java`

- [ ] **Step 1: Write alias validation tests**

```java
package ru.hgd.sdlc.application.project;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.project.RepositoryAlias;
import ru.hgd.sdlc.domain.shared.ValidationException;

class RepositoryAliasTest {
    @Test
    void derivesAliasFromGitUrls() {
        Assertions.assertEquals("frontend", RepositoryAlias.deriveFromUrl("https://github.com/acme/frontend.git"));
        Assertions.assertEquals("api", RepositoryAlias.deriveFromUrl("git@github.com:acme/api.git"));
    }

    @Test
    void rejectsUnsafeAliases() {
        for (String alias : java.util.List.of("", "../x", ".git", ".hgsdlc", ".codex", "a/b", "main/sub")) {
            Assertions.assertThrows(ValidationException.class, () -> RepositoryAlias.requireValid(alias));
        }
    }

    @Test
    void acceptsMainAndSimpleFolderNames() {
        Assertions.assertEquals("main", RepositoryAlias.requireValid("main"));
        Assertions.assertEquals("backend-api", RepositoryAlias.requireValid("backend-api"));
    }
}
```

- [ ] **Step 2: Implement `RepositoryAlias`**

```java
package ru.hgd.sdlc.domain.project;

import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.Locale;
import java.util.Set;

public final class RepositoryAlias {
    public static final String PRIMARY = "main";
    private static final Set<String> RESERVED = Set.of(".", "..", ".git", ".hgsdlc", ".codex", ".claude", ".qwen", ".gigacode");

    private RepositoryAlias() {
    }

    public static String requireValid(String rawAlias) {
        String alias = TextUtil.trimToNull(rawAlias);
        if (alias == null) {
            throw new ValidationException("repository alias is required");
        }
        if (!alias.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) {
            throw new ValidationException("repository alias must be a safe folder name: " + alias);
        }
        if (RESERVED.contains(alias.toLowerCase(Locale.ROOT))) {
            throw new ValidationException("repository alias is reserved: " + alias);
        }
        return alias;
    }

    public static String deriveFromUrl(String repoUrl) {
        String value = TextUtil.trimToNull(repoUrl);
        if (value == null) {
            return PRIMARY;
        }
        String normalized = value.replace('\\', '/');
        int slash = Math.max(normalized.lastIndexOf('/'), normalized.lastIndexOf(':'));
        String tail = slash >= 0 ? normalized.substring(slash + 1) : normalized;
        if (tail.endsWith(".git")) {
            tail = tail.substring(0, tail.length() - 4);
        }
        String cleaned = tail.replaceAll("[^A-Za-z0-9._-]", "-");
        String trimmed = TextUtil.trimToNull(cleaned);
        return trimmed == null ? PRIMARY : requireValid(trimmed);
    }
}
```

- [ ] **Step 3: Write migration test**

Add an assertion to `RuntimeLifecycleMigrationTest` that Liquibase creates `project_repositories` and `run_repositories` and that existing seeded projects have exactly one `main` repository.

```java
@Test
void multirepoMigrationBackfillsMainRepositoryForExistingProjects() {
    Integer count = jdbcTemplate.queryForObject(
            "select count(*) from project_repositories where alias = 'main' and primary_repo = true",
            Integer.class
    );
    Assertions.assertNotNull(count);
    Assertions.assertTrue(count > 0);
}
```

- [ ] **Step 4: Create changelog 075**

```sql
-- liquibase formatted sql

-- changeset multirepo:075-01
CREATE TABLE project_repositories (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL,
    alias VARCHAR(64) NOT NULL,
    repo_url VARCHAR(512) NOT NULL,
    default_branch VARCHAR(255) NOT NULL,
    primary_repo BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    resource_version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_project_repositories_project_alias UNIQUE (project_id, alias)
);

CREATE INDEX idx_project_repositories_project ON project_repositories(project_id);

-- changeset multirepo:075-02
INSERT INTO project_repositories (
    id, project_id, alias, repo_url, default_branch, primary_repo, created_at, updated_at, resource_version
)
SELECT gen_random_uuid(), id, 'main', repo_url, default_branch, TRUE, created_at, updated_at, 0
FROM projects
WHERE NOT EXISTS (
    SELECT 1 FROM project_repositories pr WHERE pr.project_id = projects.id AND pr.alias = 'main'
);

-- changeset multirepo:075-03
CREATE TABLE run_repositories (
    id UUID PRIMARY KEY,
    run_id UUID NOT NULL,
    project_repository_id UUID,
    alias VARCHAR(64) NOT NULL,
    repo_url VARCHAR(512) NOT NULL,
    target_branch VARCHAR(255) NOT NULL,
    work_branch VARCHAR(255) NOT NULL,
    base_head_sha VARCHAR(64),
    primary_repo BOOLEAN NOT NULL DEFAULT FALSE,
    publish_status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    push_status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    pr_status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    publish_commit_sha VARCHAR(64),
    pr_url VARCHAR(1024),
    pr_number INTEGER,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    resource_version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_run_repositories_run_alias UNIQUE (run_id, alias)
);

CREATE INDEX idx_run_repositories_run ON run_repositories(run_id);
```

- [ ] **Step 5: Create entities**

`ProjectRepositoryEntity` maps `primary_repo` with field `primaryRepo`; `RunRepositoryEntity` maps publish fields using existing `RunPublishStatus`.

- [ ] **Step 6: Run migration tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RuntimeLifecycleMigrationTest" --tests "ru.hgd.sdlc.application.project.RepositoryAliasTest"`

Expected: both tests pass.

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/resources/db/changelog/075-multirepo-repositories.sql backend/src/main/resources/db/changelog/db.changelog-master.yaml backend/src/main/java/ru/hgd/sdlc/domain/project/RepositoryAlias.java backend/src/main/java/ru/hgd/sdlc/domain/project/ProjectRepositoryEntity.java backend/src/main/java/ru/hgd/sdlc/domain/execution/RunRepositoryEntity.java backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeLifecycleMigrationTest.java backend/src/test/java/ru/hgd/sdlc/application/project/RepositoryAliasTest.java
git commit -m "feat(project): add repository schema"
```

---

## Task 2: Repository Persistence Ports

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/application/project/port/out/ProjectRepositoryRefRepository.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/RunRepositoryRepository.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/project/ProjectRepositoryRefJpaRepository.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/project/ProjectRepositoryRefRepositoryImpl.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunRepositoryJpaRepository.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunRepositoryRepositoryImpl.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/adapters/persistence/project/ProjectRepositoryRefRepositoryTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/adapters/persistence/execution/RunRepositoryRepositoryTest.java`

- [ ] **Step 1: Write repository adapter tests**

```java
@Test
void projectRepositoriesAreReturnedInPrimaryThenAliasOrder() {
    UUID projectId = UUID.randomUUID();
    saveProjectRepository(projectId, "frontend", false);
    saveProjectRepository(projectId, "main", true);

    List<ProjectRepositoryEntity> result = repository.findByProjectIdOrderByPrimaryDescAliasAsc(projectId);

    Assertions.assertEquals(List.of("main", "frontend"), result.stream().map(ProjectRepositoryEntity::getAlias).toList());
}
```

```java
@Test
void runRepositoryBaseHeadCanBeRecordedOnce() {
    RunRepositoryEntity repo = saveRunRepository("main");
    repository.recordBaseHeadSha(repo.getRunId(), "main", "abc123");
    repository.recordBaseHeadSha(repo.getRunId(), "main", "def456");

    RunRepositoryEntity loaded = repository.findByRunIdAndAlias(repo.getRunId(), "main").orElseThrow();
    Assertions.assertEquals("abc123", loaded.getBaseHeadSha());
}
```

- [ ] **Step 2: Implement ports**

```java
public interface ProjectRepositoryRefRepository {
    List<ProjectRepositoryEntity> findByProjectIdOrderByPrimaryDescAliasAsc(UUID projectId);
    Optional<ProjectRepositoryEntity> findByProjectIdAndAlias(UUID projectId, String alias);
    List<ProjectRepositoryEntity> saveAll(List<ProjectRepositoryEntity> repositories);
    void deleteByProjectIdAndAliasIn(UUID projectId, Collection<String> aliases);
}
```

```java
public interface RunRepositoryRepository {
    List<RunRepositoryEntity> findByRunIdOrderByPrimaryDescAliasAsc(UUID runId);
    Optional<RunRepositoryEntity> findByRunIdAndAlias(UUID runId, String alias);
    List<RunRepositoryEntity> saveAll(List<RunRepositoryEntity> repositories);
    void recordBaseHeadSha(UUID runId, String alias, String baseHeadSha);
    void updatePublishState(UUID runId, String alias, RunPublishStatus publishStatus, RunPublishStatus pushStatus, RunPublishStatus prStatus, String commitSha, String prUrl, Integer prNumber);
    void deleteByRunIdIn(Collection<UUID> runIds);
}
```

- [ ] **Step 3: Implement JPA repositories and adapters**

Use Spring Data method names matching the ports. `recordBaseHeadSha` must be idempotent: if `baseHeadSha` is already present, leave it unchanged.

- [ ] **Step 4: Run adapter tests**

Run: `cd backend && ./gradlew test --tests "*ProjectRepositoryRefRepositoryTest" --tests "*RunRepositoryRepositoryTest"`

Expected: tests pass.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/project/port/out/ProjectRepositoryRefRepository.java backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/RunRepositoryRepository.java backend/src/main/java/ru/hgd/sdlc/adapters/persistence/project/ProjectRepositoryRefJpaRepository.java backend/src/main/java/ru/hgd/sdlc/adapters/persistence/project/ProjectRepositoryRefRepositoryImpl.java backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunRepositoryJpaRepository.java backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunRepositoryRepositoryImpl.java backend/src/test/java/ru/hgd/sdlc/adapters/persistence/project/ProjectRepositoryRefRepositoryTest.java backend/src/test/java/ru/hgd/sdlc/adapters/persistence/execution/RunRepositoryRepositoryTest.java
git commit -m "feat(runtime): add repository snapshot persistence"
```

---

## Task 3: Project API And Service Repository Management

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/project/ProjectService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/project/command/CreateProjectCommand.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/project/command/UpdateProjectCommand.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/project/command/ProjectRepositoryCommand.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/project/result/ProjectRepositoryResult.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/project/result/ProjectResult.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/project/result/ProjectSummaryResult.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectCreateRequest.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectUpdateRequest.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectResponse.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectSummaryResponse.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectRestMapper.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/project/ProjectServiceTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/adapters/rest/project/ProjectControllerTest.java`

- [ ] **Step 1: Write service tests**

```java
@Test
void createProjectCreatesMainRepositoryWhenRepositoriesAreOmitted() {
    ProjectResult result = service.create(new CreateProjectCommand(
            "Roadmap", null, "https://example.com/roadmap.git", "main", Project.DEFAULT_TEAM_ID, List.of()
    ));

    Assertions.assertEquals(List.of("main"), result.repositories().stream().map(ProjectRepositoryResult::alias).toList());
    Assertions.assertEquals("https://example.com/roadmap.git", result.repositories().getFirst().repoUrl());
}
```

```java
@Test
void updateProjectRejectsMissingMainRepository() {
    ProjectResult project = createProject();

    ValidationException ex = Assertions.assertThrows(ValidationException.class, () -> service.update(new UpdateProjectCommand(
            project.id(), project.name(), project.description(), project.repoUrl(), project.defaultBranch(),
            project.teamId(), project.resourceVersion(),
            List.of(new ProjectRepositoryCommand("frontend", "https://example.com/frontend.git", "main"))
    )));

    Assertions.assertEquals("project repositories must include alias main", ex.getMessage());
}
```

```java
@Test
void updateProjectRejectsDuplicateRepositoryAliases() {
    ProjectResult project = createProject();

    ValidationException ex = Assertions.assertThrows(ValidationException.class, () -> service.update(new UpdateProjectCommand(
            project.id(), project.name(), project.description(), project.repoUrl(), project.defaultBranch(),
            project.teamId(), project.resourceVersion(),
            List.of(
                    new ProjectRepositoryCommand("main", "https://example.com/a.git", "main"),
                    new ProjectRepositoryCommand("main", "https://example.com/b.git", "main")
            )
    )));

    Assertions.assertEquals("duplicate repository alias: main", ex.getMessage());
}
```

- [ ] **Step 2: Extend command/result records**

`CreateProjectCommand` and `UpdateProjectCommand` receive `List<ProjectRepositoryCommand> repositories`.

```java
public record ProjectRepositoryCommand(
        String alias,
        String repoUrl,
        String defaultBranch
) {}
```

```java
public record ProjectRepositoryResult(
        UUID id,
        String alias,
        String repoUrl,
        String defaultBranch,
        boolean primary
) {}
```

- [ ] **Step 3: Implement project repository normalization**

Inside `ProjectService`, add:

```java
private List<ProjectRepositoryEntity> normalizeRepositoriesForCreate(Project project, CreateProjectCommand command, Instant now) {
    List<ProjectRepositoryCommand> requested = command.repositories();
    if (requested == null || requested.isEmpty()) {
        requested = List.of(new ProjectRepositoryCommand(
                RepositoryAlias.PRIMARY,
                command.repoUrl(),
                normalize(command.defaultBranch()) == null ? DEFAULT_BRANCH : normalize(command.defaultBranch())
        ));
    }
    return normalizeRepositoryCommands(project.getId(), requested, now);
}
```

The first or primary repository must be saved as alias `main`. Reject any payload that omits `main`. Reject delete/rename of `main`.

- [ ] **Step 4: Maintain compatibility mirror**

When saving project repositories, keep `projects.repo_url` and `projects.default_branch` equal to the `main` repository. Existing project cards and launch defaults keep working during transition.

- [ ] **Step 5: Extend REST DTOs**

Project create/update responses include:

```java
public record ProjectRepositoryRequest(
        @JsonProperty("alias") String alias,
        @JsonProperty("repo_url") String repoUrl,
        @JsonProperty("default_branch") String defaultBranch
) {}
```

```java
public record ProjectRepositoryResponse(
        @JsonProperty("id") UUID id,
        @JsonProperty("alias") String alias,
        @JsonProperty("repo_url") String repoUrl,
        @JsonProperty("default_branch") String defaultBranch,
        @JsonProperty("primary") boolean primary
) {}
```

- [ ] **Step 6: Run tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.project.ProjectServiceTest" --tests "ru.hgd.sdlc.adapters.rest.project.ProjectControllerTest"`

Expected: project repository creation/update tests pass and old project tests still pass.

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/project backend/src/main/java/ru/hgd/sdlc/adapters/rest/project backend/src/test/java/ru/hgd/sdlc/application/project/ProjectServiceTest.java backend/src/test/java/ru/hgd/sdlc/adapters/rest/project/ProjectControllerTest.java
git commit -m "feat(project): manage project repositories"
```

---

## Task 4: Flow Multirepo Path Validation

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/FlowValidator.java`
- Modify: `frontend/src/utils/flowValidator.js`
- Test: `backend/src/test/java/ru/hgd/sdlc/flow/FlowValidatorTest.java`
- Test: `frontend/src/utils/flowValidator.test.mjs`

- [ ] **Step 1: Write backend validation tests**

```java
@Test
void multirepositoryFlowRequiresAliasColonProjectPaths() {
    FlowModel flow = flow(true, List.of(
            aiNodeWithExpectedMutation("src/App.java", "project")
    ));

    List<String> errors = validator.validate(flow);

    Assertions.assertTrue(errors.contains("multirepository project path must use alias:path: src/App.java"));
}
```

```java
@Test
void singleRepositoryFlowRejectsAliasColonProjectPaths() {
    FlowModel flow = flow(false, List.of(
            aiNodeWithExpectedMutation("backend:src/App.java", "project")
    ));

    List<String> errors = validator.validate(flow);

    Assertions.assertTrue(errors.contains("single-repository project path must not use alias:path: backend:src/App.java"));
}
```

- [ ] **Step 2: Implement backend validation**

In `validateMultirepositoryProjectPaths`, inspect:

- `node.executionContext` where `scope=project`;
- `node.producedArtifacts` where `scope=project`;
- `node.expectedMutations` where `scope=project`.

Use this rule:

```java
private void validateProjectPathForMultirepoMode(boolean multirepo, String path, List<String> errors) {
    String normalized = TextUtil.trimToNull(path);
    if (normalized == null) {
        return;
    }
    int colon = normalized.indexOf(':');
    boolean hasAliasColon = colon > 0 && colon < normalized.length() - 1;
    if (multirepo && !hasAliasColon) {
        errors.add("multirepository project path must use alias:path: " + normalized);
        return;
    }
    if (!multirepo && hasAliasColon) {
        errors.add("single-repository project path must not use alias:path: " + normalized);
        return;
    }
    if (multirepo) {
        RepositoryAlias.requireValid(normalized.substring(0, colon));
        validateRelativePath(normalized.substring(colon + 1), errors);
    }
}
```

- [ ] **Step 3: Write frontend validation tests**

```js
it('requires alias:path for project paths when multirepository is enabled', () => {
  const errors = validateFlow([nodeWithMutation('src/App.java', 'project')], { startNodeId: 'ai', failureNodeId: 'end', codingAgent: 'codex', multirepository: true }, [], []);
  expect(errors).toContain('multirepository project path must use alias:path: ai -> src/App.java');
});
```

- [ ] **Step 4: Implement frontend validation**

Add the same `alias:path` checks in `frontend/src/utils/flowValidator.js`, using `meta.multirepository`.

- [ ] **Step 5: Run validation tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.flow.FlowValidatorTest"`

Run: `cd frontend && npm run test -- --run frontend/src/utils/flowValidator.test.mjs`

Expected: tests pass.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/FlowValidator.java backend/src/test/java/ru/hgd/sdlc/flow/FlowValidatorTest.java frontend/src/utils/flowValidator.js frontend/src/utils/flowValidator.test.mjs
git commit -m "feat(flow): validate multirepo project paths"
```

---

## Task 5: Run Launch Repository Selection And Alias Mapping

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunCommand.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/command/RunRepositorySelection.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CreateRunValidator.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/MultirepoFlowPathService.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/MultirepoFlowPathServiceTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java`

- [ ] **Step 1: Write alias extraction/mapping tests**

```java
@Test
void extractsFlowAliasesFromProjectScopedPaths() {
    FlowModel flow = multirepoFlow(
            expectedMutation("backend:src/**/*.java"),
            producedArtifact("frontend:dist/app.js"),
            artifactRef("docs:openapi.yaml")
    );

    Assertions.assertEquals(
            Set.of("backend", "frontend", "docs"),
            service.extractProjectPathAliases(flow)
    );
}
```

```java
@Test
void normalizesFlowAliasesToSelectedRepositoryAliases() {
    FlowModel flow = multirepoFlow(expectedMutation("backend:src/App.java"));
    Map<String, String> mapping = Map.of("backend", "api");

    service.applyAliasMappingAndNormalizeSnapshot(flow, mapping);

    Assertions.assertEquals("api/src/App.java", flow.getNodes().getFirst().getExpectedMutations().getFirst().getPath());
}
```

- [ ] **Step 2: Add launch request fields**

`RunCreateRequest` and `ProjectRunCreateRequest` receive:

```java
@JsonProperty("repository_aliases") List<String> repositoryAliases,
@JsonProperty("repository_alias_mapping") Map<String, String> repositoryAliasMapping
```

`CreateRunCommand` receives the same data with immutable defaults:

```java
public CreateRunCommand {
    outboundHooks = outboundHooks == null ? List.of() : List.copyOf(outboundHooks);
    repositoryAliases = repositoryAliases == null ? List.of() : List.copyOf(repositoryAliases);
    repositoryAliasMapping = repositoryAliasMapping == null ? Map.of() : Map.copyOf(repositoryAliasMapping);
}
```

- [ ] **Step 3: Implement launch validation**

In `RunLifecycleService.createRun`, after `flowModel` is parsed and before `flowSnapshotPathNormalizer.normalize(flowModel)`:

```java
List<ProjectRepositoryEntity> selectedRepositories = repositorySelectionService.resolveSelectedRepositories(
        project.getId(),
        command.repositoryAliases()
);
Set<String> selectedAliases = selectedRepositories.stream().map(ProjectRepositoryEntity::getAlias).collect(Collectors.toCollection(TreeSet::new));
Set<String> flowAliases = multirepoFlowPathService.extractProjectPathAliases(flowModel);

if (flowModel.isMultirepositoryEnabled()) {
    if (flowAliases.size() != selectedAliases.size()) {
        throw new ValidationException("selected repositories count must match flow repository aliases");
    }
    Map<String, String> mapping = command.repositoryAliasMapping();
    if (flowAliases.equals(selectedAliases) && mapping.isEmpty()) {
        mapping = flowAliases.stream().collect(Collectors.toMap(alias -> alias, alias -> alias));
    }
    multirepoFlowPathService.validateAliasMapping(flowAliases, selectedAliases, mapping);
    multirepoFlowPathService.applyAliasMappingAndNormalizeSnapshot(flowModel, mapping);
} else if (selectedAliases.size() > 1) {
    throw new ValidationException("single-repository flow cannot launch with multiple repositories");
}
```

- [ ] **Step 4: Backend mapping error contract**

If counts match but names differ and mapping is missing, throw:

```text
repository alias mapping is required when selected repository aliases differ from flow aliases
```

The frontend uses this only as a safety fallback; it should normally show the mapping dialog before sending launch.

- [ ] **Step 5: Run tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.MultirepoFlowPathServiceTest" --tests "ru.hgd.sdlc.runtime.RuntimeControllerTest"`

Expected: alias extraction, mapping, and request serialization tests pass.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/command backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime backend/src/main/java/ru/hgd/sdlc/application/execution/support/CreateRunValidator.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/MultirepoFlowPathService.java backend/src/test/java/ru/hgd/sdlc/runtime/application/MultirepoFlowPathServiceTest.java backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java
git commit -m "feat(runtime): validate multirepo launch aliases"
```

---

## Task 6: Run Repository Snapshot Creation

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunRepositorySelectionService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunLifecycleServiceMultirepoTest.java`

- [ ] **Step 1: Write run snapshot tests**

```java
@Test
void createRunSnapshotsSelectedRepositoriesWithMainAlwaysIncluded() {
    Project project = projectWithRepositories("main", "frontend");
    CreateRunCommand command = commandSelectingRepositories("frontend");

    RunEntity run = service.createRun(command, user);

    List<RunRepositoryEntity> repositories = runRepositoryRepository.findByRunIdOrderByPrimaryDescAliasAsc(run.getId());
    Assertions.assertEquals(List.of("main", "frontend"), repositories.stream().map(RunRepositoryEntity::getAlias).toList());
}
```

- [ ] **Step 2: Implement selection service**

Rules:

- `main` is always included even if request omits it.
- Requested aliases must exist on the project.
- For single-repo launch with no explicit aliases, select only `main`.

```java
public List<ProjectRepositoryEntity> resolveSelectedRepositories(UUID projectId, List<String> requestedAliases) {
    List<ProjectRepositoryEntity> all = projectRepositoryRefRepository.findByProjectIdOrderByPrimaryDescAliasAsc(projectId);
    Map<String, ProjectRepositoryEntity> byAlias = all.stream().collect(Collectors.toMap(ProjectRepositoryEntity::getAlias, Function.identity()));
    Set<String> selected = new TreeSet<>(requestedAliases == null ? List.of() : requestedAliases);
    selected.add(RepositoryAlias.PRIMARY);
    for (String alias : selected) {
        RepositoryAlias.requireValid(alias);
        if (!byAlias.containsKey(alias)) {
            throw new ValidationException("project repository alias not found: " + alias);
        }
    }
    return all.stream().filter(repo -> selected.contains(repo.getAlias())).toList();
}
```

- [ ] **Step 3: Save `run_repositories` in the same run creation flow**

After `runStateTxService.createRun(...)`, save snapshots:

```java
runRepositoryRepository.saveAll(selectedRepositories.stream()
        .map(projectRepo -> RunRepositoryEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .projectRepositoryId(projectRepo.getId())
                .alias(projectRepo.getAlias())
                .repoUrl(projectRepo.getRepoUrl())
                .targetBranch(resolveTargetBranchForRepo(projectRepo, command))
                .workBranch(workBranch)
                .primaryRepo(projectRepo.isPrimaryRepo())
                .publishStatus(initialPublishStatus)
                .pushStatus(initialPushStatus)
                .prStatus(initialPrStatus)
                .createdAt(now)
                .updatedAt(now)
                .build())
        .toList());
```

- [ ] **Step 4: Audit run creation with repositories**

Extend the single `run_created` audit payload:

```json
{
  "repositories": [
    {"alias": "main", "target_branch": "main", "work_branch": "run/<uuid>"},
    {"alias": "frontend", "target_branch": "main", "work_branch": "run/<uuid>"}
  ]
}
```

- [ ] **Step 5: Run tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunLifecycleServiceMultirepoTest"`

Expected: run repository snapshots are persisted and flow snapshot paths are normalized.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunRepositorySelectionService.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java backend/src/test/java/ru/hgd/sdlc/runtime/application/RunLifecycleServiceMultirepoTest.java
git commit -m "feat(runtime): snapshot run repositories"
```

---

## Task 7: Runtime Workspace Repository Service And Bootstrap

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunRepositoryWorkspace.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunRepositoryWorkspaceService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/WorkBranchService.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunWorkspaceBootstrapTest.java`

- [ ] **Step 1: Write bootstrap test**

```java
@Test
void bootstrapChecksOutEveryRunRepositoryUnderAliasFolderAndAuditsOneOperation() {
    RunEntity run = runWithWorkspaceRoot(tempDir.resolve("run").toString());
    mockRunRepositories(run.getId(), List.of("main", "frontend"));

    bootstrap.ensureWorkspacePrepared(run);

    Assertions.assertTrue(Files.exists(tempDir.resolve("run/main/.git")));
    Assertions.assertTrue(Files.exists(tempDir.resolve("run/frontend/.git")));
    verify(auditTxService).appendAudit(
            eq(run.getId()), isNull(), isNull(), eq("checkout_finished"), eq(ActorType.SYSTEM), eq("runtime"), argThat(payload ->
                    ((List<?>) payload.get("repositories")).size() == 2
            )
    );
}
```

- [ ] **Step 2: Implement workspace value object**

```java
public record RunRepositoryWorkspace(
        UUID runId,
        String alias,
        Path root,
        String repoUrl,
        String targetBranch,
        String workBranch,
        String baseHeadSha,
        boolean primary
) {}
```

- [ ] **Step 3: Implement workspace service**

`RunRepositoryWorkspaceService.repositoriesForRun(run)` reads `run_repositories`, maps each alias to `runRoot.resolve(alias)`, and falls back to a synthetic `main` workspace for legacy runs without `run_repositories`.

- [ ] **Step 4: Update bootstrap**

Replace single checkout logic with:

```java
List<Map<String, Object>> checkoutDetails = new ArrayList<>();
for (RunRepositoryWorkspace repo : runRepositoryWorkspaceService.repositoriesForRun(run)) {
    if (workspacePort.exists(repo.root().resolve(".git"))) {
        checkoutDetails.add(detail(repo.alias(), repo.root(), "skipped_existing", null, null));
        continue;
    }
    CommandResult checkoutResult = workBranchService.runGitCheckout(run, repo);
    String baseHeadSha = workBranchService.readGitHead(run, repo.root());
    runRepositoryRepository.recordBaseHeadSha(run.getId(), repo.alias(), baseHeadSha);
    if (repo.primary()) {
        runStateTxService.recordBaseHeadSha(run.getId(), baseHeadSha);
    }
    checkoutDetails.add(detail(repo.alias(), repo.root(), "checked_out", baseHeadSha, checkoutResult));
}
auditTxService.appendAudit(run.getId(), null, null, "checkout_finished", ActorType.SYSTEM, "runtime",
        jsonPayloads.mapOf("repositories", checkoutDetails));
```

This satisfies the audit rule: one `checkout_finished` event, details per repository inside.

- [ ] **Step 5: Run bootstrap tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunWorkspaceBootstrapTest"`

Expected: single-repo and multi-repo bootstrap tests pass.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunRepositoryWorkspace.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunRepositoryWorkspaceService.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/WorkBranchService.java backend/src/test/java/ru/hgd/sdlc/runtime/application/RunWorkspaceBootstrapTest.java
git commit -m "feat(runtime): checkout selected repositories"
```

---

## Task 8: Runtime Path Resolution For Snapshot Paths

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ProjectWorkspacePathResolver.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ArtifactPathResolver.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ProducedArtifactPaths.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/ProjectWorkspacePathResolverPhase1Test.java`

- [ ] **Step 1: Write resolver tests**

```java
@Test
void multirepoSnapshotPathResolvesUnderRunRootAliasFolder() {
    RunEntity run = multirepoRunWithRepositoryAliases("main", "api");

    ProjectWorkspacePathResolution result = resolver.resolveProjectPath(run, "api/src/App.java");

    Assertions.assertEquals("api", result.repoSlug());
    Assertions.assertEquals("src/App.java", result.repoRelativePath());
    Assertions.assertEquals("api/src/App.java", result.workspacePath());
    Assertions.assertEquals(runRoot.resolve("api/src/App.java"), result.absolutePath());
}
```

```java
@Test
void singleRepoPlainPathStillResolvesToMainCompatibility() {
    RunEntity run = singleRepoRun();

    ProjectWorkspacePathResolution result = resolver.resolveProjectPath(run, "src/App.java");

    Assertions.assertEquals("main", result.repoSlug());
    Assertions.assertEquals("main/src/App.java", result.workspacePath());
}
```

- [ ] **Step 2: Implement minimal resolver change**

Do not parse `alias:path` here. Only support runtime snapshot paths. If a run has more than one repository snapshot and the first path segment matches a run repository alias, resolve against `runRoot/alias`. If not, keep existing primary behavior.

```java
private ProjectWorkspacePathResolution resolveMultirepoSnapshotPath(RunEntity run, String normalizedInput, boolean glob) {
    List<RunRepositoryWorkspace> repositories = runRepositoryWorkspaceService.repositoriesForRun(run);
    if (repositories.size() <= 1) {
        return null;
    }
    int slash = normalizedInput.indexOf('/');
    if (slash <= 0) {
        return null;
    }
    String alias = normalizedInput.substring(0, slash);
    RunRepositoryWorkspace repo = repositories.stream()
            .filter(candidate -> candidate.alias().equals(alias))
            .findFirst()
            .orElse(null);
    if (repo == null) {
        return null;
    }
    String repoRelative = normalizeRelativePath(normalizedInput.substring(slash + 1), normalizedInput);
    Path absolute = repo.root().resolve(repoRelative).normalize();
    if (!absolute.startsWith(repo.root())) {
        throw violation("Path escapes repository root: " + normalizedInput);
    }
    return new ProjectWorkspacePathResolution(normalizedInput, alias + "/" + repoRelative, alias, repo.root(), repoRelative, absolute, true, glob);
}
```

- [ ] **Step 3: Keep `ArtifactPathResolver` routing through resolver**

No broad rewrite. Verify all project-scope artifact/mutation methods still call `ProjectWorkspacePathResolver`; update direct `resolveProjectRoot` glob base usage to `resolvedGlob.repoRoot()`.

- [ ] **Step 4: Run resolver tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.ProjectWorkspacePathResolverPhase1Test" --tests "ru.hgd.sdlc.runtime.application.ProjectWorkspacePathResolverPhase0Test"`

Expected: Phase 0 and Phase 1 resolver tests pass.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/ProjectWorkspacePathResolver.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/ArtifactPathResolver.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/ProducedArtifactPaths.java backend/src/test/java/ru/hgd/sdlc/runtime/application/ProjectWorkspacePathResolverPhase1Test.java
git commit -m "feat(runtime): resolve multirepo snapshot paths"
```

---

## Task 9: Repository-Aware Git Review And Grouped Gate Changes

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/GitChangeEntry.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/RepositoryChangesResult.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/GateChangesResult.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/RunCodeChangesResult.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunGitReviewCore.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/GitReviewService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCodeViewService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/service/GitReviewServiceMultirepoTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/service/RunCodeViewServiceTest.java`

- [ ] **Step 1: Write grouped changes tests**

```java
@Test
void gateChangesAreGroupedByRepositoryAlias() {
    RunEntity run = multirepoRun("main", "frontend");
    writeGitChange(run, "main", "README.md");
    writeGitChange(run, "frontend", "src/App.jsx");

    GateChangesResult result = gitReviewService.buildGateChanges(gate);

    Assertions.assertEquals(List.of("main", "frontend"), result.repositories().stream().map(RepositoryChangesResult::alias).toList());
    Assertions.assertEquals("frontend/src/App.jsx", result.repositories().get(1).changes().getFirst().workspacePath());
}
```

- [ ] **Step 2: Extend result types**

```java
public record GitChangeEntry(
        String repoAlias,
        String path,
        String workspacePath,
        String status,
        int added,
        int removed,
        boolean binary,
        boolean produced
) {}
```

```java
public record RepositoryChangesResult(
        String alias,
        List<GitChangeEntry> changes,
        int filesChanged,
        int addedLines,
        int removedLines
) {}
```

`GateChangesResult` keeps `gitChanges()` as flattened compatibility and adds `repositories()`.

- [ ] **Step 3: Refactor `RunGitReviewCore` to accept repository workspace**

Add overloads:

```java
public List<GitChangeEntry> listChanges(RunEntity run, RunRepositoryWorkspace repo, DiffBase base)
public FileDiff buildFileDiff(RunEntity run, RunRepositoryWorkspace repo, DiffBase base, String repoRelativePath)
public RevisionBlob describeRevisionBlob(RunEntity run, RunRepositoryWorkspace repo, String revision, String path)
```

Existing methods call the primary repository overload for legacy callers.

- [ ] **Step 4: Build grouped changes in service layer**

`GitReviewService` and `RunCodeViewService.listChanges` iterate `RunRepositoryWorkspaceService.repositoriesForRun(run)` and compute one repository result per repo.

- [ ] **Step 5: REST response shape**

Gate changes response includes:

```json
{
  "repositories": [
    {
      "alias": "frontend",
      "changes": [
        {
          "repo_alias": "frontend",
          "path": "src/App.jsx",
          "workspace_path": "frontend/src/App.jsx",
          "status": "modified"
        }
      ],
      "files_changed": 1,
      "added_lines": 2,
      "removed_lines": 1
    }
  ],
  "git_changes": []
}
```

The flattened `git_changes` is retained until frontend fully switches.

- [ ] **Step 6: Run tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.service.GitReviewServiceMultirepoTest" --tests "ru.hgd.sdlc.runtime.application.service.RunCodeViewServiceTest"`

Expected: grouped and flattened changes both work.

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/result backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunGitReviewCore.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/GitReviewService.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCodeViewService.java backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java backend/src/test/java/ru/hgd/sdlc/runtime/application/service
git commit -m "feat(runtime): group git changes by repository"
```

---

## Task 10: Checkpoint And Rework Per Repository

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CheckpointService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RevisitWorkspaceService.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/CheckpointServiceMultirepoTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RevisitWorkspaceServiceTest.java`

- [ ] **Step 1: Write checkpoint audit test**

```java
@Test
void checkpointCreatesPerRepoRefsAndOneAuditEvent() {
    RunEntity run = multirepoRun("main", "frontend");
    NodeExecutionEntity execution = aiExecution(run);

    checkpointService.takePreAttemptCheckpoint(run, execution);

    verify(auditTxService).appendAudit(
            eq(run.getId()), eq(execution.getId()), isNull(), eq("checkpoint_created"), eq(ActorType.SYSTEM), eq("runtime"),
            argThat(payload -> ((List<?>) payload.get("repositories")).size() == 2)
    );
}
```

- [ ] **Step 2: Use repo-specific checkpoint refs**

Checkpoint ref format:

```text
refs/hgdlc/checkpoints/{runId}/{nodeId}/{repoAlias}/base
```

- [ ] **Step 3: Emit one audit event**

Do not append one audit row per repository. Build:

```json
{
  "repositories": [
    {"alias": "main", "pre_attempt_sha": "...", "checkpoint_ref": "...", "created": true},
    {"alias": "frontend", "pre_attempt_sha": "...", "checkpoint_ref": "...", "created": true}
  ]
}
```

- [ ] **Step 4: Rework rollback iterates repositories**

`RevisitWorkspaceService` restores each repository to its repo-specific checkpoint and emits one `revisit_workspace_restored` audit with a `repositories` array.

- [ ] **Step 5: Run tests**

Run: `cd backend && ./gradlew test --tests "*CheckpointServiceMultirepoTest" --tests "*RevisitWorkspaceServiceTest"`

Expected: checkpoint and revisit work for one and multiple repositories.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/CheckpointService.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/RevisitWorkspaceService.java backend/src/test/java/ru/hgd/sdlc/runtime/application/CheckpointServiceMultirepoTest.java backend/src/test/java/ru/hgd/sdlc/runtime/application/RevisitWorkspaceServiceTest.java
git commit -m "feat(runtime): checkpoint multirepo workspaces"
```

---

## Task 11: Approve And Publish Per Repository With Single Audit Records

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunGitRepositoryOperations.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/GateApproveCommitService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunBranchSyncService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/HumanTakeoverService.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/HumanTakeoverServiceTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunPublishServiceTest.java`

- [ ] **Step 1: Write approve tests**

```java
@Test
void approveCommitsOnlyChangedRepositoriesAndAuditsOnce() {
    RunEntity run = multirepoRun("main", "frontend");
    makeRepoClean(run, "main");
    makeRepoDirty(run, "frontend");

    List<RepositoryCommitResult> commits = service.commitApprove(run, gate, "ok", "alice");

    Assertions.assertEquals(List.of("frontend"), commits.stream().map(RepositoryCommitResult::alias).toList());
    verify(auditTxService).appendAudit(
            eq(run.getId()), isNull(), eq(gate.getId()), eq("gate_approve_commit_created"), eq(ActorType.SYSTEM), eq("runtime"),
            argThat(payload -> ((List<?>) payload.get("repositories")).size() == 2)
    );
}
```

- [ ] **Step 2: Implement git operation facade**

```java
public class RunGitRepositoryOperations {
    public boolean hasChanges(RunEntity run, RunRepositoryWorkspace repo) { ... }
    public String commitAll(RunEntity run, RunRepositoryWorkspace repo, String message) { ... }
    public void pushWorkBranch(RunEntity run, RunRepositoryWorkspace repo, String remoteName) { ... }
    public void resetWorkBranchToCommit(RunEntity run, RunRepositoryWorkspace repo, String commitSha) { ... }
}
```

- [ ] **Step 3: Approve commits**

`GateApproveCommitService.commitApprove` returns per-repo results, skips clean repositories, and emits exactly one audit event:

```json
{
  "repositories": [
    {"alias": "main", "status": "skipped_clean"},
    {"alias": "frontend", "status": "committed", "commit_sha": "..."}
  ]
}
```

Commit message remains unchanged.

- [ ] **Step 4: Publish iterates repositories**

`RunPublishService` publishes only changed repositories. For each repo:

- clean repo: mark repo publish statuses `SKIPPED`;
- changed repo: commit/push/PR according to current run publish mode;
- failure: mark the failing repo and fail aggregate run publish with message `publish failed for repository <alias>: <reason>`.

Audit rule:

- one `publish_commit_succeeded` event with `repositories`;
- one `publish_push_succeeded` event with `repositories`;
- one `publish_pr_succeeded` event with `repositories`.

- [ ] **Step 5: Run tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.HumanTakeoverServiceTest" --tests "ru.hgd.sdlc.runtime.application.RunPublishServiceTest"`

Expected: approve/publish tests pass for single-repo and multi-repo runs.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunGitRepositoryOperations.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/GateApproveCommitService.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunBranchSyncService.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/HumanTakeoverService.java backend/src/test/java/ru/hgd/sdlc/runtime/application/HumanTakeoverServiceTest.java backend/src/test/java/ru/hgd/sdlc/runtime/application/RunPublishServiceTest.java
git commit -m "feat(runtime): approve and publish repositories"
```

---

## Task 12: Frontend Project Repository Editing

**Files:**
- Modify: `frontend/src/pages/Projects.jsx`
- Modify: `frontend/src/pages/ProjectSettings.jsx`
- Test: `frontend/src/pages/Projects.test.jsx`
- Test: `frontend/src/pages/ProjectSettings.test.jsx`

- [ ] **Step 1: Write UI tests**

```jsx
it('creates project with main repository and derived alias for additional repository', async () => {
  render(<Projects />);
  await user.click(screen.getByRole('button', { name: /Add project/i }));
  await user.type(screen.getByLabelText(/Repository URL/i), 'https://github.com/acme/main.git');
  await user.click(screen.getByRole('button', { name: /Repository/i }));
  await user.type(screen.getByLabelText(/Additional repository URL/i), 'https://github.com/acme/frontend.git');
  expect(screen.getByDisplayValue('frontend')).toBeInTheDocument();
});
```

- [ ] **Step 2: Add repository form list**

Use `Form.List name="repositories"`:

- index 0 alias is readonly `main`;
- non-main alias editable;
- Add button derives alias from URL on blur;
- Remove button disabled for `main`.

- [ ] **Step 3: Preserve existing project card**

Show primary repository URL and add a compact count:

```text
repositories: main + 2
```

- [ ] **Step 4: Run frontend tests**

Run: `cd frontend && npm run test -- --run frontend/src/pages/Projects.test.jsx frontend/src/pages/ProjectSettings.test.jsx`

Expected: project create/edit tests pass.

- [ ] **Step 5: Commit**

```bash
git add frontend/src/pages/Projects.jsx frontend/src/pages/ProjectSettings.jsx frontend/src/pages/Projects.test.jsx frontend/src/pages/ProjectSettings.test.jsx
git commit -m "ui(project): edit repositories"
```

---

## Task 13: Frontend Flow Editor Multirepo Paths

**Files:**
- Modify: `frontend/src/components/flow/FlowMetaPanel.jsx`
- Modify: `frontend/src/components/flow/NodeEditPanel.jsx`
- Modify: `frontend/src/utils/flowSerializer.js`
- Modify: `frontend/src/utils/flowValidator.js`
- Test: `frontend/src/components/flow/NodeEditPanel.test.jsx`
- Test: `frontend/src/utils/flowSerializer.edges.test.jsx`
- Test: `frontend/src/utils/flowValidator.test.mjs`

- [ ] **Step 1: Write tests**

```jsx
it('shows alias and path fields for project artifacts when multirepository is enabled', async () => {
  render(<NodeEditPanel selectedNode={nodeWithProjectArtifact()} flowMeta={{ multirepository: true }} />);
  expect(screen.getByLabelText(/Repository alias/i)).toBeInTheDocument();
  expect(screen.getByLabelText(/Path inside repository/i)).toBeInTheDocument();
});
```

- [ ] **Step 2: UI behavior**

For `meta.multirepository === true` and `scope=project`:

- render `alias` input/select and `path` input;
- store as one YAML path string `alias:path`;
- for non-project scope keep current input.

- [ ] **Step 3: Serializer behavior**

No schema expansion. Serialized YAML still contains a single `path` string:

```yaml
path: backend:src/App.java
```

- [ ] **Step 4: Run frontend flow tests**

Run: `cd frontend && npm run test -- --run frontend/src/components/flow/NodeEditPanel.test.jsx frontend/src/utils/flowValidator.test.mjs`

Expected: flow UI and validation tests pass.

- [ ] **Step 5: Commit**

```bash
git add frontend/src/components/flow/FlowMetaPanel.jsx frontend/src/components/flow/NodeEditPanel.jsx frontend/src/utils/flowSerializer.js frontend/src/utils/flowValidator.js frontend/src/components/flow/NodeEditPanel.test.jsx frontend/src/utils/flowValidator.test.mjs
git commit -m "ui(flow): edit multirepo paths"
```

---

## Task 14: Frontend Run Launch Repository Selection And Mapping Dialog

**Files:**
- Modify: `frontend/src/pages/ProductPipelineMvp.jsx`
- Modify: `frontend/src/pages/RunLaunch.jsx`
- Create: `frontend/src/utils/flowRepositoryAliases.js`
- Test: `frontend/src/pages/ProductPipelineMvp.runs.test.jsx`
- Test: `frontend/src/pages/RunLaunch.test.jsx`
- Test: `frontend/src/utils/flowRepositoryAliases.test.mjs`

- [ ] **Step 1: Write alias extraction tests**

```js
it('extracts aliases from project-scoped multirepo paths', () => {
  const flow = {
    multirepository: true,
    nodes: [{
      expected_mutations: [{ scope: 'project', path: 'backend:src/**/*.java' }],
      produced_artifacts: [{ scope: 'project', path: 'frontend:dist/app.js' }],
    }],
  };
  expect(extractFlowRepositoryAliases(flow)).toEqual(['backend', 'frontend']);
});
```

- [ ] **Step 2: Add repository multiselect**

After project selection:

- options come from `project.repositories`;
- `main` selected and disabled;
- user selects non-main repos.

- [ ] **Step 3: Filter flow options**

If selected repository aliases contain any alias other than `main`, filter flows to `flow.multirepository === true`.

- [ ] **Step 4: Launch-time alias check**

On Launch:

- fetch flow details;
- extract `flowAliases`;
- compare with selected repo aliases.

Rules:

- counts differ: show error and do not call create run;
- counts match and names match: send identity mapping or empty mapping;
- counts match and names differ: open mapping dialog.

- [ ] **Step 5: Mapping dialog payload**

Dialog rows:

```text
Flow alias backend -> Project repository alias [api]
Flow alias frontend -> Project repository alias [web]
```

Submit sends:

```json
{
  "repository_aliases": ["main", "api", "web"],
  "repository_alias_mapping": {
    "backend": "api",
    "frontend": "web"
  }
}
```

- [ ] **Step 6: Run frontend launch tests**

Run: `cd frontend && npm run test -- --run frontend/src/pages/ProductPipelineMvp.runs.test.jsx frontend/src/pages/RunLaunch.test.jsx frontend/src/utils/flowRepositoryAliases.test.mjs`

Expected: launch validation, filtering, and mapping dialog tests pass.

- [ ] **Step 7: Commit**

```bash
git add frontend/src/pages/ProductPipelineMvp.jsx frontend/src/pages/RunLaunch.jsx frontend/src/utils/flowRepositoryAliases.js frontend/src/pages/ProductPipelineMvp.runs.test.jsx frontend/src/pages/RunLaunch.test.jsx frontend/src/utils/flowRepositoryAliases.test.mjs
git commit -m "ui(runtime): select repositories for launch"
```

---

## Task 15: Frontend Gate And Code Workbench Repository Selector

**Files:**
- Modify: `frontend/src/components/code/gateCodeDataSource.js`
- Modify: `frontend/src/components/code/runCodeDataSource.js`
- Modify: `frontend/src/components/code/useCodeWorkbench.js`
- Modify: `frontend/src/components/code/CodeChangesWorkbench.jsx`
- Modify: `frontend/src/components/code/ChangedFilesList.jsx`
- Modify: `frontend/src/components/run/gate/useGate.js`
- Modify: `frontend/src/components/run/gate/gateUtils.js`
- Test: `frontend/src/components/code/gateCodeDataSource.test.jsx`
- Test: `frontend/src/components/code/CodeChangesWorkbench.test.jsx`
- Test: `frontend/src/components/run/gate/useGate.test.jsx`

- [ ] **Step 1: Write datasource test**

```js
it('maps grouped repositories to workbench repository tabs and flattened changes', async () => {
  apiRequest.mockResolvedValueOnce({
    repositories: [
      { alias: 'main', changes: [{ path: 'README.md', workspace_path: 'main/README.md' }] },
      { alias: 'frontend', changes: [{ path: 'src/App.jsx', workspace_path: 'frontend/src/App.jsx' }] },
    ],
    run_scope_changes: [],
    git_summary: { files_changed: 2, added_lines: 1, removed_lines: 0 },
  });

  const result = await createGateCodeDataSource('gate-1').loadChanges();

  expect(result.repositories.map((repo) => repo.alias)).toEqual(['main', 'frontend']);
  expect(result.changes.map((change) => change.workspace_path)).toEqual(['main/README.md', 'frontend/src/App.jsx']);
});
```

- [ ] **Step 2: Data contract**

Workbench `loadChanges()` returns:

```js
{
  repositories: [{ alias, changes }],
  changes: flattenedChanges,
  run_changes,
  files_changed,
  added,
  removed
}
```

- [ ] **Step 3: Repository selector UI**

In `CodeChangesWorkbench`:

- if `repositories.length > 1`, show segmented control/dropdown above changes list;
- selected repository filters `changes`;
- preserve run-scope tab separately.

- [ ] **Step 4: Use workspace paths for open/read/save**

When selecting a change, open `change.workspace_path || change.path`. This preserves code editor/rework behavior because backend read/save already resolves workspace paths from `runRoot`.

- [ ] **Step 5: Run workbench tests**

Run: `cd frontend && npm run test -- --run frontend/src/components/code/gateCodeDataSource.test.jsx frontend/src/components/code/CodeChangesWorkbench.test.jsx frontend/src/components/run/gate/useGate.test.jsx`

Expected: grouped changes render and existing gate tests pass.

- [ ] **Step 6: Commit**

```bash
git add frontend/src/components/code frontend/src/components/run/gate frontend/src/components/code/gateCodeDataSource.test.jsx frontend/src/components/code/CodeChangesWorkbench.test.jsx frontend/src/components/run/gate/useGate.test.jsx
git commit -m "ui(gate): group changes by repository"
```

---

## Task 16: Cleanup, Run Purge, Schedules, And Compatibility

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCleanupService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RunScheduleController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RunScheduleRestMapper.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunCleanupServiceTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunScheduleServiceTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeBaselineSnapshotTest.java`

- [ ] **Step 1: Cleanup deletes run repository snapshots**

Add `runRepositoryRepository.deleteByRunIdIn(runIds)` to run purge before deleting runs.

- [ ] **Step 2: Schedules remain single-repo initially**

For Phase 1, schedules create runs with default repository selection:

- if scheduled flow is `multirepository=false`, select `main`;
- if scheduled flow is `multirepository=true`, reject schedule creation until UI/API supports repository aliases for schedules.

Implement rejection:

```text
multirepository schedules require explicit repository selection
```

- [ ] **Step 3: Baseline snapshots**

Update runtime API baselines only where response shape intentionally adds `repositories`. Keep `git_changes` compatibility field in baseline.

- [ ] **Step 4: Run tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunCleanupServiceTest" --tests "ru.hgd.sdlc.runtime.application.RunScheduleServiceTest" --tests "ru.hgd.sdlc.runtime.RuntimeBaselineSnapshotTest"`

Expected: cleanup and schedule tests pass; baseline diffs are intentional.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCleanupService.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleService.java backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RunScheduleController.java backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RunScheduleRestMapper.java backend/src/test/java/ru/hgd/sdlc/runtime/application/RunCleanupServiceTest.java backend/src/test/java/ru/hgd/sdlc/runtime/application/RunScheduleServiceTest.java backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeBaselineSnapshotTest.java
git commit -m "fix(runtime): handle multirepo cleanup and schedules"
```

---

## Task 17: End-To-End Verification

**Files:**
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/MultirepoRuntimeIntegrationTest.java`
- Test: `frontend/src/pages/ProductPipelineMvp.runs.test.jsx`

- [ ] **Step 1: Write integration test**

Scenario:

1. Project has `main`, `api`, `frontend`.
2. Flow source has `api:src/App.java` and `frontend:src/App.jsx`.
3. Launch selects `main`, `backend-api`, `web-ui` and maps `api -> backend-api`, `frontend -> web-ui`.
4. Run snapshot contains `backend-api/src/App.java` and `web-ui/src/App.jsx`.
5. Bootstrap creates folders `main`, `backend-api`, `web-ui`.
6. Gate changes response contains repositories `backend-api` and `web-ui`.
7. Approve commits changed repos only.

- [ ] **Step 2: Run backend full tests**

Run: `cd backend && ./gradlew test`

Expected: all backend tests pass.

- [ ] **Step 3: Run frontend build**

Run: `cd frontend && npm run build`

Expected: production build succeeds.

- [ ] **Step 4: Manual smoke**

Run backend and frontend locally:

```bash
cd backend && ./gradlew bootRun
cd frontend && npm run dev
```

Smoke:

- create project with `main` and one extra repo;
- create/publish multirepo flow with `alias:path`;
- launch with selected repos;
- verify gate repository selector;
- approve;
- publish.

- [ ] **Step 5: Commit verification fixes**

If verification requires small fixes:

```bash
git add <changed-files>
git commit -m "test(runtime): verify multirepo runtime"
```

---

## Critical Implementation Notes

- Do not add `checkout_dir`; `alias` is the checkout directory.
- Do not send prompt repository context in Phase 1; agent sees repository folders through CWD `runRoot`.
- Do not make `ProjectWorkspacePathResolver` parse `alias:path`; that format belongs only to flow source before run creation.
- Do preserve flattened `git_changes` while adding grouped `repositories`; remove flattened compatibility in a later API cleanup phase.
- Do emit one audit event per git operation, not one per repository. The payload must contain `repositories`.
- Do keep legacy `runs.base_head_sha` for old single-repo consumers; new multi-repo behavior uses `run_repositories.base_head_sha`.

## Risks And Mitigations

| Risk | Probability | Impact | Mitigation |
|------|-------------|--------|------------|
| Single-root git operations accidentally touch only `main` | High | High | Add tests for `frontend`-only changes in review, checkpoint, approve, publish. |
| `alias:path` leaks into runtime after snapshot | Medium | High | `MultirepoFlowPathService` tests assert no colon remains in persisted run snapshot project paths. |
| UI sends repo mismatch and backend launches invalid run | Medium | High | Backend performs the same alias count/name/mapping validation before creating run. |
| Code editor can read file but cannot diff non-main repo | Medium | Medium | Change `RunGitReviewCore` first, then keep editor read/save path handling minimal. |
| Audit volume explodes with multi-repo operations | Low | Medium | One audit event per operation with `repositories` detail array. |
| Existing project APIs break older frontend calls | Medium | High | Keep `repo_url/default_branch` compatibility mirror and make `repositories` optional on create/update. |

## Self-Review

- Spec coverage: project repositories, launch multiselect, alias mapping, mandatory `alias:path`, snapshot replacement, no prompt context, code editor minimal change, grouped gate API, approve/publish loops, and single audit event per git operation are covered.
- Placeholder scan: no implementation step depends on an undefined placeholder; each task names files, tests, commands, and expected behavior.
- Type consistency: `alias` is the only checkout folder identifier; `checkout_dir` is intentionally absent from all new records and responses.
