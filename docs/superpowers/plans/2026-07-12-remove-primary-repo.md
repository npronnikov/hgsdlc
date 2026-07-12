# Remove Primary Repository Flag Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Remove `primary_repo` from project and run repository models while preserving existing `main` migrations and making single-flow repository selection explicit.

**Architecture:** `project_repositories` becomes a plain list of available repositories. `run_repositories` remains the immutable launch snapshot and is the runtime source of truth for selected aliases, URLs, branches, base commits, and publication state. Single-flow launches select exactly one repository; multirepo launches continue to use alias mapping and both flow types store runtime project paths as `<selectedAlias>/path`.

**Tech Stack:** Spring Boot Java 21, JPA/Hibernate, Liquibase SQL changelogs, JUnit 5/Mockito, React/Vite, Ant Design, Node test utilities.

---

## File Structure

Backend database and domain:
- Modify `backend/src/main/resources/db/changelog/075-multirepo-repositories.sql` only if this branch can still edit unreleased changelog 075; otherwise create `backend/src/main/resources/db/changelog/076-remove-primary-repo.sql`.
- Modify `backend/src/main/java/ru/hgd/sdlc/domain/project/ProjectRepositoryEntity.java` to remove `primaryRepo`.
- Modify `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunRepositoryEntity.java` to remove `primaryRepo`.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/project/result/ProjectRepositoryResult.java` to remove `primary`.
- Modify `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectRepositoryResponse.java` to remove or deprecate response `primary`.

Backend project configuration:
- Modify `backend/src/main/java/ru/hgd/sdlc/application/project/ProjectService.java` to normalize repositories without primary and mirror legacy project fields from the first repository row.
- Modify `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectRestMapper.java` to stop reading or returning primary state.

Backend run launch and runtime:
- Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunRepositorySelectionService.java` to stop auto-adding `main` or primary aliases.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java` to validate selected aliases based on flow mode and save run repository snapshots without primary.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/support/FlowSnapshotPathNormalizer.java` to normalize single-flow project paths with the selected alias.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ProjectWorkspacePathResolver.java` to resolve single-run explicit selected alias prefixes.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunRepositoryWorkspace.java` to remove `primary`.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunRepositoryWorkspaceService.java` to map run repositories without primary.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java`, `CheckpointService.java`, `RevisitWorkspaceService.java`, `GateApproveCommitService.java`, `GitReviewService.java`, and `RunCodeViewService.java` to replace `repository.primary()` branches with explicit first-selected or single-selected repository behavior.

Frontend:
- Modify `frontend/src/pages/Projects.jsx` to derive/edit alias for the first repository and stop forcing `main`.
- Modify `frontend/src/pages/ProjectSettings.jsx` to allow editing first alias and update help text.
- Modify `frontend/src/utils/repositoryLaunch.js` to build launch payloads from selected aliases without forced `main`.
- Modify `frontend/src/utils/flowRepositoryAliases.js` to stop treating `main` as non-flow/primary.
- Modify `frontend/src/pages/RunLaunch.jsx` to require exactly one selected alias for single-flow and use count-based multirepo detection.

Tests:
- Update backend tests under `backend/src/test/java/ru/hgd/sdlc/...`.
- Update frontend tests under `frontend/src/...`.

---

### Task 1: Add tests for project repositories without primary

**Files:**
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/ProjectServiceRepositoryAliasTest.java`
- Modify later: `backend/src/main/java/ru/hgd/sdlc/application/project/ProjectService.java`

- [ ] **Step 1: Write the failing backend test**

Create `backend/src/test/java/ru/hgd/sdlc/runtime/application/ProjectServiceRepositoryAliasTest.java`:

```java
package ru.hgd.sdlc.runtime.application;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.project.ProjectService;
import ru.hgd.sdlc.application.project.command.CreateProjectCommand;
import ru.hgd.sdlc.application.project.command.ProjectRepositoryCommand;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

class ProjectServiceRepositoryAliasTest {
    @Test
    void createProjectUsesProvidedSingleRepositoryAliasWithoutMain() {
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        ProjectRepositoryRefRepository repositoryRefs = Mockito.mock(ProjectRepositoryRefRepository.class);
        Mockito.when(projectRepository.saveAndFlush(Mockito.any(Project.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(repositoryRefs.saveAll(Mockito.anyList()))
                .thenAnswer(invocation -> invocation.getArgument(0));

        ProjectService service = new ProjectService(projectRepository, repositoryRefs);

        service.create(new CreateProjectCommand(
                "HGS DLC",
                null,
                "git@example.com:org/hgsdlc.git",
                "main",
                null,
                List.of(new ProjectRepositoryCommand("hgsdlc", "git@example.com:org/hgsdlc.git", "develop"))
        ));

        ArgumentCaptor<List<ProjectRepositoryEntity>> captor = ArgumentCaptor.forClass(List.class);
        Mockito.verify(repositoryRefs).saveAll(captor.capture());
        List<ProjectRepositoryEntity> saved = captor.getValue();

        Assertions.assertEquals(1, saved.size());
        Assertions.assertEquals("hgsdlc", saved.getFirst().getAlias());
        Assertions.assertEquals("git@example.com:org/hgsdlc.git", saved.getFirst().getRepoUrl());
        Assertions.assertEquals("develop", saved.getFirst().getDefaultBranch());
    }

    @Test
    void createProjectWithoutRepositoryListStillKeepsLegacyMainFallback() {
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        ProjectRepositoryRefRepository repositoryRefs = Mockito.mock(ProjectRepositoryRefRepository.class);
        Mockito.when(projectRepository.saveAndFlush(Mockito.any(Project.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(repositoryRefs.saveAll(Mockito.anyList()))
                .thenAnswer(invocation -> invocation.getArgument(0));

        ProjectService service = new ProjectService(projectRepository, repositoryRefs);

        service.create(new CreateProjectCommand(
                "Legacy",
                null,
                "git@example.com:org/legacy.git",
                "main",
                null,
                List.of()
        ));

        ArgumentCaptor<List<ProjectRepositoryEntity>> captor = ArgumentCaptor.forClass(List.class);
        Mockito.verify(repositoryRefs).saveAll(captor.capture());
        Assertions.assertEquals("main", captor.getValue().getFirst().getAlias());
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.ProjectServiceRepositoryAliasTest"
```

Expected: FAIL because current `ProjectService` either requires alias `main` or references `primaryRepo`.

- [ ] **Step 3: Commit the failing test**

```bash
git add backend/src/test/java/ru/hgd/sdlc/runtime/application/ProjectServiceRepositoryAliasTest.java
git commit -m "test(project): cover repository aliases without primary"
```

---

### Task 2: Remove primary from project repository domain and service logic

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/project/ProjectRepositoryEntity.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/project/result/ProjectRepositoryResult.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/project/ProjectService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectRestMapper.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectRepositoryResponse.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/ProjectServiceRepositoryAliasTest.java`

- [ ] **Step 1: Remove the entity field**

In `ProjectRepositoryEntity.java`, delete:

```java
@Column(name = "primary_repo", nullable = false)
private boolean primaryRepo;
```

- [ ] **Step 2: Remove primary from result DTO**

Change `ProjectRepositoryResult.java` to:

```java
package ru.hgd.sdlc.application.project.result;

import java.util.UUID;

public record ProjectRepositoryResult(
        UUID id,
        String alias,
        String repoUrl,
        String defaultBranch
) {
}
```

- [ ] **Step 3: Update response DTO**

Change `ProjectRepositoryResponse.java` to:

```java
package ru.hgd.sdlc.adapters.rest.project;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.UUID;

public record ProjectRepositoryResponse(
        @JsonProperty("id") UUID id,
        @JsonProperty("alias") String alias,
        @JsonProperty("repo_url") String repoUrl,
        @JsonProperty("default_branch") String defaultBranch
) {
}
```

- [ ] **Step 4: Replace `primaryRepository()` with first repository helper**

In `ProjectService.java`, replace the helper with:

```java
private ProjectRepositoryEntity firstRepository(List<ProjectRepositoryEntity> repositories) {
    if (repositories == null || repositories.isEmpty()) {
        throw new ValidationException("project repositories must include at least one repository");
    }
    return repositories.getFirst();
}
```

Replace both call sites:

```java
ProjectRepositoryEntity primary = primaryRepository(repositories);
```

with:

```java
ProjectRepositoryEntity legacyMirror = firstRepository(repositories);
```

Then set:

```java
project.setRepoUrl(legacyMirror.getRepoUrl());
project.setDefaultBranch(legacyMirror.getDefaultBranch());
```

- [ ] **Step 5: Update repository normalization**

In `normalizeRepositoryCommands`, remove:

```java
entity.setPrimaryRepo(RepositoryAlias.PRIMARY.equals(alias));
```

Remove the block:

```java
if (!byAlias.containsKey(RepositoryAlias.PRIMARY)) {
    throw new ValidationException("project repositories must include alias main");
}
```

Keep duplicate alias validation and return insertion order:

```java
return byAlias.values().stream()
        .sorted(repositoryOrder())
        .toList();
```

Then change `repositoryOrder()` to alias-only:

```java
private Comparator<ProjectRepositoryEntity> repositoryOrder() {
    return Comparator.comparing(ProjectRepositoryEntity::getAlias);
}
```

- [ ] **Step 6: Remove primary response mapping**

In `ProjectService.toRepositoryResults`, map:

```java
new ProjectRepositoryResult(
        repo.getId(),
        repo.getAlias(),
        repo.getRepoUrl(),
        repo.getDefaultBranch()
)
```

In `ProjectRestMapper`, map:

```java
new ProjectRepositoryResponse(
        repo.id(),
        repo.alias(),
        repo.repoUrl(),
        repo.defaultBranch()
)
```

and:

```java
new ProjectRepositoryResponse(
        repo.getId(),
        repo.getAlias(),
        repo.getRepoUrl(),
        repo.getDefaultBranch()
)
```

Change `toSyntheticMainRepositoryResponse` to:

```java
private ProjectRepositoryResponse toSyntheticMainRepositoryResponse(Project project) {
    return new ProjectRepositoryResponse(
            null,
            "main",
            project.getRepoUrl(),
            project.getDefaultBranch()
    );
}
```

- [ ] **Step 7: Run project tests**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.ProjectServiceRepositoryAliasTest"
```

Expected: PASS.

- [ ] **Step 8: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/domain/project/ProjectRepositoryEntity.java backend/src/main/java/ru/hgd/sdlc/application/project/result/ProjectRepositoryResult.java backend/src/main/java/ru/hgd/sdlc/application/project/ProjectService.java backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectRestMapper.java backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectRepositoryResponse.java
git commit -m "refactor(project): remove primary repository flag"
```

---

### Task 3: Remove primary from run repository domain and selection

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunRepositoryEntity.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunRepositoryWorkspace.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunRepositoryWorkspaceService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunRepositorySelectionService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunLifecycleServiceTest.java`

- [ ] **Step 1: Write failing tests for explicit single-flow selection**

Add to `RunLifecycleServiceTest`:

```java
@Test
void singleRepositoryFlowRequiresExactlyOneSelectedRepository() {
    UUID projectId = UUID.randomUUID();
    List<ProjectRepositoryEntity> repositories = List.of(
            projectRepository(projectId, "api", "git@example.com:org/api.git", "main", false),
            projectRepository(projectId, "web", "git@example.com:org/web.git", "main", false)
    );
    arrangeSuccessfulCreateRun(projectId, repositories);
    Mockito.when(multirepoFlowPathService.extractProjectPathAliases(Mockito.any())).thenReturn(Set.of());

    CreateRunCommand command = new CreateRunCommand(
            projectId,
            null,
            "my-flow@1.0",
            "Implement feature",
            "run_console",
            "isolated_attempt_sessions",
            "local",
            null,
            null,
            null,
            Map.of(),
            List.of(),
            false,
            null,
            null,
            List.of("api", "web"),
            Map.of(),
            Map.of()
    );

    ValidationException ex = Assertions.assertThrows(
            ValidationException.class,
            () -> service.createRun(command, null)
    );
    Assertions.assertEquals("single-repository flow must select exactly one repository", ex.getMessage());
}

@Test
void singleRepositoryFlowStoresSelectedRepositoryAliasSnapshot() {
    UUID projectId = UUID.randomUUID();
    List<ProjectRepositoryEntity> repositories = List.of(
            projectRepository(projectId, "api", "git@example.com:org/api.git", "develop", false)
    );
    arrangeSuccessfulCreateRun(projectId, repositories);

    CreateRunCommand command = new CreateRunCommand(
            projectId,
            null,
            "my-flow@1.0",
            "Implement feature",
            "run_console",
            "isolated_attempt_sessions",
            "local",
            null,
            null,
            null,
            Map.of(),
            List.of(),
            false,
            null,
            null,
            List.of("api"),
            Map.of(),
            Map.of()
    );

    service.createRun(command, null);

    Mockito.verify(runRepositoryRepository).saveAll(Mockito.argThat(repositories ->
            repositories.size() == 1
                    && "api".equals(repositories.getFirst().getAlias())
                    && "develop".equals(repositories.getFirst().getTargetBranch())
    ));
}
```

Add imports if missing:

```java
import java.util.Set;
```

- [ ] **Step 2: Run the tests to verify they fail**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunLifecycleServiceTest"
```

Expected: FAIL because current selection auto-adds `main` or depends on `primaryRepo`.

- [ ] **Step 3: Remove run entity primary field**

In `RunRepositoryEntity.java`, delete:

```java
@Column(name = "primary_repo", nullable = false)
private boolean primaryRepo;
```

- [ ] **Step 4: Remove workspace primary field**

Change `RunRepositoryWorkspace.java` to:

```java
package ru.hgd.sdlc.application.execution.support;

import java.nio.file.Path;
import java.util.UUID;

public record RunRepositoryWorkspace(
        UUID runId,
        String alias,
        Path root,
        String repoUrl,
        String targetBranch,
        String workBranch,
        String baseHeadSha
) {
}
```

- [ ] **Step 5: Stop auto-selecting main**

In `RunRepositorySelectionService.resolveSelectedRepositories`, replace:

```java
TreeSet<String> selected = new TreeSet<>(requestedAliases == null ? List.of() : requestedAliases);
selected.add(RepositoryAlias.PRIMARY);
```

with:

```java
TreeSet<String> selected = new TreeSet<>(requestedAliases == null ? List.of() : requestedAliases);
if (selected.isEmpty() && all.size() == 1) {
    selected.add(all.getFirst().getAlias());
}
if (selected.isEmpty()) {
    throw new ValidationException("repository_aliases must select at least one repository");
}
```

- [ ] **Step 6: Save run repositories without primary**

In `RunLifecycleService.createRun`, remove:

```java
.primaryRepo(projectRepo.isPrimaryRepo())
```

Replace primary branch logic:

```java
String primaryAlias = selectedRepositories.stream()
        .filter(ProjectRepositoryEntity::isPrimaryRepo)
        .findFirst()
        .map(ProjectRepositoryEntity::getAlias)
        .orElse(RepositoryAlias.PRIMARY);
String normalizedBranch = effectiveBranches.get(primaryAlias);
```

with:

```java
String legacyMirrorAlias = selectedRepositories.getFirst().getAlias();
String normalizedBranch = effectiveBranches.get(legacyMirrorAlias);
```

Add after selected repositories are resolved:

```java
if (!flowModel.isMultirepositoryEnabled() && selectedRepositories.size() != 1) {
    throw new ValidationException("single-repository flow must select exactly one repository");
}
```

- [ ] **Step 7: Update branch override fallback**

In `resolveEffectiveBranches`, replace:

```java
selectedRepositories.stream()
        .filter(ProjectRepositoryEntity::isPrimaryRepo)
        .findFirst()
        .ifPresent(primaryRepo -> overrides.putIfAbsent(
                primaryRepo.getAlias(),
                createRunValidator.normalizeBranch(legacyTargetBranch)
        ));
```

with:

```java
if (!selectedRepositories.isEmpty()) {
    overrides.putIfAbsent(
            selectedRepositories.getFirst().getAlias(),
            createRunValidator.normalizeBranch(legacyTargetBranch)
    );
}
```

- [ ] **Step 8: Update workspace service constructors**

In `RunRepositoryWorkspaceService`, construct workspaces without primary:

```java
return List.of(new RunRepositoryWorkspace(
        run.getId(),
        RepositoryAlias.PRIMARY,
        runWorkspacePaths.resolveProjectRoot(run),
        repoUrl,
        run.getTargetBranch(),
        run.getWorkBranch(),
        run.getBaseHeadSha()
));
```

and:

```java
return repositories.stream()
        .map(repo -> new RunRepositoryWorkspace(
                run.getId(),
                repo.getAlias(),
                runRoot.resolve(repo.getAlias()).toAbsolutePath().normalize(),
                repo.getRepoUrl(),
                repo.getTargetBranch(),
                repo.getWorkBranch(),
                repo.getBaseHeadSha()
        ))
        .toList();
```

- [ ] **Step 9: Run run lifecycle tests**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunLifecycleServiceTest"
```

Expected: PASS after updating test fixture builders to remove `.primaryRepo(...)`.

- [ ] **Step 10: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/domain/execution/RunRepositoryEntity.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunRepositoryWorkspace.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunRepositoryWorkspaceService.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunRepositorySelectionService.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java backend/src/test/java/ru/hgd/sdlc/runtime/application/RunLifecycleServiceTest.java
git commit -m "refactor(runtime): make repository selection explicit"
```

---

### Task 4: Normalize single-flow snapshots with selected alias

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/FlowSnapshotPathNormalizer.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ProjectWorkspacePathResolver.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/execution/support/FlowSnapshotPathNormalizerTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/ProjectWorkspacePathResolverPhase1Test.java`

- [ ] **Step 1: Write failing normalizer test**

Add to `FlowSnapshotPathNormalizerTest`:

```java
@Test
void singleRepositorySnapshotUsesSelectedRepositoryAlias() {
    FlowModel flow = FlowModel.builder()
            .multirepository(false)
            .nodes(List.of(NodeModel.builder()
                    .id("ai")
                    .expectedMutations(List.of(PathRequirement.builder()
                            .scope("project")
                            .path("src/App.java")
                            .build()))
                    .build()))
            .build();

    normalizer.normalize(flow, "hgsdlc");

    Assertions.assertEquals(
            "hgsdlc/src/App.java",
            flow.getNodes().getFirst().getExpectedMutations().getFirst().getPath()
    );
}
```

- [ ] **Step 2: Run failing normalizer test**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.support.FlowSnapshotPathNormalizerTest"
```

Expected: FAIL because `normalize(flow, alias)` does not exist.

- [ ] **Step 3: Add alias-aware normalizer overload**

In `FlowSnapshotPathNormalizer.java`, add:

```java
public FlowModel normalize(FlowModel flowModel, String repositoryAlias) {
    String alias = ru.hgd.sdlc.domain.project.RepositoryAlias.requireValid(repositoryAlias);
    if (flowModel == null || flowModel.isMultirepositoryEnabled()) {
        return flowModel;
    }
    List<NodeModel> nodes = flowModel.getNodes();
    if (nodes == null) {
        return flowModel;
    }
    for (NodeModel node : nodes) {
        normalizeExecutionContext(node.getExecutionContext(), alias);
        normalizePathRequirements(node.getProducedArtifacts(), alias);
        normalizePathRequirements(node.getExpectedMutations(), alias);
    }
    return flowModel;
}
```

Update private methods to accept `alias`:

```java
private void normalizeExecutionContext(List<ExecutionContextEntry> entries, String alias) { ... }
private void normalizePathRequirements(List<PathRequirement> requirements, String alias) { ... }
private String toRepositoryPath(String rawPath, String alias) { ... }
```

`toRepositoryPath` must preserve already-prefixed paths for the selected alias and legacy `main`:

```java
if (normalized.equals(alias) || normalized.startsWith(alias + "/")) {
    return normalized;
}
if (normalized.equals(RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG)
        || normalized.startsWith(RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG + "/")) {
    return normalized;
}
return alias + "/" + normalized;
```

Keep existing `normalize(flowModel)` as legacy:

```java
public FlowModel normalize(FlowModel flowModel) {
    return normalize(flowModel, RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG);
}
```

- [ ] **Step 4: Call alias-aware normalizer from run creation**

In `RunLifecycleService.createRun`, after single-flow repository count validation:

```java
String selectedSingleRepositoryAlias = flowModel.isMultirepositoryEnabled()
        ? null
        : selectedRepositories.getFirst().getAlias();
```

Replace:

```java
flowSnapshotPathNormalizer.normalize(flowModel);
```

with:

```java
if (flowModel.isMultirepositoryEnabled()) {
    flowSnapshotPathNormalizer.normalize(flowModel);
} else {
    flowSnapshotPathNormalizer.normalize(flowModel, selectedSingleRepositoryAlias);
}
```

- [ ] **Step 5: Update path resolver single-repo alias handling**

In `ProjectWorkspacePathResolver.resolve`, before hard-coded `main` handling, inspect repositories:

```java
List<RunRepositoryWorkspace> repositories = runRepositoryWorkspaceService == null
        ? List.of()
        : runRepositoryWorkspaceService.repositoriesForRun(run);
if (repositories.size() == 1) {
    RunRepositoryWorkspace repository = repositories.getFirst();
    String aliasPrefix = repository.alias() + "/";
    boolean explicitSelectedAlias = normalizedInput.equals(repository.alias())
            || normalizedInput.startsWith(aliasPrefix);
    String repoRelativeRaw = explicitSelectedAlias
            ? (normalizedInput.equals(repository.alias()) ? "" : normalizedInput.substring(aliasPrefix.length()))
            : normalizedInput;
    String repoRelative = normalizeRelativePath(repoRelativeRaw, rawPath);
    if (repoRelative.isBlank()) {
        throw violation("Project path must point inside repository " + repository.alias() + ": " + rawPath);
    }
    Path absolute = repository.root().resolve(repoRelative).normalize();
    if (!absolute.startsWith(repository.root())) {
        throw violation("Path escapes repository root: " + rawPath);
    }
    return new ProjectWorkspacePathResolution(
            rawPath,
            repository.alias() + "/" + repoRelative,
            repository.alias(),
            repository.root(),
            repoRelative,
            absolute,
            explicitSelectedAlias,
            glob
    );
}
```

Keep existing `main` fallback for old runs where repository service is unavailable or empty.

- [ ] **Step 6: Run resolver and normalizer tests**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.support.FlowSnapshotPathNormalizerTest" --tests "ru.hgd.sdlc.runtime.application.ProjectWorkspacePathResolverPhase1Test"
```

Expected: PASS.

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/FlowSnapshotPathNormalizer.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/ProjectWorkspacePathResolver.java backend/src/test/java/ru/hgd/sdlc/application/execution/support/FlowSnapshotPathNormalizerTest.java backend/src/test/java/ru/hgd/sdlc/runtime/application/ProjectWorkspacePathResolverPhase1Test.java
git commit -m "fix(runtime): normalize snapshots with selected repository alias"
```

---

### Task 5: Replace runtime primary branches with first selected repository

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CheckpointService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RevisitWorkspaceService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/GateApproveCommitService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/GitReviewService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCodeViewService.java`

- [ ] **Step 1: Add helper to each touched service**

For services that need a default repository, add this local helper:

```java
private RunRepositoryWorkspace defaultRepository(List<RunRepositoryWorkspace> repositories) {
    if (repositories == null || repositories.isEmpty()) {
        throw new RunStepService.NodeFailureException(
                "REPOSITORY_SELECTION_REQUIRED",
                "Run has no selected repositories",
                false
        );
    }
    return repositories.getFirst();
}
```

In services that cannot throw `NodeFailureException`, use `ValidationException`:

```java
private RunRepositoryWorkspace defaultRepository(List<RunRepositoryWorkspace> repositories) {
    if (repositories == null || repositories.isEmpty()) {
        throw new ValidationException("Run has no selected repositories");
    }
    return repositories.getFirst();
}
```

- [ ] **Step 2: Update `RunWorkspaceBootstrap`**

Replace:

```java
Path projectRoot = repositories.stream()
        .filter(RunRepositoryWorkspace::primary)
        .findFirst()
        .map(RunRepositoryWorkspace::root)
        .orElseGet(() -> runWorkspacePaths.resolvePrimaryRepositoryRoot(run));
```

with:

```java
Path projectRoot = repositories.isEmpty()
        ? runWorkspacePaths.resolvePrimaryRepositoryRoot(run)
        : repositories.getFirst().root();
```

Replace:

```java
if (repository.primary()) {
    runStateTxService.recordBaseHeadSha(run.getId(), baseHeadSha);
}
```

with:

```java
if (repository.alias().equals(repositories.getFirst().alias())) {
    runStateTxService.recordBaseHeadSha(run.getId(), baseHeadSha);
}
```

- [ ] **Step 3: Update `CheckpointService`**

Replace:

```java
if (repository.primary()) {
    ...
}
```

with:

```java
if (repository.alias().equals(repositories.getFirst().alias())) {
    ...
}
```

Keep per-repository checkpoint refs for all repositories.

- [ ] **Step 4: Update `RevisitWorkspaceService`**

Replace:

```java
String restoreTarget = repository.primary() ? primaryPreAttemptSha : checkpointRef;
```

with:

```java
String restoreTarget = repository.alias().equals(repositories.getFirst().alias())
        ? primaryPreAttemptSha
        : checkpointRef;
```

Replace any later `repository.primary()` checks the same way.

- [ ] **Step 5: Update `GateApproveCommitService`, `GitReviewService`, and `RunCodeViewService`**

Replace streams:

```java
.filter(RunRepositoryWorkspace::primary)
.findFirst()
```

with:

```java
.findFirst()
```

Replace conditionals:

```java
if (repository.primary()) { ... }
if (!repository.primary()) { ... }
```

with alias comparison against `repositories.getFirst().alias()`.

- [ ] **Step 6: Run targeted runtime tests**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunWorkspaceBootstrapTest" --tests "ru.hgd.sdlc.runtime.application.CheckpointServiceMultirepoTest" --tests "ru.hgd.sdlc.runtime.application.RevisitWorkspaceServiceTest" --tests "ru.hgd.sdlc.runtime.application.GateApproveCommitServiceTest" --tests "ru.hgd.sdlc.runtime.application.service.GitReviewServiceMultirepoTest"
```

Expected: PASS after updating test fixture constructors to remove primary arguments.

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/CheckpointService.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/RevisitWorkspaceService.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/GateApproveCommitService.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/GitReviewService.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCodeViewService.java backend/src/test/java/ru/hgd/sdlc/runtime/application backend/src/test/java/ru/hgd/sdlc/runtime/application/service
git commit -m "refactor(runtime): use selected repository order for defaults"
```

---

### Task 6: Add database migration to remove primary columns

**Files:**
- Create: `backend/src/main/resources/db/changelog/076-remove-primary-repo.sql`
- Modify: `backend/src/main/resources/db/changelog/db.changelog-master.yaml` if this project lists changelogs manually
- Test: `backend/src/test/java/ru/hgd/sdlc/adapters/persistence/project/ProjectRepositoryRefRepositoryTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/adapters/persistence/execution/RunRepositoryRepositoryTest.java`

- [ ] **Step 1: Check changelog inclusion style**

Run:

```bash
rg -n "075-multirepo-repositories|db.changelog-master|include" backend/src/main/resources/db/changelog backend/src/main/resources
```

Expected: identify whether adding `076-remove-primary-repo.sql` is automatic or needs master YAML update.

- [ ] **Step 2: Create migration**

Create `backend/src/main/resources/db/changelog/076-remove-primary-repo.sql`:

```sql
-- liquibase formatted sql

-- changeset multirepo:076-01
ALTER TABLE project_repositories DROP COLUMN IF EXISTS primary_repo;

-- changeset multirepo:076-02
ALTER TABLE run_repositories DROP COLUMN IF EXISTS primary_repo;
```

If changelogs are explicitly listed, add the include next to the existing numbered changelogs:

```yaml
- include:
    file: db/changelog/076-remove-primary-repo.sql
```

- [ ] **Step 3: Update persistence tests**

In project and run repository persistence tests, remove builder calls:

```java
.primaryRepo(...)
```

Remove assertions:

```java
Assertions.assertTrue(repo.isPrimaryRepo());
Assertions.assertFalse(repo.isPrimaryRepo());
```

Replace ordering assertions with alias ordering:

```java
Assertions.assertEquals(List.of("api", "web"), repositories.stream()
        .map(ProjectRepositoryEntity::getAlias)
        .toList());
```

- [ ] **Step 4: Run persistence tests**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.adapters.persistence.project.ProjectRepositoryRefRepositoryTest" --tests "ru.hgd.sdlc.adapters.persistence.execution.RunRepositoryRepositoryTest"
```

Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/resources/db/changelog/076-remove-primary-repo.sql backend/src/main/resources/db/changelog/db.changelog-master.yaml backend/src/test/java/ru/hgd/sdlc/adapters/persistence/project/ProjectRepositoryRefRepositoryTest.java backend/src/test/java/ru/hgd/sdlc/adapters/persistence/execution/RunRepositoryRepositoryTest.java
git commit -m "refactor(db): drop primary repository columns"
```

---

### Task 7: Update frontend project repository editing

**Files:**
- Modify: `frontend/src/pages/Projects.jsx`
- Modify: `frontend/src/pages/ProjectSettings.jsx`

- [ ] **Step 1: Update repository normalization in `Projects.jsx`**

Replace first-row forced alias logic:

```js
const derivedAlias = index === 0
  ? MAIN_REPOSITORY_ALIAS
  : deriveRepositoryAlias(repoUrl);
alias: (index === 0 ? MAIN_REPOSITORY_ALIAS : repository?.alias?.trim() || derivedAlias),
```

with:

```js
const derivedAlias = deriveRepositoryAlias(repoUrl) || MAIN_REPOSITORY_ALIAS;
alias: (repository?.alias?.trim() || derivedAlias),
```

Replace primary lookup:

```js
const primaryRepository = repositories.find((repository) => repository.alias === MAIN_REPOSITORY_ALIAS) || repositories[0];
```

with:

```js
const legacyMirrorRepository = repositories[0];
```

Use:

```js
repo_url: legacyMirrorRepository?.repo_url,
default_branch: legacyMirrorRepository?.default_branch || 'main',
```

- [ ] **Step 2: Update project settings repository form**

In `ProjectSettings.jsx`, replace the same normalization logic with:

```js
const derivedAlias = deriveRepositoryAlias(repoUrl) || MAIN_REPOSITORY_ALIAS;
return {
  alias: repository?.alias?.trim() || derivedAlias,
  repo_url: repoUrl,
  default_branch: repository?.default_branch?.trim() || 'main',
};
```

Change:

```jsx
<Input disabled={index === 0} placeholder="alias" />
```

to:

```jsx
<Input placeholder="alias" />
```

Change the repository help text to:

```jsx
extra="The first row is used for legacy project defaults. Aliases are derived from URL when left blank."
```

- [ ] **Step 3: Update URL blur alias derivation**

Remove the first-row skip:

```js
if (index === 0) {
  return;
}
```

Keep:

```js
if (!currentAlias) {
  form.setFieldValue(['repositories', field.name, 'alias'], deriveRepositoryAlias(event.target.value));
}
```

- [ ] **Step 4: Run frontend build**

Run:

```bash
cd frontend && npm run build
```

Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add frontend/src/pages/Projects.jsx frontend/src/pages/ProjectSettings.jsx
git commit -m "ui(project): allow editable repository aliases"
```

---

### Task 8: Update frontend launch payload and alias mapping

**Files:**
- Modify: `frontend/src/utils/repositoryLaunch.js`
- Modify: `frontend/src/utils/flowRepositoryAliases.js`
- Modify: `frontend/src/pages/RunLaunch.jsx`
- Test: `frontend/src/utils/flowRepositoryAliases.test.mjs`
- Test: `frontend/src/pages/RunLaunch.test.jsx`

- [ ] **Step 1: Write failing payload tests**

Add to `frontend/src/utils/flowRepositoryAliases.test.mjs`:

```js
import assert from 'node:assert/strict';
import { buildRepositoryLaunchPayload } from './repositoryLaunch.js';

it('does not force main for multirepo launch payload', () => {
  const flow = {
    multirepository: true,
    nodes: [
      { id: 'ai', expected_mutations: [{ scope: 'project', path: 'api:src/App.java' }] },
    ],
  };
  const project = {
    repositories: [
      { alias: 'hgsdlc', repo_url: 'git@example.com:org/hgsdlc.git', default_branch: 'main' },
      { alias: 'api', repo_url: 'git@example.com:org/api.git', default_branch: 'main' },
    ],
  };

  const payload = buildRepositoryLaunchPayload({
    flow,
    project,
    aliases: ['api'],
    repositoryAliasMapping: { api: 'api' },
  });

  assert.deepEqual(payload.repository_aliases, ['api']);
  assert.deepEqual(payload.repository_alias_mapping, { api: 'api' });
});
```

- [ ] **Step 2: Run failing frontend tests**

Run:

```bash
cd frontend && npm test -- --runInBand frontend/src/utils/flowRepositoryAliases.test.mjs
```

If the project has no `npm test`, run:

```bash
cd frontend && node --test frontend/src/utils/flowRepositoryAliases.test.mjs
```

Expected: FAIL because current payload forces `main`.

- [ ] **Step 3: Update `repositoryLaunch.js`**

Change `repositoryAliasOptions` to stop disabling main:

```js
export function repositoryAliasOptions(project) {
  return projectRepositories(project).map((repository) => ({
    value: repository.alias,
    label: repository.alias,
  }));
}
```

Change `buildRepositoryLaunchPayload`:

```js
export function buildRepositoryLaunchPayload({ flow, project, aliases, repositoryAliasMapping }) {
  const selectedAliases = (Array.isArray(aliases) ? aliases : [])
    .map((alias) => String(alias || '').trim())
    .filter(Boolean);
  if (!isMultirepositoryFlow(flow)) {
    return selectedAliases.length > 0 ? { repository_aliases: selectedAliases } : {};
  }
  const availableAliases = new Set(repositoryAliases(project));
  const flowAliases = extractFlowRepositoryAliases(flow);
  const defaultAliases = flowAliases.length > 0 ? flowAliases : repositoryAliases(project);
  const uniqueAliases = Array.from(new Set((selectedAliases.length > 0 ? selectedAliases : defaultAliases)
    .filter((alias) => availableAliases.has(alias))));
  const mapping = repositoryAliasMapping
    || buildRepositoryAliasMapping({ flowAliases, selectedAliases: uniqueAliases })
    || {};
  return {
    repository_aliases: uniqueAliases,
    repository_alias_mapping: mapping,
  };
}
```

- [ ] **Step 4: Update `flowRepositoryAliases.js`**

Change:

```js
.filter((alias) => alias && alias !== 'main')
```

to:

```js
.filter(Boolean)
```

Change context-only calculation:

```js
const contextOnlyAliases = normalizedSelectedAliases
  .filter((alias) => !mappedTargets.has(alias));
```

Change `selectedNonPrimaryAliases` property to `selectedAliases` only or keep compatibility:

```js
selectedNonPrimaryAliases: normalizedSelectedAliases,
```

- [ ] **Step 5: Update `RunLaunch.jsx` flow filtering**

Replace:

```js
const multiRepositorySelection = aliases.some((alias) => alias && alias !== 'main');
return !multiRepositorySelection || Boolean(flow?.multirepository);
```

with:

```js
const multiRepositorySelection = aliases.filter(Boolean).length > 1;
return !multiRepositorySelection || Boolean(flow?.multirepository);
```

Before launch, single-flow validation is enforced by backend. Keep frontend `canLaunch` requiring selected aliases length greater than zero.

- [ ] **Step 6: Run frontend tests and build**

Run:

```bash
cd frontend && node --test frontend/src/utils/flowRepositoryAliases.test.mjs
cd frontend && npm run build
```

Expected: PASS.

- [ ] **Step 7: Commit**

```bash
git add frontend/src/utils/repositoryLaunch.js frontend/src/utils/flowRepositoryAliases.js frontend/src/pages/RunLaunch.jsx frontend/src/utils/flowRepositoryAliases.test.mjs frontend/src/pages/RunLaunch.test.jsx
git commit -m "ui(runtime): remove main repository launch special case"
```

---

### Task 9: Clean up tests and compile errors from primary removal

**Files:**
- Modify all files returned by `rg -n "primaryRepo|primary_repo|isPrimaryRepo|primary\\(\\)" backend/src/main/java backend/src/test/java frontend/src`

- [ ] **Step 1: Find remaining references**

Run:

```bash
rg -n "primaryRepo|primary_repo|isPrimaryRepo|primary\\(\\)" backend/src/main/java backend/src/test/java frontend/src
```

Expected remaining references only in migration `076-remove-primary-repo.sql` or old SQL migration comments. Any Java/JS reference must be removed.

- [ ] **Step 2: Fix Java builders and constructors**

For each builder call like:

```java
RunRepositoryEntity.builder()
        .alias("api")
        .primaryRepo(false)
        .build()
```

remove:

```java
.primaryRepo(false)
```

For each `new RunRepositoryWorkspace(...)`, remove the final boolean argument.

- [ ] **Step 3: Fix assertions**

Replace assertions about primary with assertions about explicit alias selection. Example:

```java
Assertions.assertTrue(repositories.stream().anyMatch(repo -> "api".equals(repo.getAlias())));
```

For first-selected legacy mirrors:

```java
Assertions.assertEquals("api", repositories.getFirst().getAlias());
```

- [ ] **Step 4: Compile backend tests**

Run:

```bash
cd backend && ./gradlew compileTestJava
```

Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java backend/src/test/java frontend/src
git commit -m "test: update repository tests for explicit selection"
```

---

### Task 10: Full verification and documentation

**Files:**
- Modify: `docs/aidlc/flows/README.md` or `docs/onboarding/developer-onboarding.md`
- Existing: `docs/superpowers/specs/2026-07-12-remove-primary-repo-design.md`
- Existing: `docs/superpowers/plans/2026-07-12-remove-primary-repo.md`

- [ ] **Step 1: Add documentation note**

Add this note to `docs/aidlc/flows/README.md`:

```markdown
## Repository aliases and runtime paths

Repository aliases are safe folder names and are unique within a project. Existing projects may use the legacy alias `main`, but `main` is not required for new projects.

Single-repository flows use ordinary project paths in flow YAML. At run creation, the runtime requires exactly one selected repository and stores snapshot paths as `<selectedAlias>/path`.

Multirepository flows use `alias:path` in flow YAML. At run creation, flow aliases are mapped to selected project repository aliases and stored in the run snapshot as `<selectedAlias>/path`.
```

- [ ] **Step 2: Run backend full suite**

Run:

```bash
cd backend && ./gradlew test
```

Expected: PASS.

- [ ] **Step 3: Run frontend production build**

Run:

```bash
cd frontend && npm run build
```

Expected: PASS.

- [ ] **Step 4: Final reference scan**

Run:

```bash
rg -n "primaryRepo|primary_repo|isPrimaryRepo|primary\\(\\)" backend/src/main/java backend/src/test/java frontend/src
```

Expected: no Java/JS references. SQL references may remain only in old migration `075` and new migration `076`.

- [ ] **Step 5: Commit**

```bash
git add docs/aidlc/flows/README.md docs/superpowers/specs/2026-07-12-remove-primary-repo-design.md docs/superpowers/plans/2026-07-12-remove-primary-repo.md
git commit -m "docs: describe explicit repository selection"
```

---

## Execution Notes

- Do not remove the existing migration behavior that inserts existing projects as alias `main`; old projects must keep that alias.
- Do not introduce a hidden replacement for primary through alias sorting. Single-flow launch must explicitly select one repository.
- `runs.target_branch` and `runs.base_head_sha` remain legacy mirror fields. New per-repository consumers must use `run_repositories.target_branch` and `run_repositories.base_head_sha`.
- If a test fixture needs a default repository for old runs without `run_repositories`, use legacy alias `main`.

## Final Acceptance Criteria

- [ ] `project_repositories.primary_repo` is absent from current entity mappings and dropped by migration.
- [ ] `run_repositories.primary_repo` is absent from current entity mappings and dropped by migration.
- [ ] Existing projects migrated by changelog 075 still get alias `main`.
- [ ] New projects can use a single alias like `hgsdlc` without alias `main`.
- [ ] Single-flow launch with zero repositories fails.
- [ ] Single-flow launch with two repositories fails.
- [ ] Single-flow launch with one selected repository stores snapshot paths as `<selectedAlias>/path`.
- [ ] Multirepo launch does not force-select `main`.
- [ ] Runtime workspace roots are still `runRoot/<alias>`.
- [ ] Legacy runs without `run_repositories` still use `main` fallback.
- [ ] `cd backend && ./gradlew test` passes.
- [ ] `cd frontend && npm run build` passes.
