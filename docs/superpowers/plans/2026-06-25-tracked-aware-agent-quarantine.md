# Tracked-Aware Agent Quarantine Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Исправить quarantine runtime agent-директорий так, чтобы tracked файлы (`.qwen`, `.claude`, `.codex`, `.gigacode`) временно убирались на время запуска, но гарантированно восстанавливались перед любым git snapshot/publish и не попадали в checkpoint/publish как удаления или runtime-артефакты.

**Architecture:** В `AgentWorkspaceQuarantineService` вводится tracked-aware manifest и явное переключение между двумя представлениями workspace: `runtime-view` (видит только runtime-owned agent files) и `git-clean-view` (видит восстановленные tracked agent files и не содержит runtime-owned файлов). `CheckpointService` и `RunPublishService` больше не работают напрямую с agent-path; они требуют `git-clean-view` перед `git add`/`git commit`/`git write-tree`, а quarantine-сервис дополнительно валидирует, что по agent-path нет diff перед snapshot.

**Tech Stack:** Spring Boot / Java 21, JUnit 5, Mockito, локальные temp git repos в backend unit/integration-style tests.

---

## Scope Check

Подсистемы связаны одним инвариантом исполнения runtime workspace: bootstrap quarantine, checkpoint snapshot, publish snapshot и guard-тесты. Разбивать на отдельные планы не требуется.

## File Structure And Responsibilities

- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CheckpointService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineServiceTest.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/application/execution/support/CheckpointServiceQuarantineTest.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunPublishServiceQuarantineTest.java`
- Docs: `docs/superpowers/plans/2026-06-25-tracked-aware-agent-quarantine.md` (этот файл)

---

### Task 1: Introduce Tracked-Aware Quarantine Manifest

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineService.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineServiceTest.java`

- [ ] **Step 1: Write failing quarantine test for tracked file restore contract**

```java
@Test
void quarantineTrackedAgentDirectoryRestoresTrackedFilesInsteadOfTreatingRuntimeViewAsRestored() throws Exception {
    Path repo = initGitRepo();
    write(repo.resolve(".qwen/settings.json"), "{\"mode\":\"project\"}\n");
    write(repo.resolve(".qwen/skills/project-analysis/SKILL.md"), "tracked-skill\n");
    git(repo, "add", ".");
    git(repo, "commit", "-m", "seed");

    RunEntity run = qwenRun();
    AgentWorkspaceQuarantineService service = newService();

    service.quarantineCurrentAgentWorkspace(run, repo, "project_only");
    write(repo.resolve(".qwen/settings.json"), "{\"mode\":\"runtime\"}\n");

    service.prepareGitCleanView(run, repo);

    Assertions.assertEquals("{\"mode\":\"project\"}\n", Files.readString(repo.resolve(".qwen/settings.json")));
    Assertions.assertEquals("tracked-skill\n", Files.readString(repo.resolve(".qwen/skills/project-analysis/SKILL.md")));
}
```

- [ ] **Step 2: Run test to verify FAIL**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.support.AgentWorkspaceQuarantineServiceTest"`
Expected: FAIL because `prepareGitCleanView(...)` and tracked-aware manifest fields do not exist yet.

- [ ] **Step 3: Expand quarantine manifest to distinguish `TRACKED_ORIGINAL`, `UNTRACKED_ORIGINAL`, `RUNTIME_OWNED`**

```java
private static final String KIND_TRACKED_ORIGINAL = "TRACKED_ORIGINAL";
private static final String KIND_UNTRACKED_ORIGINAL = "UNTRACKED_ORIGINAL";
private static final String KIND_RUNTIME_OWNED = "RUNTIME_OWNED";

public static final class ManifestEntry {
    public String agent;
    public String kind;
    public String path;
    public String quarantinePath;
    public String state;
    public Boolean tracked;
}
```

```java
private boolean quarantineOriginalIfNeeded(
        Manifest manifest,
        Path projectRoot,
        String agent,
        Path relativePath,
        boolean tracked
) {
    String kind = tracked ? KIND_TRACKED_ORIGINAL : KIND_UNTRACKED_ORIGINAL;
    // move source path into .hgsdlc/quarantine/original/... and persist exact kind
}
```

- [ ] **Step 4: Add `prepareGitCleanView(...)` and `prepareRuntimeView(...)` APIs with strict restore semantics**

```java
public void prepareGitCleanView(RunEntity run, Path projectRoot) {
    String agent = resolveRunCodingAgent(run);
    deleteRuntimeOwnedPaths(projectRoot, agent);
    restoreTrackedOriginals(projectRoot, agent, true);
    assertAgentPathsCleanForGit(projectRoot, agent);
}

public void prepareRuntimeView(RunEntity run, Path projectRoot) {
    String agent = resolveRunCodingAgent(run);
    removeTrackedAgentPathsFromWorkspace(projectRoot, agent);
}
```

```java
private void restoreTrackedOriginals(Path projectRoot, String agent, boolean strict) {
    for (ManifestEntry entry : findEntries(manifest, agent, KIND_TRACKED_ORIGINAL)) {
        Path source = projectRoot.resolve(entry.quarantinePath).normalize();
        Path target = projectRoot.resolve(entry.path).normalize();
        if (!workspacePort.exists(source)) {
            throw new ValidationException("Missing tracked quarantine source for " + entry.path);
        }
        movePath(source, target);
        entry.state = STATE_RESTORED;
    }
}
```

- [ ] **Step 5: Tighten “restored” detection so existing runtime-created path is not accepted as original content**

```java
if (workspacePort.exists(target) && !workspacePort.exists(source)) {
    throw new ValidationException("Runtime path exists but tracked original is missing: " + entry.path);
}
```

- [ ] **Step 6: Run quarantine tests and verify PASS**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.support.AgentWorkspaceQuarantineServiceTest"`
Expected: PASS with tracked files restored byte-for-byte and runtime-written replacements removed before git-clean view.

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineService.java \
        backend/src/test/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineServiceTest.java

git commit -m "fix(runtime): track quarantine originals by git ownership"
```

### Task 2: Make Bootstrap Produce Runtime View Without Losing Tracked Originals

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineService.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineServiceTest.java`

- [ ] **Step 1: Write failing test for bootstrap sequence `quarantine -> runtime materialize -> runtime view`**

```java
@Test
void bootstrapMaterializesRuntimeSettingsWithoutLeavingTrackedFilesVisibleInRuntimeView() throws Exception {
    Path repo = initGitRepo();
    write(repo.resolve(".qwen/settings.json"), "{\"mode\":\"project\"}\n");
    git(repo, "add", ".");
    git(repo, "commit", "-m", "seed");

    AgentWorkspaceQuarantineService quarantine = newService();
    quarantine.quarantineCurrentAgentWorkspace(qwenRun(), repo, "project_only");
    Files.writeString(repo.resolve(".qwen/settings.json"), "{\"mode\":\"runtime\"}\n");

    Assertions.assertEquals("{\"mode\":\"runtime\"}\n", Files.readString(repo.resolve(".qwen/settings.json")));
    Assertions.assertFalse(Files.exists(repo.resolve(".hgsdlc/quarantine/original/.qwen/settings.json")));
}
```

- [ ] **Step 2: Run targeted test to verify FAIL**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.support.AgentWorkspaceQuarantineServiceTest"`
Expected: FAIL because tracked quarantine source is currently moved back too early or not preserved across runtime materialization.

- [ ] **Step 3: Update bootstrap to explicitly transition into runtime view after quarantine and before agent settings materialization**

```java
agentWorkspaceQuarantineService.quarantineCurrentAgentWorkspace(run, projectRoot, rulesPolicy);
agentWorkspaceQuarantineService.prepareRuntimeView(run, projectRoot);
ensureRuntimeMetadataIgnored(projectRoot);
ensureRuntimeNodeVisibilityInGitIgnore(projectRoot);
materializeAgentSettingsJson(run, projectRoot);
```

- [ ] **Step 4: Ensure runtime settings/skills are only registered as `RUNTIME_OWNED` and never mutate tracked-original manifest entries**

```java
public void registerRuntimeOwnedPath(RunEntity run, Path projectRoot, Path relativePath) {
    Manifest manifest = readManifest(projectRoot);
    upsertRuntimeOwnedEntry(manifest, resolveRunCodingAgent(run), relativePath);
    writeManifest(projectRoot, manifest);
}
```

- [ ] **Step 5: Keep `.git/info/exclude` as convenience only, not as correctness mechanism**

```java
// preserve ignore rule for runtime-generated agent dirs, but correctness now depends on prepareGitCleanView()
desiredManagedPatterns.add("." + runtimeAgent + "/");
```

- [ ] **Step 6: Run updated quarantine/bootstrap tests and verify PASS**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.support.AgentWorkspaceQuarantineServiceTest"`
Expected: PASS with runtime settings present only in runtime view while tracked originals remain stored in quarantine.

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java \
        backend/src/main/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineService.java \
        backend/src/test/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineServiceTest.java

git commit -m "fix(runtime): separate runtime and git-clean agent views"
```

### Task 3: Force Git-Clean View Before Checkpoint And Publish Snapshots

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CheckpointService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/application/execution/support/CheckpointServiceQuarantineTest.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunPublishServiceQuarantineTest.java`

- [ ] **Step 1: Write failing checkpoint test proving `.qwen` deletions do not enter hidden checkpoint commits**

```java
@Test
void checkpointSnapshotRestoresTrackedAgentFilesBeforeGitAdd() throws Exception {
    Path repo = seededTrackedQwenRepo();
    AgentWorkspaceQuarantineService quarantine = newService();
    quarantine.quarantineCurrentAgentWorkspace(qwenRun(), repo, "project_only");
    Files.writeString(repo.resolve(".qwen/settings.json"), "{\"mode\":\"runtime\"}\n");

    checkpointService.takePreAttemptCheckpoint(qwenRun(), execution);

    String patch = git(repo, "show", "--stat", execution.getCheckpointRef());
    Assertions.assertFalse(patch.contains(".qwen/settings.json"));
    Assertions.assertFalse(patch.contains("delete mode"));
}
```

- [ ] **Step 2: Run checkpoint/publish tests to verify FAIL**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.support.CheckpointServiceQuarantineTest" --tests "ru.hgd.sdlc.application.execution.service.RunPublishServiceQuarantineTest"`
Expected: FAIL because checkpoint and publish still call `git add -A` without preparing git-clean view first.

- [ ] **Step 3: Call `prepareGitCleanView(...)` immediately before checkpoint `git add -A`**

```java
agentWorkspaceQuarantineService.prepareGitCleanView(run, workingDirectory);
ensureGitCommandSuccess(
        "checkpoint add",
        runGitCommand(
                run,
                execution,
                "checkpoint_add",
                withTempIndex(tempIndexPath, List.of("git", "add", "-A", "--", ".", ":(top,exclude).hgsdlc/**")),
                workingDirectory,
                operationRoot
        )
);
```

- [ ] **Step 4: Call `prepareGitCleanView(...)` before final publish add/commit and fail hard on dirty agent-path**

```java
private String createFinalCommit(RunEntity run) {
    Path root = resolveProjectRoot(run);
    agentWorkspaceQuarantineService.prepareGitCleanView(run, root);
    runGitOrThrow(run, "final_add", List.of("git", "-C", root.toString(), "add", "-A", "--", ".", ":(top,exclude).hgsdlc/**"), "commit");
    // commit as before
}
```

```java
private void assertAgentPathsCleanForGit(Path projectRoot, String agent) {
    // run git status --porcelain -- .qwen/.claude/... for tracked agent root
    // throw ValidationException if any diff remains
}
```

- [ ] **Step 5: Add publish test for “runtime-owned skill exists in `.qwen`, final commit excludes it and preserves tracked originals”**

```java
Assertions.assertFalse(commitText.contains(".qwen/skills/openspec-archive@1.0/SKILL.md"));
Assertions.assertFalse(commitText.contains("D\t.qwen/settings.json"));
```

- [ ] **Step 6: Run checkpoint/publish tests and verify PASS**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.support.CheckpointServiceQuarantineTest" --tests "ru.hgd.sdlc.application.execution.service.RunPublishServiceQuarantineTest"`
Expected: PASS with checkpoint and publish commits free of `.qwen` deletions and free of runtime-owned agent files.

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/CheckpointService.java \
        backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java \
        backend/src/test/java/ru/hgd/sdlc/application/execution/support/CheckpointServiceQuarantineTest.java \
        backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunPublishServiceQuarantineTest.java

git commit -m "fix(runtime): restore tracked agent files before git snapshots"
```

### Task 4: Regression Sweep And Verification

**Files:**
- Test: `backend/src/test/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineServiceTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/execution/support/CheckpointServiceQuarantineTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunPublishServiceQuarantineTest.java`

- [ ] **Step 1: Add regression cases for all supported agent roots**

```java
@ParameterizedTest
@ValueSource(strings = {"qwen", "claude", "codex", "gigacode"})
void prepareGitCleanViewRestoresTrackedAgentRootsForEverySupportedAgent(String agent) {
    // seed tracked .<agent>/settings + runtime overwrite, then assert exact restore
}
```

- [ ] **Step 2: Add guard test for missing quarantine source to fail explicitly instead of silently marking restored**

```java
@Test
void prepareGitCleanViewFailsWhenTrackedOriginalWasLost() {
    ValidationException ex = Assertions.assertThrows(
            ValidationException.class,
            () -> service.prepareGitCleanView(qwenRun(), repo)
    );
    Assertions.assertTrue(ex.getMessage().contains("Missing tracked quarantine source"));
}
```

- [ ] **Step 3: Run focused backend suite**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.support.AgentWorkspaceQuarantineServiceTest" --tests "ru.hgd.sdlc.application.execution.support.CheckpointServiceQuarantineTest" --tests "ru.hgd.sdlc.application.execution.service.RunPublishServiceQuarantineTest"`
Expected: PASS for quarantine manifest, checkpoint snapshot and publish snapshot regressions.

- [ ] **Step 4: Run broader execution/publish smoke suite**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.*" --tests "ru.hgd.sdlc.application.execution.service.*"`
Expected: PASS with no regression in existing execution/publish behavior.

- [ ] **Step 5: Commit**

```bash
git add backend/src/test/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineServiceTest.java \
        backend/src/test/java/ru/hgd/sdlc/application/execution/support/CheckpointServiceQuarantineTest.java \
        backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunPublishServiceQuarantineTest.java

git commit -m "test(runtime): cover tracked agent quarantine regressions"
```

## Self-Review

- Spec coverage: план покрывает bootstrap quarantine, runtime materialization, checkpoint snapshot, final publish snapshot и regression tests для всех поддерживаемых agent roots.
- Placeholder scan: убраны абстрактные “restore somehow” шаги; в каждом task есть конкретный API/проверка/команда.
- Type consistency: везде используется одна терминология `prepareGitCleanView`, `prepareRuntimeView`, `TRACKED_ORIGINAL`, `UNTRACKED_ORIGINAL`, `RUNTIME_OWNED`.

