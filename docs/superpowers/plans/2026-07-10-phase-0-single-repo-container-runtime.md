# Phase 0 Single-Repo Container Runtime Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Move the current single-repository runtime into a container layout where the git repository lives under `runRoot/main`, runtime state lives under `runRoot/.hgsdlc`, and existing flows keep working through automatic primary-repository path resolution.

**Architecture:** This phase deliberately does not add multiple repositories, database layout flags, repository catalog fields, `write_repos`, or `context_repos`. It does add the public `multirepository` boolean to the flow contract as a phase-0 compatibility marker for path normalization, while runtime still executes only the single primary repository. Project-scope paths without a repository prefix still resolve to the primary repository, persisted run flow snapshots are normalized to workspace-relative `main/...` project paths, and gate payloads split code changes from git diff and run-scope changes from filesystem snapshots.

**Tech Stack:** Java 21, Spring Boot, JPA/Hibernate where existing entities are touched, JUnit 5/Mockito/Testcontainers, existing HG SDLC runtime services.

---

## Scope

Phase-0 changes only this:

```text
Before:
  runRoot/
    .git/
    .hgsdlc/
    AGENTS.md
    .codex/
    src/

After:
  runRoot/
    .hgsdlc/
    AGENTS.md
    .codex/
    main/
      .git/
      src/
```

No linked repositories. No project repository catalog. No `run_repositories` table. No `workspace_layout_version`. No `write_repos`. No `context_repos`. The only flow-contract addition in phase-0 is `multirepository`, defaulting to `false`.

## Compatibility Rules

Existing flow path:

```yaml
expected_mutations:
  - scope: project
    path: src/main/java/App.java
```

resolves to:

```text
runRoot/main/src/main/java/App.java
```

Explicit phase-0 path:

```yaml
expected_mutations:
  - scope: project
    path: main/src/main/java/App.java
```

also resolves to:

```text
runRoot/main/src/main/java/App.java
```

At run creation, phase-0 normalizes persisted `flow_snapshot` project-scope paths to workspace-relative `main/...` values. Runtime path services still accept both old unprefixed paths and explicit `main/...` paths; the normalized snapshot gives UI/review code a stable workspace path vocabulary.

Run scope remains under `.hgsdlc`:

```yaml
produced_artifacts:
  - scope: run
    path: report.md
```

resolves to:

```text
runRoot/.hgsdlc/nodes/{nodeId}/attempt-{attemptNo}/report.md
```

## On-Disk Compatibility For Existing Workspaces

No DB flag is introduced, but already-created old workspaces must not become unreadable.

Compatibility detector:

```text
if runRoot/main/.git exists:
  projectRoot = runRoot/main
else if runRoot/.git exists:
  projectRoot = runRoot
else:
  projectRoot = runRoot/main
```

New checkouts always go to `runRoot/main`.

This lets existing active/debug runs continue to be viewed, while all newly prepared workspaces use the new container shape.

## Migration For Recent Existing Workspaces

The compatibility detector is a safety net, not the preferred steady state for recently used workspaces. Add a dry-run-first migration script that converts existing root-git workspaces into the phase-0 container shape:

```text
old:
  runRoot/.git
  runRoot/.hgsdlc
  runRoot/src

new:
  runRoot/.hgsdlc
  runRoot/main/.git
  runRoot/main/src
```

The script must be conservative:

- migrate only workspaces where `runRoot/.git` exists and `runRoot/main/.git` does not exist;
- refuse to run if both `runRoot/.git` and `runRoot/main/.git` exist;
- support `--dry-run` as default;
- support explicit `--run-id` and `--limit` options;
- create a manifest before moving files;
- never delete data;
- skip workspaces with active lock files or running process markers if such markers exist;
- preserve `.hgsdlc` at container root;
- move the git working tree, including `.git`, into `main/`;
- move known runtime-owned agent folders back to container root if they were moved with the repo.

## Phase-0 Deliverables

- [ ] New workspaces clone the primary repo into `runRoot/main`.
- [ ] Existing recent root-git workspaces can be migrated to `runRoot/main` by an explicit dry-run-first script.
- [ ] `.hgsdlc`, agent rules and agent config are materialized under `runRoot`, outside git.
- [ ] AI and command nodes execute with CWD `runRoot`.
- [ ] `{{PROJECT_ROOT}}` remains the actual repo root, now `runRoot/main`.
- [ ] Existing project-scope flow paths without `main/` still work.
- [ ] Project-scope paths with explicit `main/` also work.
- [ ] Flow schema/model/API exposes `multirepository` as the phase-0 path-normalization marker.
- [ ] Persisted run `flow_snapshot` normalizes project-scope paths to workspace-relative `main/...`.
- [ ] Gate payload separates:
  - code changes: git diff from `runRoot/main`;
  - run-scope changes: filesystem snapshot from `runRoot/.hgsdlc`.
- [ ] Commit/publish no longer needs `.hgsdlc` exclusions for new workspaces.

---

# File Responsibility Map

## Workspace Paths

- `backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/result/FlowModel.java`
- `backend/src/main/resources/schemas/flow.schema.json`
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/catalog/workflow/FlowResponse.java`
  - Expose `multirepository` as the phase-0 flow contract marker; default remains `false`.

- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspacePaths.java`
  - Define container root, run scope root, primary repo root, agent working directory.
  - Keep old on-disk workspaces readable via filesystem detection.

- Create `backend/src/main/java/ru/hgd/sdlc/application/execution/support/FlowSnapshotPathNormalizer.java`
  - Normalize project-scope paths in persisted run flow snapshots to workspace-relative `main/...`.
  - Leave runtime path compatibility in `ProjectWorkspacePathResolver`, so old unprefixed flow definitions still launch.

- Create `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ProjectWorkspacePathResolution.java`
  - Value object for resolved project path.

- Create `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ProjectWorkspacePathResolver.java`
  - Resolves project-scope paths with automatic `main` prefix.

## Bootstrap And Agent Runtime

- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java`
  - Clone into `runRoot/main`.
  - Create `.hgsdlc` at `runRoot/.hgsdlc`.
  - Materialize project rules at `runRoot/AGENTS.md` or corresponding agent rules file.
  - Materialize agent settings at `runRoot/.{agent}/settings.json`.
  - Remove new-workspace need for `.hgsdlc` git exclude and `.gitignore` runtime visibility hacks.

- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/WorkBranchService.java`
  - Continue accepting explicit project root path. The caller passes `runRoot/main`.

- `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java`
  - Accept separate `projectRoot` and `workingRoot`.
  - Write agent scaffolding to `workingRoot`.
  - Keep `{{PROJECT_ROOT}}` pointing at repo root.

- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java`
  - Use `workingRoot = runRoot` for process CWD.

- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionService.java`
  - Use `workingRoot = runRoot` for command process CWD.
  - Do not implicitly wrap shell commands in `cd main`; commands that need repo CWD must opt in.

## Migration Script

- Create `backend/src/main/resources/runtime/scripts/migrate-single-repo-workspaces-to-container.sh`
  - Dry-run-first migration for recent root-git workspaces.
  - Moves git working tree into `main/`.
  - Keeps `.hgsdlc` in container root.
  - Writes migration manifest to `.hgsdlc/migrations/phase-0-container-layout.json`.

- Create `docs/runtime/phase-0-workspace-migration.md`
  - Operator instructions, dry-run examples and rollback notes.

## Artifact And Mutation Paths

- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ArtifactPathResolver.java`
  - Use `ProjectWorkspacePathResolver` for project-scope produced artifacts, artifact refs and mutation candidate paths.

- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ArtifactMaterializer.java`
  - Continue using `ArtifactPathResolver`, but update persisted path/workspace path expectations if needed.

- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/NodeExecutionSupportService.java`
  - No direct path policy; verify calls still route through artifact services.

## Gate And Delta

- Create `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunScopeSnapshotService.java`
  - Snapshot `.hgsdlc` before/after or at gate time.
  - Compute run-scope file deltas without git.

- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/GatePayloadBuilder.java`
  - Keep `git_changes` from git review.
  - Add `run_scope_changes` from filesystem snapshot.

- `backend/src/main/java/ru/hgd/sdlc/application/execution/result/GateDiffResult.java`
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
  - Expose `is_binary` and `too_large` for gate file diff responses, including `.hgsdlc/...` run-scope files.

- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunGitReviewCore.java`
  - Use repo root `runRoot/main`.
  - Include `workspace_path = main/{path}` in change entries if adding that field in phase-0.

- `backend/src/main/java/ru/hgd/sdlc/application/execution/result/GitChangeEntry.java`
  - Optional but recommended: add `repoSlug="main"` and `workspacePath="main/{path}"` now, because multirepo will need it later.

## Commit / Publish / Cleanup

- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunBranchSyncService.java`
  - Operates on `resolveProjectRoot(run)`, which now resolves to `runRoot/main`.
  - Remove `.hgsdlc` exclude for new workspaces if command is safe for old detected workspaces.

- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CheckpointService.java`
  - Uses `resolveProjectRoot(run)`, now repo root.

- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RevisitWorkspaceService.java`
  - Uses repo root for git reset/clean; run scope remains outside repo.

- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/HumanTakeoverService.java`
  - Completes takeover through the same approval commit/audit lifecycle used by normal gate approval.

## Quarantine

- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineService.java`
  - Keep for old root-git workspaces and for repo-owned agent files that may still be generated inside `main/`.
  - For new phase-0 workspaces, runtime-owned `.hgsdlc`, `.codex`, `.claude`, `.qwen`, `.gigacode` and platform rules are outside the git repo, so quarantine should normally become a no-op.
  - Do not delete the service in phase-0; narrow its activation condition and add tests proving it is bypassed for container layout.

## Tests

- `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunWorkspaceBootstrapTest.java`
- `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunLifecycleServiceTest.java`
- `backend/src/test/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionServiceTest.java`
- `backend/src/test/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionServiceTest.java`
- `backend/src/test/java/ru/hgd/sdlc/runtime/application/AgentPromptBuilderTest.java`
- `backend/src/test/java/ru/hgd/sdlc/runtime/application/HumanTakeoverServiceTest.java`
- `backend/src/test/java/ru/hgd/sdlc/runtime/ExpectedMutationsGlobValidationTest.java`
- `backend/src/test/java/ru/hgd/sdlc/runtime/GlobProducedArtifactSnapshotTest.java`
- `backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunGitReviewCoreTest.java`
- `backend/src/test/java/ru/hgd/sdlc/runtime/application/service/GitReviewServiceRunScopeDiffTest.java`
- `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunPublishServiceTest.java`

---

# Task 1: Characterize Current Single-Repo Behavior

**Purpose:** Lock current behavior before changing layout so regressions are visible.

**Files:**

- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunWorkspaceBootstrapTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/ExpectedMutationsGlobValidationTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/GlobProducedArtifactSnapshotTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunGitReviewCoreTest.java`

- [ ] **Step 1: Add test proving current project path semantics**

```java
@Test
void projectScopePlainPathResolvesUnderCurrentProjectRoot() {
    RunEntity run = runEntity();

    Path resolved = runWorkspacePaths.resolvePath(run, "project", "src/App.java");

    assertEquals(runWorkspacePaths.resolveProjectRoot(run).resolve("src/App.java"), resolved);
}
```

- [ ] **Step 2: Add test proving project glob base is project root**

```java
@Test
void projectScopeGlobBaseIsCurrentProjectRoot() {
    RunEntity run = runEntity();
    NodeExecutionEntity execution = nodeExecution();

    Path base = runWorkspacePaths.resolveGlobBase(run, execution, "project");

    assertEquals(runWorkspacePaths.resolveProjectRoot(run), base);
}
```

- [ ] **Step 3: Add test proving git changes are repo-relative**

```java
@Test
void gitChangesReturnRepositoryRelativePaths() {
    write(projectRoot.resolve("src/App.java"), "changed");

    List<GitChangeEntry> changes = core.listGitChanges(run);

    assertTrue(changes.stream().anyMatch(change -> change.path().equals("src/App.java")));
}
```

- [ ] **Step 4: Run characterization tests**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.ExpectedMutationsGlobValidationTest" --tests "ru.hgd.sdlc.runtime.GlobProducedArtifactSnapshotTest" --tests "ru.hgd.sdlc.application.execution.service.RunGitReviewCoreTest"
```

Expected: all tests pass before implementation changes.

- [ ] **Step 5: Commit**

```bash
git add backend/src/test/java/ru/hgd/sdlc/runtime/application/RunWorkspaceBootstrapTest.java backend/src/test/java/ru/hgd/sdlc/runtime/ExpectedMutationsGlobValidationTest.java backend/src/test/java/ru/hgd/sdlc/runtime/GlobProducedArtifactSnapshotTest.java backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunGitReviewCoreTest.java
git commit -m "test(runtime): characterize single repo path semantics"
```

---

# Task 2: Introduce Container Path API

**Purpose:** Add the path vocabulary needed by the rest of phase-0 without changing checkout yet.

**Files:**

- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspacePaths.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunWorkspacePathsContainerTest.java`

- [ ] **Step 1: Add failing tests for new path methods**

```java
@Test
void containerPathsSeparateRunRootRunScopeAndPrimaryRepo() {
    RunEntity run = runEntityWithWorkspaceRoot(tempDir.resolve("run-1").toString());
    Path runRoot = runWorkspacePaths.resolveRunWorkspaceRoot(run);

    assertEquals(runRoot.resolve(".hgsdlc"), runWorkspacePaths.resolveRunScopeRoot(runRoot));
    assertEquals(runRoot.resolve("main"), runWorkspacePaths.resolvePrimaryRepositoryRoot(run));
    assertEquals(runRoot, runWorkspacePaths.resolveAgentWorkingDirectory(run));
}
```

```java
@Test
void projectRootUsesExistingRootGitForOldWorkspaceButMainForNewWorkspace() throws Exception {
    RunEntity run = runEntityWithWorkspaceRoot(tempDir.resolve("run-2").toString());
    Path runRoot = runWorkspacePaths.resolveRunWorkspaceRoot(run);
    Files.createDirectories(runRoot.resolve(".git"));

    assertEquals(runRoot, runWorkspacePaths.resolveProjectRoot(run));

    RunEntity newRun = runEntityWithWorkspaceRoot(tempDir.resolve("run-3").toString());
    assertEquals(
            runWorkspacePaths.resolveRunWorkspaceRoot(newRun).resolve("main"),
            runWorkspacePaths.resolveProjectRoot(newRun));
}
```

- [ ] **Step 2: Implement new methods in `RunWorkspacePaths`**

```java
public static final String PRIMARY_REPOSITORY_SLUG = "main";

public Path resolvePrimaryRepositoryRoot(RunEntity run) {
    return resolveRunWorkspaceRoot(run).resolve(PRIMARY_REPOSITORY_SLUG).toAbsolutePath().normalize();
}

public Path resolveAgentWorkingDirectory(RunEntity run) {
    return resolveRunWorkspaceRoot(run);
}

public Path resolveProjectRoot(RunEntity run) {
    Path runRoot = resolveRunWorkspaceRoot(run);
    Path containerPrimary = runRoot.resolve(PRIMARY_REPOSITORY_SLUG).toAbsolutePath().normalize();
    if (workspaceFs.exists(containerPrimary.resolve(".git"))) {
        return containerPrimary;
    }
    if (workspaceFs.exists(runRoot.resolve(".git"))) {
        return runRoot.toAbsolutePath().normalize();
    }
    return containerPrimary;
}

public Path resolveProjectScopeRoot(Path runWorkspaceRoot) {
    Path runRoot = runWorkspaceRoot.toAbsolutePath().normalize();
    Path containerPrimary = runRoot.resolve(PRIMARY_REPOSITORY_SLUG).toAbsolutePath().normalize();
    if (workspaceFs.exists(containerPrimary.resolve(".git"))) {
        return containerPrimary;
    }
    if (workspaceFs.exists(runRoot.resolve(".git"))) {
        return runRoot;
    }
    return containerPrimary;
}
```

Use the existing `WorkspaceFs workspaceFs` dependency already present in `RunWorkspacePaths`.

- [ ] **Step 3: Keep `resolveRunScopeRoot` unchanged**

```java
public Path resolveRunScopeRoot(Path runWorkspaceRoot) {
    return runWorkspaceRoot.resolve(".hgsdlc").toAbsolutePath().normalize();
}
```

- [ ] **Step 4: Run path tests**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunWorkspacePathsContainerTest"
```

Expected: tests pass.

- [ ] **Step 5: Run compile**

Run:

```bash
cd backend && ./gradlew compileJava
```

Expected: compile succeeds.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspacePaths.java backend/src/test/java/ru/hgd/sdlc/runtime/application/RunWorkspacePathsContainerTest.java
git commit -m "feat(runtime): add container workspace paths"
```

---

# Task 3: Add ProjectWorkspacePathResolver For Primary Repo Compatibility

**Purpose:** Keep old flow paths working after the primary repo moves under `main/`.

**Files:**

- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ProjectWorkspacePathResolution.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ProjectWorkspacePathResolver.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspacePaths.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/runtime/application/ProjectWorkspacePathResolverPhase0Test.java`

- [ ] **Step 1: Add resolution value object**

```java
package ru.hgd.sdlc.application.execution.support;

import java.nio.file.Path;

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

- [ ] **Step 2: Add failing resolver tests**

```java
@Test
void plainPathWithoutMainPrefixResolvesToPrimaryRepo() {
    ProjectWorkspacePathResolution result = resolver.resolveProjectPath(run, "src/App.java");

    assertEquals("main", result.repoSlug());
    assertEquals("src/App.java", result.repoRelativePath());
    assertEquals("main/src/App.java", result.workspacePath());
    assertFalse(result.explicitRepoPrefix());
    assertEquals(paths.resolveProjectRoot(run).resolve("src/App.java"), result.absolutePath());
}
```

```java
@Test
void plainPathWithMainPrefixResolvesToSamePrimaryRepoFile() {
    ProjectWorkspacePathResolution result = resolver.resolveProjectPath(run, "main/src/App.java");

    assertEquals("main", result.repoSlug());
    assertEquals("src/App.java", result.repoRelativePath());
    assertEquals("main/src/App.java", result.workspacePath());
    assertTrue(result.explicitRepoPrefix());
}
```

```java
@Test
void pathEscapeIsRejectedAfterPrefixRemoval() {
    RunStepService.NodeFailureException ex = assertThrows(
            RunStepService.NodeFailureException.class,
            () -> resolver.resolveProjectPath(run, "main/../secret.txt"));

    assertEquals("PATH_POLICY_VIOLATION", ex.getErrorCode());
}
```

```java
@Test
void globWithoutMainPrefixIsAllowedInPhase0AndTargetsPrimaryRepo() {
    ProjectWorkspacePathResolution result = resolver.resolveProjectGlob(run, "src/**/*.java");

    assertEquals("main", result.repoSlug());
    assertEquals("src/**/*.java", result.repoRelativePath());
    assertTrue(result.glob());
}
```

- [ ] **Step 3: Implement resolver**

```java
@Component
public class ProjectWorkspacePathResolver {
    private final RunWorkspacePaths paths;

    public ProjectWorkspacePathResolver(RunWorkspacePaths paths) {
        this.paths = paths;
    }

    public ProjectWorkspacePathResolution resolveProjectPath(RunEntity run, String rawPath) {
        return resolve(run, rawPath, false);
    }

    public ProjectWorkspacePathResolution resolveProjectGlob(RunEntity run, String rawPath) {
        return resolve(run, rawPath, true);
    }

    private ProjectWorkspacePathResolution resolve(RunEntity run, String rawPath, boolean glob) {
        String normalized = normalize(rawPath);
        boolean explicitMain = normalized.equals("main") || normalized.startsWith("main/");
        String repoRelative = explicitMain
                ? normalized.equals("main") ? "" : normalized.substring("main/".length())
                : normalized;
        if (repoRelative.isBlank()) {
            throw violation("Project path must point inside primary repository: " + rawPath);
        }
        Path repoRoot = paths.resolveProjectRoot(run);
        Path absolute = repoRoot.resolve(repoRelative).normalize();
        if (!absolute.startsWith(repoRoot)) {
            throw violation("Path escapes repository root: " + rawPath);
        }
        return new ProjectWorkspacePathResolution(
                rawPath,
                "main/" + repoRelative,
                "main",
                repoRoot,
                repoRelative,
                absolute,
                explicitMain,
                glob
        );
    }

    private String normalize(String rawPath) {
        String value = TextUtil.trimToNull(rawPath);
        if (value == null) {
            throw violation("Path is required");
        }
        if (Path.of(value).isAbsolute()) {
            throw violation("Absolute path is forbidden: " + value);
        }
        String normalized = Path.of(value.replace('\\', '/')).normalize().toString().replace('\\', '/');
        if (normalized.equals("..") || normalized.startsWith("../")) {
            throw violation("Path escapes repository root: " + value);
        }
        return normalized;
    }

    private RunStepService.NodeFailureException violation(String message) {
        return new RunStepService.NodeFailureException("PATH_POLICY_VIOLATION", message, false);
    }
}
```

- [ ] **Step 4: Add convenience methods to `RunWorkspacePaths`**

Keep existing method names but delegate project scope through resolver only in later tasks. Do not inject resolver into `RunWorkspacePaths` to avoid circular dependency.

- [ ] **Step 5: Run resolver tests**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.ProjectWorkspacePathResolverPhase0Test"
```

Expected: tests pass.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/ProjectWorkspacePathResolution.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/ProjectWorkspacePathResolver.java backend/src/test/java/ru/hgd/sdlc/runtime/application/ProjectWorkspacePathResolverPhase0Test.java
git commit -m "feat(runtime): resolve primary repository workspace paths"
```

---

# Task 3.5: Add Dry-Run Migration Script For Existing Root-Git Workspaces

**Purpose:** Convert recent existing workspaces from `runRoot/.git` to `runRoot/main/.git` explicitly, instead of relying only on compatibility fallback.

**Files:**

- Create: `backend/src/main/resources/runtime/scripts/migrate-single-repo-workspaces-to-container.sh`
- Create: `docs/runtime/phase-0-workspace-migration.md`
- Create: `backend/src/test/java/ru/hgd/sdlc/runtime/support/Phase0WorkspaceMigrationScriptTest.java`

- [ ] **Step 1: Add script contract tests**

```java
@Test
void migrationScriptDefaultsToDryRun() throws Exception {
    ProcessResult result = runScript(workspaceRoot);

    assertEquals(0, result.exitCode());
    assertTrue(result.stdout().contains("DRY RUN"));
    assertTrue(Files.exists(runRoot.resolve(".git")));
    assertFalse(Files.exists(runRoot.resolve("main/.git")));
}
```

```java
@Test
void migrationScriptMovesRootGitWorkspaceIntoMainWhenApplyIsPassed() throws Exception {
    createOldWorkspace(runRoot);

    ProcessResult result = runScript(workspaceRoot, "--apply", "--run-id", runId.toString());

    assertEquals(0, result.exitCode());
    assertFalse(Files.exists(runRoot.resolve(".git")));
    assertTrue(Files.exists(runRoot.resolve("main/.git")));
    assertTrue(Files.exists(runRoot.resolve(".hgsdlc")));
    assertTrue(Files.exists(runRoot.resolve(".hgsdlc/migrations/phase-0-container-layout.json")));
}
```

```java
@Test
void migrationScriptRefusesAmbiguousWorkspaceWithBothRootGitAndMainGit() throws Exception {
    Files.createDirectories(runRoot.resolve(".git"));
    Files.createDirectories(runRoot.resolve("main/.git"));

    ProcessResult result = runScript(workspaceRoot, "--apply", "--run-id", runId.toString());

    assertNotEquals(0, result.exitCode());
    assertTrue(result.stderr().contains("both root .git and main/.git"));
}
```

- [ ] **Step 2: Create script with explicit options**

```bash
#!/usr/bin/env bash
set -euo pipefail

APPLY=0
WORKSPACE_ROOT=""
RUN_ID=""
LIMIT=""

usage() {
  cat <<'USAGE'
Usage:
  migrate-single-repo-workspaces-to-container.sh --workspace-root PATH [--run-id UUID] [--limit N] [--apply]

Default mode is dry-run. Pass --apply to move files.
USAGE
}
```

Supported options:

```text
--workspace-root PATH   required
--run-id UUID           optional, migrate only one workspace
--limit N               optional, process at most N workspaces
--apply                 perform migration; omitted means dry-run
--help                  print usage
```

- [ ] **Step 3: Implement candidate detection**

```bash
is_candidate() {
  local run_root="$1"
  [[ -d "$run_root/.git" && ! -d "$run_root/main/.git" ]]
}

is_ambiguous() {
  local run_root="$1"
  [[ -d "$run_root/.git" && -d "$run_root/main/.git" ]]
}
```

- [ ] **Step 4: Implement migration manifest**

Manifest path:

```text
runRoot/.hgsdlc/migrations/phase-0-container-layout.json
```

Manifest content:

```json
{
  "version": 1,
  "migration": "phase-0-container-layout",
  "run_root": "/absolute/path",
  "started_at": "2026-07-10T00:00:00Z",
  "mode": "apply",
  "actions": [
    {"action": "mkdir", "path": "main"},
    {"action": "move", "from": ".git", "to": "main/.git"},
    {"action": "move", "from": "src", "to": "main/src"}
  ]
}
```

The script can write JSON with careful `printf`; do not require `jq`.

- [ ] **Step 5: Implement move rules**

For each old `runRoot` candidate:

```text
1. mkdir -p runRoot/.hgsdlc/migrations
2. mkdir runRoot/.phase0-migration-main
3. move all entries except these container-owned paths into .phase0-migration-main:
   - .hgsdlc
   - .phase0-migration-main
4. mv .phase0-migration-main main
5. if main/.codex exists and runRoot/.codex does not exist, mv main/.codex runRoot/.codex
6. same for .claude, .qwen, .gigacode, .cursor
7. if main/AGENTS.md exists and git -C main ls-files --error-unmatch AGENTS.md fails, move it to runRoot/AGENTS.md if root file does not exist
8. same for CLAUDE.md
```

Rationale for AGENTS/CLAUDE:

- If tracked by repo, keep inside `main`.
- If untracked platform-generated, move to container root.
- If unsure, keep inside `main` and write a warning to manifest.

- [ ] **Step 6: Add rollback notes, not automatic rollback**

Document manual rollback:

```text
If migration was applied and no new run activity happened:
  mv runRoot/main/* runRoot/
  mv runRoot/main/.git runRoot/.git
  rmdir runRoot/main

Do not rollback after node execution because new runtime may have written container-root files.
```

No automatic rollback command in phase-0; it is too risky.

- [ ] **Step 7: Add docs**

`docs/runtime/phase-0-workspace-migration.md` must include:

```markdown
# Phase 0 Workspace Migration

## Dry run

backend/src/main/resources/runtime/scripts/migrate-single-repo-workspaces-to-container.sh \
  --workspace-root /path/to/workspaces \
  --limit 20

## Apply one run

backend/src/main/resources/runtime/scripts/migrate-single-repo-workspaces-to-container.sh \
  --workspace-root /path/to/workspaces \
  --run-id <uuid> \
  --apply

## Safety

The script refuses ambiguous workspaces.
The script writes a manifest before moving files.
The script never deletes migrated data.
```

- [ ] **Step 8: Run script tests**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.support.Phase0WorkspaceMigrationScriptTest"
```

Expected: tests pass.

- [ ] **Step 9: Commit**

```bash
git add backend/src/main/resources/runtime/scripts/migrate-single-repo-workspaces-to-container.sh docs/runtime/phase-0-workspace-migration.md backend/src/test/java/ru/hgd/sdlc/runtime/support/Phase0WorkspaceMigrationScriptTest.java
git commit -m "chore(runtime): add phase 0 workspace migration script"
```

---

# Task 4: Bootstrap New Runs Into `runRoot/main`

**Purpose:** New workspaces use the container layout.

**Files:**

- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunWorkspaceBootstrapTest.java`

- [ ] **Step 1: Add failing bootstrap test**

```java
@Test
void prepareWorkspaceClonesRepositoryIntoMainAndKeepsRuntimeMetadataAtContainerRoot() {
    RunEntity run = runEntity();

    bootstrap.ensureWorkspacePrepared(run);

    Path runRoot = paths.resolveRunWorkspaceRoot(run);
    assertFalse(Files.exists(runRoot.resolve(".git")));
    assertTrue(Files.exists(runRoot.resolve("main/.git")));
    assertTrue(Files.exists(runRoot.resolve(".hgsdlc")));
    assertTrue(Files.exists(runRoot.resolve(".hgsdlc/nodes")));
}
```

- [ ] **Step 2: Add failing audit/path test**

```java
@Test
void checkoutAuditUsesMainAsProjectRoot() {
    bootstrap.ensureWorkspacePrepared(run);

    AuditEventEntity event = auditRepository.findByRunIdAndEventType(run.getId(), "checkout_finished").getFirst();

    assertTrue(event.getPayloadJson().contains("/main"));
}
```

Adapt repository/helper names to existing test infrastructure in `RunWorkspaceBootstrapTest`.

- [ ] **Step 3: Change `ensureWorkspacePrepared` to compute roots**

```java
Path runWorkspaceRoot = runWorkspacePaths.resolveRunWorkspaceRoot(run);
Path projectRoot = runWorkspacePaths.resolvePrimaryRepositoryRoot(run);
Path runScopeRoot = runWorkspacePaths.resolveRunScopeRoot(runWorkspaceRoot);
workspaceFs.createDirectories(runWorkspaceRoot);
workspaceFs.createDirectories(runScopeRoot);
```

Important: use `resolvePrimaryRepositoryRoot(run)` for checkout target, not compatibility `resolveProjectRoot(run)`, because new runs must always checkout into `main/`.

- [ ] **Step 4: Clone into `projectRoot`**

Keep the existing call:

```java
CommandResult checkoutResult = workBranchService.runGitCheckout(run, projectRoot);
String baseHeadSha = workBranchService.readGitHead(run, projectRoot);
```

Now `projectRoot` is `runRoot/main`.

- [ ] **Step 5: Materialize project rules at container root**

Change:

```java
materializeProjectRules(run, project, projectRoot);
```

to:

```java
materializeProjectRules(run, project, runWorkspaceRoot);
```

Reason: rules file is agent/runtime guidance and must sit in agent CWD.

- [ ] **Step 6: Stop patching `.git/info/exclude` and `.gitignore` for new workspaces**

Remove or guard these calls for container checkouts:

```java
ensureRuntimeMetadataIgnored(projectRoot);
ensureRuntimeNodeVisibilityInGitIgnore(projectRoot);
```

Use on-disk compatibility if old workspace already has `.git` at root:

```java
if (workspacePort.exists(runWorkspaceRoot.resolve(".git"))) {
    ensureRuntimeMetadataIgnored(runWorkspaceRoot);
    ensureRuntimeNodeVisibilityInGitIgnore(runWorkspaceRoot);
}
```

For new workspaces, do nothing: `.hgsdlc` is not inside `main/`.

- [ ] **Step 7: Ensure runtime directories stay under run root**

Keep:

```java
workspaceFs.createDirectories(runScopeRoot.resolve("context"));
workspaceFs.createDirectories(runScopeRoot.resolve("nodes"));
workspaceFs.createDirectories(runWorkspacePaths.resolveRuntimeLogsRoot(run));
```

- [ ] **Step 8: Run bootstrap tests**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunWorkspaceBootstrapTest"
```

Expected: bootstrap tests pass.

- [ ] **Step 9: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java backend/src/test/java/ru/hgd/sdlc/runtime/application/RunWorkspaceBootstrapTest.java
git commit -m "feat(runtime): checkout primary repository under main"
```

---

# Task 5: Run Agents And Commands From Container Root

**Purpose:** Agent sees `main/` as a child folder and runtime files as siblings outside git.

**Files:**

- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionService.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/CodexCodingAgentStrategyTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/ClaudeCodingAgentStrategyTest.java`

- [ ] **Step 1: Add failing AI execution test**

```java
@Test
void aiNodeRunsFromContainerRootAndKeepsProjectRootAsMain() {
    service.execute(stepService, run, aiNode, execution);

    assertEquals(paths.resolveRunWorkspaceRoot(run), capturedProcessWorkingDirectory());
    assertEquals(paths.resolvePrimaryRepositoryRoot(run), capturedMaterializationRequest().projectRoot());
    assertEquals(paths.resolveRunWorkspaceRoot(run), capturedMaterializationRequest().workingRoot());
}
```

- [ ] **Step 2: Add `workingRoot` to `CodingAgentPort.MaterializationRequest`**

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

- [ ] **Step 3: Materialize agent files under working root**

In `CodingAgentPort.materializeWorkspace`, change:

```java
Path root = projectRoot.resolve("." + codingAgent());
```

to:

```java
Path workingRoot = request.workingRoot();
Path root = workingRoot.resolve("." + codingAgent());
```

Keep command template substitution:

```java
{{PROJECT_ROOT}} -> projectRoot.toString()
```

- [ ] **Step 4: Return working root as invocation CWD**

```java
return new AgentInvocationContext(
        workingRoot,
        command,
        promptPath,
        skillsRoot,
        stdoutPath,
        stderrPath,
        promptPackage
);
```

- [ ] **Step 5: Update `AiNodeExecutionService`**

```java
Path projectRoot = runWorkspacePaths.resolveProjectRoot(run);
Path workingRoot = runWorkspacePaths.resolveAgentWorkingDirectory(run);

quarantineWorkspace(run, projectRoot);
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

- [ ] **Step 6: Update `CommandNodeExecutionService`**

Where command working directory is currently project root, change to:

```java
Path workingDirectory = runWorkspacePaths.resolveAgentWorkingDirectory(run);
```

Do not wrap the shell command in an implicit `cd main`. Existing flows that need repository-relative shell execution must say so explicitly, for example `cd main && ./gradlew test` or paths prefixed with `main/`. Keep project-root path resolution for project-scope file policies.

- [ ] **Step 7: Run focused tests**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.AiNodeExecutionServiceTest" --tests "ru.hgd.sdlc.application.execution.service.CommandNodeExecutionServiceTest" --tests "ru.hgd.sdlc.adapters.plugin.agent.CodexCodingAgentStrategyTest" --tests "ru.hgd.sdlc.adapters.plugin.agent.ClaudeCodingAgentStrategyTest"
```

Expected: tests pass.

- [ ] **Step 8: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionService.java backend/src/test/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionServiceTest.java backend/src/test/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionServiceTest.java backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/CodexCodingAgentStrategyTest.java backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/ClaudeCodingAgentStrategyTest.java
git commit -m "feat(runtime): run nodes from workspace container"
```

---

# Task 6: Route Project-Scope Artifacts And Mutations Through Resolver

**Purpose:** Existing flow paths continue to work after repo moves to `main/`; explicit `main/...` paths also work.

**Files:**

- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ArtifactPathResolver.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ArtifactMaterializer.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/NodeExecutionSupportService.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/ExpectedMutationsGlobValidationTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/GlobProducedArtifactSnapshotTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/GlobArtifactRefDbResolutionTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/LiteralProducedArtifactUnchangedTest.java`

- [ ] **Step 1: Inject resolver into `ArtifactPathResolver`**

```java
private final ProjectWorkspacePathResolver projectWorkspacePathResolver;

public ArtifactPathResolver(
        RunWorkspacePaths runWorkspacePaths,
        WorkspaceFs workspaceFs,
        ExecutionNodeExecutionRepository nodeExecutionRepository,
        WorkspacePort workspacePort,
        ExecutionArtifactVersionRepository artifactVersionRepository,
        ProjectWorkspacePathResolver projectWorkspacePathResolver
) {
    ...
    this.projectWorkspacePathResolver = projectWorkspacePathResolver;
}
```

- [ ] **Step 2: Update produced project artifact path resolution**

Change:

```java
return runWorkspacePaths.resolvePath(run, scopeRaw, fileName);
```

to:

```java
return projectWorkspacePathResolver.resolveProjectPath(run, fileName).absolutePath();
```

inside the `scope=project` branch.

- [ ] **Step 3: Update project artifact refs**

For non-glob project refs:

```java
return projectWorkspacePathResolver.resolveProjectPath(run, fileName).absolutePath();
```

For glob project refs:

```java
ProjectWorkspacePathResolution resolvedGlob =
        projectWorkspacePathResolver.resolveProjectGlob(run, fileName);
return resolveArtifactRefGlobMatch(resolvedGlob.repoRoot(), resolvedGlob.repoRelativePath());
```

- [ ] **Step 4: Update DB glob matching**

Change DB glob matching base from `projectRoot` to resolved repo root:

```java
ProjectWorkspacePathResolution resolvedGlob =
        projectWorkspacePathResolver.resolveProjectGlob(run, relativeGlobPattern);
return resolveDbGlobMatches(runId, nodeId, resolvedGlob.repoRoot(), resolvedGlob.repoRelativePath());
```

- [ ] **Step 5: Update expected mutation candidate paths**

For plain path:

```java
return List.of(projectWorkspacePathResolver.resolveProjectPath(
        run,
        requirement.getPath()).absolutePath());
```

For glob:

```java
ProjectWorkspacePathResolution resolvedGlob =
        projectWorkspacePathResolver.resolveProjectGlob(run, requirement.getPath());
if (requirement.getNodeId() != null && !requirement.getNodeId().isBlank()) {
    return resolveDbGlobMatches(run.getId(), requirement.getNodeId(), resolvedGlob.repoRoot(), resolvedGlob.repoRelativePath());
}
return resolveGlobMatches(resolvedGlob.repoRoot(), resolvedGlob.repoRelativePath());
```

- [ ] **Step 6: Add tests for old paths**

```java
@Test
void existingProjectProducedArtifactPathFindsFileUnderMain() {
    write(runRoot.resolve("main/build/report.json"), "{}");

    Path resolved = artifactPathResolver.resolveProducedArtifactPath(run, execution, "project", "build/report.json");

    assertEquals(runRoot.resolve("main/build/report.json"), resolved);
}
```

- [ ] **Step 7: Add tests for explicit main paths**

```java
@Test
void explicitMainProjectProducedArtifactPathFindsSameFile() {
    write(runRoot.resolve("main/build/report.json"), "{}");

    Path resolved = artifactPathResolver.resolveProducedArtifactPath(run, execution, "project", "main/build/report.json");

    assertEquals(runRoot.resolve("main/build/report.json"), resolved);
}
```

- [ ] **Step 8: Run artifact/mutation tests**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.ExpectedMutationsGlobValidationTest" --tests "ru.hgd.sdlc.runtime.GlobProducedArtifactSnapshotTest" --tests "ru.hgd.sdlc.runtime.GlobArtifactRefDbResolutionTest" --tests "ru.hgd.sdlc.runtime.LiteralProducedArtifactUnchangedTest"
```

Expected: tests pass.

- [ ] **Step 9: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/ArtifactPathResolver.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/ArtifactMaterializer.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/NodeExecutionSupportService.java backend/src/test/java/ru/hgd/sdlc/runtime/ExpectedMutationsGlobValidationTest.java backend/src/test/java/ru/hgd/sdlc/runtime/GlobProducedArtifactSnapshotTest.java backend/src/test/java/ru/hgd/sdlc/runtime/GlobArtifactRefDbResolutionTest.java backend/src/test/java/ru/hgd/sdlc/runtime/LiteralProducedArtifactUnchangedTest.java
git commit -m "feat(runtime): resolve project artifacts under primary repository"
```

---

# Task 7: Add Run-Scope Filesystem Snapshot Delta

**Purpose:** Gate can show run-scope changes without relying on git diff over `.hgsdlc`.

**Files:**

- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunScopeSnapshotService.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/RunScopeChangeEntry.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/GatePayloadBuilder.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/GateDiffResult.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/GitReviewService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunScopeSnapshotServiceTest.java`
- Modify/Create: `backend/src/test/java/ru/hgd/sdlc/runtime/application/service/GitReviewServiceRunScopeDiffTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/HumanApprovalNodeExecutorTest.java`

- [ ] **Step 1: Add run-scope change record**

```java
package ru.hgd.sdlc.application.execution.result;

public record RunScopeChangeEntry(
        String path,
        String status,
        long sizeBytes,
        String checksum
) {}
```

- [ ] **Step 2: Add snapshot service**

```java
@Component
public class RunScopeSnapshotService {
    private final RunWorkspacePaths runWorkspacePaths;
    private final WorkspacePort workspacePort;
    private final WorkspaceFs workspaceFs;

    public List<RunScopeChangeEntry> listRunScopeChanges(RunEntity run) {
        Path runRoot = runWorkspacePaths.resolveRunWorkspaceRoot(run);
        Path runScopeRoot = runWorkspacePaths.resolveRunScopeRoot(runRoot);
        if (!workspacePort.exists(runScopeRoot)) {
            return List.of();
        }
        return listFiles(runScopeRoot).stream()
                .filter(path -> !workspacePort.isDirectory(path))
                .map(path -> toChange(runScopeRoot, path))
                .sorted(Comparator.comparing(RunScopeChangeEntry::path))
                .toList();
    }
}
```

Phase-0 can use current state as a "snapshot" for gate payload, not persisted before/after yet. This is enough to stop using git for run scope. If exact before/after is required later, add persisted snapshot JSON on node execution.

- [ ] **Step 3: Exclude noisy runtime files**

Filter out:

```text
.hgsdlc/logs/**
.hgsdlc/nodes/**/agent.stdout.log
.hgsdlc/nodes/**/agent.stderr.log
.hgsdlc/nodes/**/prompt.md
```

Include produced/human files and `step-summary.json` only if current UI needs it. Start with produced/human files to avoid huge gate payloads.

- [ ] **Step 4: Add tests**

```java
@Test
void listRunScopeChangesReturnsProducedArtifactsAndSkipsLogs() {
    write(runRoot.resolve(".hgsdlc/nodes/n1/attempt-1/report.md"), "report");
    write(runRoot.resolve(".hgsdlc/nodes/n1/attempt-1/agent.stdout.log"), "logs");

    List<RunScopeChangeEntry> changes = service.listRunScopeChanges(run);

    assertTrue(changes.stream().anyMatch(change -> change.path().equals("nodes/n1/attempt-1/report.md")));
    assertFalse(changes.stream().anyMatch(change -> change.path().endsWith("agent.stdout.log")));
}
```

- [ ] **Step 5: Add run-scope changes to gate payload**

In `GatePayloadBuilder.appendGitSummaryPayload` or a new method:

```java
List<RunScopeChangeEntry> runScopeChanges = runScopeSnapshotService.listRunScopeChanges(run);
payload.put("run_scope_changes", runScopeChanges.stream().map(entry -> jsonPayloads.mapOf(
        "path", entry.path(),
        "status", entry.status(),
        "size_bytes", entry.sizeBytes(),
        "checksum", entry.checksum()
)).toList());
```

Keep `git_changes` as code changes only.

- [ ] **Step 6: Add run-scope gate file diff flags**

Gate file diff responses for `.hgsdlc/...` paths must use the same guard contract as the internal code editor:

```java
public record GateDiffResult(
        UUID gateId,
        UUID runId,
        String path,
        String patch,
        String originalContent,
        String modifiedContent,
        boolean binary,
        boolean tooLarge
) {}
```

REST response fields:

```java
@JsonProperty("is_binary") boolean binary,
@JsonProperty("too_large") boolean tooLarge
```

Rules:

- text run-scope file: `is_binary=false`, `too_large=false`, `modified_content` contains content;
- large run-scope file over the gate diff content limit: `is_binary=false`, `too_large=true`, content fields empty;
- binary run-scope file: `is_binary=true`, `too_large=false`, content fields empty.

Add tests covering text, large and binary `.hgsdlc/...` gate file reads.

- [ ] **Step 7: Run tests**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunScopeSnapshotServiceTest" --tests "ru.hgd.sdlc.runtime.application.service.GitReviewServiceRunScopeDiffTest" --tests "ru.hgd.sdlc.runtime.HumanApprovalNodeExecutorTest"
```

Expected: tests pass.

- [ ] **Step 8: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunScopeSnapshotService.java backend/src/main/java/ru/hgd/sdlc/application/execution/result/RunScopeChangeEntry.java backend/src/main/java/ru/hgd/sdlc/application/execution/result/GateDiffResult.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/GatePayloadBuilder.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/GitReviewService.java backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java backend/src/test/java/ru/hgd/sdlc/runtime/application/RunScopeSnapshotServiceTest.java backend/src/test/java/ru/hgd/sdlc/runtime/application/service/GitReviewServiceRunScopeDiffTest.java backend/src/test/java/ru/hgd/sdlc/runtime/HumanApprovalNodeExecutorTest.java
git commit -m "feat(runtime): report run scope changes from filesystem"
```

---

# Task 8: Adjust Git Review And Gate Code Delta To `main`

**Purpose:** Git review must diff the actual repo root under `runRoot/main`, not the container.

**Files:**

- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunGitReviewCore.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/GitReviewService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/GitChangeEntry.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunGitReviewCoreTest.java`
- Modify: `frontend/src/utils/codeReview.js` only if frontend assumes path has no workspace path.

- [ ] **Step 1: Add `workspacePath` to `GitChangeEntry`**

```java
public record GitChangeEntry(
        String path,
        String workspacePath,
        String status,
        int added,
        int removed,
        boolean binary,
        boolean produced
) {}
```

If changing constructor call sites is too wide for phase-0, add overloaded factory methods or update all call sites in the same task.

- [ ] **Step 2: Update mapping**

For every git change:

```java
String repoRelativePath = tracked.path();
String workspacePath = "main/" + repoRelativePath;
new GitChangeEntry(repoRelativePath, workspacePath, status, added, removed, binary, produced);
```

- [ ] **Step 3: Keep git commands rooted in project root**

Ensure `resolveProjectRoot(run)` now returns `runRoot/main` for new workspaces and old root for old on-disk workspaces.

- [ ] **Step 4: Add REST field**

```java
public record GitChangeResponse(
        @JsonProperty("path") String path,
        @JsonProperty("workspace_path") String workspacePath,
        @JsonProperty("status") String status,
        @JsonProperty("added") int added,
        @JsonProperty("removed") int removed,
        @JsonProperty("is_binary") boolean binary,
        @JsonProperty("produced") boolean produced
) {}
```

- [ ] **Step 5: Add test**

```java
@Test
void gitChangeIncludesWorkspacePathUnderMain() {
    write(runRoot.resolve("main/src/App.java"), "changed");

    List<GitChangeEntry> changes = core.listGitChanges(run);

    GitChangeEntry app = changes.stream()
            .filter(change -> change.path().equals("src/App.java"))
            .findFirst()
            .orElseThrow();
    assertEquals("main/src/App.java", app.workspacePath());
}
```

- [ ] **Step 6: Run tests**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.RunGitReviewCoreTest" --tests "ru.hgd.sdlc.runtime.RuntimeApiContractTest"
```

Expected: tests pass.

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunGitReviewCore.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/GitReviewService.java backend/src/main/java/ru/hgd/sdlc/application/execution/result/GitChangeEntry.java backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunGitReviewCoreTest.java
git commit -m "feat(runtime): expose main workspace paths for code changes"
```

---

# Task 9: Adjust Branch Sync, Checkpoint, Revisit And Publish

**Purpose:** Git lifecycle operates only inside `runRoot/main`; `.hgsdlc` is outside and should not be part of git operations.

**Files:**

- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunBranchSyncService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CheckpointService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RevisitWorkspaceService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/GateApproveCommitService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/HumanTakeoverService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/execution/support/GateApproveCommitServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/HumanTakeoverServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunPublishServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/CheckpointServiceQuarantineTest.java`

- [ ] **Step 1: Keep all git working directories as `resolveProjectRoot(run)`**

Verify every command still does:

```java
git -C runWorkspacePaths.resolveProjectRoot(run)
```

For new workspaces this is `runRoot/main`.

- [ ] **Step 2: Simplify add/clean for new layout**

Change:

```java
git add -A -- . :(top,exclude).hgsdlc/**
git clean -fd -e .hgsdlc/
```

to:

```java
git add -A -- .
git clean -fd
```

But preserve old on-disk compatibility if `resolveProjectRoot(run)` equals `resolveRunWorkspaceRoot(run)`:

```java
boolean oldRootRepo = runWorkspacePaths.resolveProjectRoot(run).equals(runWorkspacePaths.resolveRunWorkspaceRoot(run));
if (oldRootRepo) {
    // keep existing exclude behavior
} else {
    // use simple commands
}
```

- [ ] **Step 3: Add test that `.hgsdlc` is not committed**

```java
@Test
void handoffCommitDoesNotSeeRunScopeMetadataOutsideRepository() {
    write(runRoot.resolve(".hgsdlc/nodes/n1/attempt-1/report.md"), "run artifact");
    write(runRoot.resolve("main/src/App.java"), "code");

    String sha = service.createHandoffSnapshotCommitIfNeeded(run, gate, "ok", "user");

    assertNotNull(sha);
    assertFalse(gitShowNameOnly(runRoot.resolve("main"), sha).contains(".hgsdlc"));
}
```

- [ ] **Step 4: Align human takeover completion with approval git lifecycle**

Ending takeover may create the approval snapshot commit and emit `GATE_APPROVED` audit before `HUMAN_TAKEOVER_COMPLETED`. This is in phase-0 scope because takeover review and approval must use the same `runRoot/main` git lifecycle as normal gate approval.

Add/keep tests proving:

- takeover completion uses `GateApproveCommitService` against `resolveProjectRoot(run)`;
- approval audit is emitted before takeover completion audit;
- `.hgsdlc` remains outside the approval commit for container workspaces.

- [ ] **Step 5: Run lifecycle tests**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.support.GateApproveCommitServiceTest" --tests "ru.hgd.sdlc.runtime.application.HumanTakeoverServiceTest" --tests "ru.hgd.sdlc.runtime.application.RunPublishServiceTest" --tests "ru.hgd.sdlc.runtime.application.CheckpointServiceQuarantineTest"
```

Expected: tests pass.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunBranchSyncService.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/CheckpointService.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/RevisitWorkspaceService.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/GateApproveCommitService.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/HumanTakeoverService.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java backend/src/test/java/ru/hgd/sdlc/application/execution/support/GateApproveCommitServiceTest.java backend/src/test/java/ru/hgd/sdlc/runtime/application/HumanTakeoverServiceTest.java backend/src/test/java/ru/hgd/sdlc/runtime/application/RunPublishServiceTest.java backend/src/test/java/ru/hgd/sdlc/runtime/application/CheckpointServiceQuarantineTest.java
git commit -m "refactor(runtime): run git lifecycle inside primary repository"
```

---

# Task 10: End-To-End Phase-0 Regression

**Purpose:** Verify the full single-repo container runtime works and existing flows do not need edits.

**Files:**

- Create: `backend/src/test/java/ru/hgd/sdlc/runtime/SingleRepoContainerRuntimeIntegrationTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/support/RuntimeIntegrationTestBase.java` if helper methods are needed.

- [ ] **Step 1: Add integration test flow using old project paths**

```yaml
nodes:
  - id: implement
    type: command
    command_engine: shell
    command_spec:
      command: "mkdir -p main/src && printf 'changed\n' > main/src/App.java && printf 'run artifact\n' > .hgsdlc/nodes/implement/attempt-1/report.md"
    expected_mutations:
      - scope: project
        path: src/App.java
    produced_artifacts:
      - scope: run
        path: report.md
    on_success:
      transition: review

  - id: review
    type: human_approval
    gate_kind: code_review
```

If command node already runs from `runRoot`, command writes through `main/src/App.java`; expected mutation still uses old `src/App.java`.

- [ ] **Step 2: Assert workspace shape**

```java
assertFalse(Files.exists(runRoot.resolve(".git")));
assertTrue(Files.exists(runRoot.resolve("main/.git")));
assertTrue(Files.exists(runRoot.resolve(".hgsdlc")));
```

- [ ] **Step 3: Assert gate contains code and run-scope deltas**

```java
GateInstanceEntity gate = gateRepository.findCurrentByRunId(run.getId()).orElseThrow();
JsonNode payload = objectMapper.readTree(gate.getPayloadJson());

assertTrue(payload.get("git_changes").toString().contains("src/App.java"));
assertTrue(payload.get("run_scope_changes").toString().contains("report.md"));
```

- [ ] **Step 4: Add explicit main path test**

Use a second flow or second expected mutation:

```yaml
expected_mutations:
  - scope: project
    path: main/src/App.java
```

Assert it resolves to the same file.

- [ ] **Step 5: Run integration test**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.SingleRepoContainerRuntimeIntegrationTest"
```

Expected: tests pass.

- [ ] **Step 6: Run broader runtime tests**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.*" --tests "ru.hgd.sdlc.application.execution.*"
```

Expected: tests pass or only unrelated pre-existing failures appear.

- [ ] **Step 7: Commit**

```bash
git add backend/src/test/java/ru/hgd/sdlc/runtime/SingleRepoContainerRuntimeIntegrationTest.java backend/src/test/java/ru/hgd/sdlc/runtime/support/RuntimeIntegrationTestBase.java
git commit -m "test(runtime): cover single repo container layout"
```

---

# Task 10.5: Narrow Agent Workspace Quarantine To Legacy Root-Git Workspaces

**Purpose:** Quarantine should not keep treating runtime-owned files as if they live inside the git repository after phase-0. For new container workspaces, runtime files are outside `main/`, so quarantine should normally be a no-op.

**Files:**

- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/AgentWorkspaceQuarantineServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/CheckpointServiceQuarantineTest.java`

- [ ] **Step 1: Add test proving quarantine is bypassed for container layout**

```java
@Test
void quarantineIsNoopWhenProjectRootIsMainAndRuntimeFilesAreOutsideRepository() {
    Path runRoot = tempDir.resolve("run");
    Path projectRoot = runRoot.resolve("main");
    createGitRepo(projectRoot);
    write(runRoot.resolve(".hgsdlc/nodes/n1/attempt-1/prompt.md"), "prompt");
    write(runRoot.resolve(".codex/settings.json"), "{}");

    service.quarantineCurrentAgentWorkspace(run, projectRoot);

    assertTrue(Files.exists(runRoot.resolve(".hgsdlc/nodes/n1/attempt-1/prompt.md")));
    assertTrue(Files.exists(runRoot.resolve(".codex/settings.json")));
    assertFalse(Files.exists(projectRoot.resolve(".hgsdlc")));
    assertFalse(Files.exists(projectRoot.resolve(".codex")));
}
```

- [ ] **Step 2: Add test proving old root-git workspace still uses quarantine**

```java
@Test
void quarantineStillHandlesLegacyRootGitWorkspace() {
    Path runRoot = tempDir.resolve("legacy-run");
    createGitRepo(runRoot);
    write(runRoot.resolve(".hgsdlc/nodes/n1/attempt-1/prompt.md"), "prompt");

    service.quarantineCurrentAgentWorkspace(run, runRoot);

    assertTrue(Files.exists(runRoot.resolve(".hgsdlc/quarantine/quarantine.json")));
}
```

- [ ] **Step 3: Add layout check helper**

In `AgentWorkspaceQuarantineService`:

```java
private boolean runtimeOwnedPathsCanBeInsideRepository(Path projectRoot) {
    if (projectRoot == null) {
        return false;
    }
    Path parent = projectRoot.getParent();
    if (parent != null && projectRoot.getFileName() != null
            && "main".equals(projectRoot.getFileName().toString())
            && workspacePort.exists(parent.resolve(".hgsdlc"))) {
        return false;
    }
    return true;
}
```

This is intentionally filesystem-based, not DB-flag-based.

- [ ] **Step 4: Short-circuit quarantine methods for container layout**

At the start of methods that move/delete/restore runtime-owned paths:

```java
if (!runtimeOwnedPathsCanBeInsideRepository(projectRoot)) {
    return;
}
```

Apply to:

- `quarantineCurrentAgentWorkspace`
- `restoreForPublish`
- `restoreBestEffort`
- any helper that deletes `.hgsdlc`, `.codex`, `.claude`, `.qwen`, `.gigacode`, `.cursor` from project root.

- [ ] **Step 5: Keep quarantine class in phase-0**

Do not delete `AgentWorkspaceQuarantineService`.

Reasons:

- old root-git workspaces may still exist before migration;
- some agent/plugin may still accidentally materialize runtime-owned files inside `main`;
- checkpoint tests still cover legacy behavior;
- removing quarantine is a later cleanup after phase-0 has proven stable.

- [ ] **Step 6: Run quarantine tests**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.AgentWorkspaceQuarantineServiceTest" --tests "ru.hgd.sdlc.runtime.application.CheckpointServiceQuarantineTest"
```

Expected: tests pass.

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineService.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java backend/src/test/java/ru/hgd/sdlc/runtime/application/AgentWorkspaceQuarantineServiceTest.java backend/src/test/java/ru/hgd/sdlc/runtime/application/CheckpointServiceQuarantineTest.java
git commit -m "refactor(runtime): bypass quarantine for container workspaces"
```

---

# Task 11: Documentation And Handoff To Full Multirepo

**Purpose:** Make phase-0 behavior explicit and prepare the next multirepo phase.

**Files:**

- Create: `docs/runtime/phase-0-single-repo-container-runtime.md`
- Modify: `docs/superpowers/plans/2026-07-10-multirepo-runtime-container-layout.md`

- [ ] **Step 1: Add phase-0 runtime doc**

```markdown
# Phase 0 Single-Repo Container Runtime

## Layout

runRoot/
  .hgsdlc/
  AGENTS.md
  .codex/
  main/
    .git/

## Compatibility

scope: project path src/App.java resolves to main/src/App.java.
scope: project path main/src/App.java resolves to main/src/App.java.
Persisted run flow snapshots normalize project-scope paths to main/... .
The flow API/schema includes multirepository as the phase-0 normalization marker; runtime remains single-primary-repo.

## Gate File Diff Contract

Run-scope gate file diff responses include is_binary and too_large.
When either flag is true, content fields are empty.

## Gate Deltas

Code changes come from git diff in main/.
Run-scope changes come from filesystem snapshots under .hgsdlc/.

## Human Takeover

Ending takeover may create the approval commit and approval audit before HUMAN_TAKEOVER_COMPLETED.

## Next Multirepo Phase

Additional repositories can be added as siblings:
backend/
frontend/
analytics/
```

- [ ] **Step 2: Update multirepo plan dependency**

At the top of `docs/superpowers/plans/2026-07-10-multirepo-runtime-container-layout.md`, add:

```markdown
> Depends on Phase 0: `docs/superpowers/plans/2026-07-10-phase-0-single-repo-container-runtime.md`.
> Phase 0 establishes container layout with a single primary repository in `main/`.
```

- [ ] **Step 3: Run markdown sanity check**

Run:

```bash
git diff --check
```

Expected: no whitespace errors.

- [ ] **Step 4: Commit**

```bash
git add docs/runtime/phase-0-single-repo-container-runtime.md docs/superpowers/plans/2026-07-10-multirepo-runtime-container-layout.md
git commit -m "docs(runtime): document phase 0 container layout"
```

---

# Final Verification For Phase-0

Run:

```bash
cd backend && ./gradlew test
```

Expected: backend test suite passes.

Run:

```bash
cd frontend && npm run build
```

Expected: frontend production build passes. Frontend changes may be minimal in phase-0, but build should still be checked because REST response shape may add `workspace_path`.

Manual workspace inspection after a local run:

```text
{workspaceRoot}/{runId}/
  .hgsdlc/
  AGENTS.md
  .codex/ or .claude/
  main/
    .git/
```

Manual behavior checks:

- Existing flow with `scope: project, path: src/...` succeeds.
- Explicit flow with `scope: project, path: main/src/...` succeeds.
- Gate shows code changes from `main`.
- Gate shows run-scope files from `.hgsdlc` without relying on git.
- Publish commit does not include `.hgsdlc`, agent settings, prompt files or logs.

---

# Phase-0 Acceptance Criteria

- [ ] No DB layout flag is introduced.
- [ ] No linked-repository, repository-catalog, `write_repos`, or `context_repos` flow fields are introduced.
- [ ] `multirepository` exists in flow schema/model/API as the phase-0 path-normalization marker and defaults to `false`.
- [ ] New run checkout target is `runRoot/main`.
- [ ] `runRoot` is not a git repository for new runs.
- [ ] `.hgsdlc` is under `runRoot/.hgsdlc`.
- [ ] Agent rules and agent config are under `runRoot`, not under `runRoot/main`.
- [ ] AI process CWD is `runRoot`.
- [ ] Command process CWD is `runRoot`.
- [ ] Command instructions are not implicitly wrapped in `cd main`.
- [ ] `{{PROJECT_ROOT}}` points to `runRoot/main`.
- [ ] `scope: project, path: src/App.java` resolves to `runRoot/main/src/App.java`.
- [ ] `scope: project, path: main/src/App.java` resolves to `runRoot/main/src/App.java`.
- [ ] Persisted run `flow_snapshot` project paths are normalized to workspace-relative `main/...`.
- [ ] Code gate git diff uses `runRoot/main`.
- [ ] Run-scope gate delta is derived from filesystem snapshot under `.hgsdlc`.
- [ ] Run-scope gate file diff responses expose `is_binary` and `too_large`; guarded content is empty.
- [ ] Human takeover completion uses the same approval commit/audit lifecycle as normal gate approval.
- [ ] Existing old on-disk workspaces with `.git` directly under `runRoot` remain readable.
- [ ] `cd backend && ./gradlew test` passes.
- [ ] `cd frontend && npm run build` passes.
