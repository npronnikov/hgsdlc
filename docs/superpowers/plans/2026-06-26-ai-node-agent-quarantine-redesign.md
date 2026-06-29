# AI Node Agent Quarantine Redesign Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace manifest-style mixed ownership quarantine with a strict `project view` / `runtime view` switch for AI nodes, while keeping command nodes fully outside quarantine and applying the same lifecycle contract to all supported coding agents.

**Architecture:** Move checkpoint creation ahead of any quarantine transition, then model quarantine as a bounded workspace view switch: hide project-owned agent paths, materialize node-local runtime paths, delete runtime paths, restore project-owned paths. Keep agent-specific path differences in one shared descriptor layer so `qwen`, `claude`, `gigacode`, and `codex` follow one ownership model instead of divergent logic.

**Tech Stack:** Java 21, Spring Boot runtime services, JUnit 5, Mockito, temp git repos, existing runtime integration tests.

---

## Scope Check

This plan covers one coherent runtime subsystem: AI-node workspace preparation, checkpoint timing, runtime cleanup, publish/restore, and command-node bypass. It should stay a single plan because the required invariants cut across these components and must land together.

## File Structure

- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CheckpointService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/AgentWorkspaceQuarantineServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/CheckpointServiceQuarantineTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunWorkspaceBootstrapTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunPublishServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionServiceTest.java`
- Consider modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeRegressionFlowTest.java`
- Reference: [2026-06-26-ai-node-agent-quarantine-redesign-design.md](/Users/nick/IdeaProjects/human-guided-development/docs/superpowers/specs/2026-06-26-ai-node-agent-quarantine-redesign-design.md)

## Implementation Notes For All Coding Agents

Every task below must avoid qwen-only branching unless it is confined to agent path descriptors. The lifecycle must be shared for:

- `qwen` => `.qwen`, `QWEN.md`, `AGENT.md`
- `claude` => `.claude`, `CLAUDE.md`, `AGENT.md`
- `gigacode` => `.gigacode`, `GIGACODE.md`, `AGENT.md`
- `codex` => `.codex`, `CODEX.md`, `AGENTS.md` / `AGENT.md`

If an implementation step introduces behavior that only works for one agent, that step is incomplete.

### Task 1: Replace Manifest State Machine With View-Switch Quarantine

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineService.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/AgentWorkspaceQuarantineServiceTest.java`

- [ ] **Step 1: Write failing tests for strict ownership switching**

Add or replace tests that prove:

- AI runtime never coexists with repo-owned agent root
- restoring repo-owned agent root does not depend on runtime-owned registration
- runtime cleanup deletes nested runtime skills before repo restore
- command-node bypass is not part of this service contract

Minimum cases to add:

```java
@Test
void restoreForPublishDeletesRuntimeRootThenRestoresRepoOwnedQwenTree() throws Exception

@Test
void runtimeSkillsNeverMixWithRepoOwnedSkillsUnderSameAgentRoot() throws Exception

@ParameterizedTest
@CsvSource({
        "qwen,.qwen,QWEN.md,AGENT.md",
        "claude,.claude,CLAUDE.md,AGENT.md",
        "gigacode,.gigacode,GIGACODE.md,AGENT.md",
        "codex,.codex,CODEX.md,AGENTS.md"
})
void quarantineLifecycleIsSharedAcrossAllSupportedAgents(...) throws Exception
```

- [ ] **Step 2: Run quarantine tests to verify failure against current manifest logic**

Run: `cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.AgentWorkspaceQuarantineServiceTest"`
Expected: FAIL because current service still depends on manifest entry kinds and runtime-owned registration.

- [ ] **Step 3: Refactor agent path resolution into a shared descriptor model**

In `AgentWorkspaceQuarantineService`, replace scattered switch logic with one descriptor record, for example:

```java
private record AgentPathDescriptor(
        String agentId,
        Path runtimeRoot,
        Path primaryMarkdown,
        List<Path> sharedMarkdown
) {}
```

Use it to derive:

- always-quarantined root directory
- policy-dependent markdown files
- agent-specific shared files

- [ ] **Step 4: Remove manifest state-kind logic and keep only quarantine metadata needed for restore**

Target shape:

```java
private static final class QuarantinedPath {
    public String agent;
    public String originalPath;
    public String quarantinePath;
}
```

Keep only enough metadata to restore project-owned paths. Do not retain runtime-owned registration APIs after this task.

- [ ] **Step 5: Implement four explicit operations in the quarantine service**

Expose or rename methods around these actions:

- `quarantineProjectOwnedPaths(...)`
- `materializeRuntimeView(...)` or no-op hook if runtime materialization happens elsewhere
- `deleteRuntimeOwnedPaths(...)`
- `restoreProjectOwnedPaths(...)`

The strict restore path must:

- delete runtime root first
- delete runtime markdown overrides if rules policy included them
- restore quarantined repo files after deletion
- fail fast when quarantine source is missing

- [ ] **Step 6: Re-run quarantine tests and verify pass**

Run: `cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.AgentWorkspaceQuarantineServiceTest"`
Expected: PASS with shared lifecycle coverage for `qwen`, `claude`, `gigacode`, and `codex`.

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineService.java \
        backend/src/test/java/ru/hgd/sdlc/runtime/application/AgentWorkspaceQuarantineServiceTest.java
git commit -m "refactor(runtime): simplify agent quarantine view switching"
```

### Task 2: Move AI Checkpoint Creation To Project View Only

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CheckpointService.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/CheckpointServiceQuarantineTest.java`

- [ ] **Step 1: Write failing checkpoint tests for new timing**

Add tests that prove:

- AI-node checkpoint is taken before quarantine
- command-node checkpoint does not invoke quarantine at all
- checkpoint snapshot never depends on `prepareGitCleanView()`

Minimum structure:

```java
@Test
void aiCheckpointUsesProjectViewBeforeAnyQuarantineTransition() throws Exception

@Test
void commandCheckpointDoesNotTouchAgentQuarantineService() throws Exception
```

- [ ] **Step 2: Run targeted checkpoint tests to verify failure**

Run: `cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.CheckpointServiceQuarantineTest" --tests "ru.hgd.sdlc.application.execution.service.CommandNodeExecutionServiceTest"`
Expected: FAIL because current checkpoint path still reconstructs a git-clean view through quarantine service calls.

- [ ] **Step 3: Remove the checkpoint dependency on runtime view repair**

Update `CheckpointService.createHiddenCheckpointCommit(...)` so it no longer calls:

```java
agentWorkspaceQuarantineService.prepareGitCleanView(run, workingDirectory);
```

Checkpoint must assume the caller is already in `project view`.

- [ ] **Step 4: Make AI-node orchestration take the checkpoint before quarantine**

Update the AI execution lifecycle entry point so order is:

1. ensure project workspace exists
2. create pre-attempt checkpoint
3. quarantine project-owned agent paths
4. materialize runtime view
5. execute AI node

The exact class may be `RunStepService` or existing orchestration around `CheckpointService`; verify and wire the order there instead of duplicating it in multiple callers.

- [ ] **Step 5: Keep command-node checkpoint path unchanged except for explicit quarantine bypass assertions**

Command nodes should continue to checkpoint directly on the project workspace and must not call agent quarantine service.

- [ ] **Step 6: Re-run checkpoint tests and verify pass**

Run: `cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.CheckpointServiceQuarantineTest" --tests "ru.hgd.sdlc.application.execution.service.CommandNodeExecutionServiceTest"`
Expected: PASS with audit and snapshot behavior still correct.

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/CheckpointService.java \
        backend/src/test/java/ru/hgd/sdlc/runtime/application/CheckpointServiceQuarantineTest.java \
        backend/src/test/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionServiceTest.java
git commit -m "fix(runtime): take ai checkpoints before quarantine"
```

### Task 3: Make Workspace Bootstrap Enter Runtime View Only For AI Nodes

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunWorkspaceBootstrapTest.java`

- [ ] **Step 1: Write failing bootstrap tests for AI-only quarantine**

Add coverage for:

- AI bootstrap performs quarantine and then runtime materialization
- command bootstrap does neither
- settings JSON materialization happens only after quarantine

Suggested tests:

```java
@Test
void aiBootstrapQuarantinesThenMaterializesRuntimeSettings() throws Exception

@Test
void commandBootstrapSkipsQuarantineAndLeavesProjectAgentFilesUntouched() throws Exception
```

- [ ] **Step 2: Run bootstrap tests to verify failure**

Run: `cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunWorkspaceBootstrapTest"`
Expected: FAIL because current bootstrap always treats checkout preparation as part of the quarantine dance and lacks explicit command-node bypass coverage.

- [ ] **Step 3: Split bootstrap responsibilities between checkout preparation and AI runtime materialization**

`ensureWorkspacePrepared(...)` should only guarantee:

- repo checkout/worktree exists
- runtime metadata directories exist
- non-agent runtime metadata ignore rules are present

AI-node-specific agent-file switching should move into an explicit AI preparation method or a clearly guarded branch.

- [ ] **Step 4: Materialize runtime agent files only after quarantine**

For supported agents, keep:

- runtime settings JSON creation
- runtime skills materialization
- runtime markdown materialization when rules policy requires it

but do all of it only after project-owned files have been quarantined.

- [ ] **Step 5: Preserve `.git/info/exclude` only as convenience**

Ignore rules may remain for developer ergonomics, but tests must not rely on ignore files for correctness of checkpoint/publish outcomes.

- [ ] **Step 6: Re-run bootstrap tests and verify pass**

Run: `cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunWorkspaceBootstrapTest"`
Expected: PASS with explicit AI-only quarantine behavior.

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java \
        backend/src/test/java/ru/hgd/sdlc/runtime/application/RunWorkspaceBootstrapTest.java
git commit -m "refactor(runtime): limit agent quarantine to ai bootstrap"
```

### Task 4: Wrap AI Execution With Deterministic Cleanup And Restore

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionServiceTest.java`

- [ ] **Step 1: Write failing AI execution cleanup tests**

Add tests that prove:

- runtime agent root is deleted after successful AI execution
- restore is attempted after AI process failure
- restore failure is surfaced as an explicit runtime error

Suggested tests:

```java
@Test
void aiExecutionAlwaysDeletesRuntimeAgentRootAndRestoresProjectFilesOnSuccess()

@Test
void aiExecutionBestEffortRestoresProjectFilesWhenAgentProcessFails()

@Test
void aiExecutionFailsExplicitlyWhenRestoreAfterCleanupFails()
```

- [ ] **Step 2: Run targeted AI tests to verify failure**

Run: `cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.AiNodeExecutionServiceTest"`
Expected: FAIL because current flow does not enforce the new cleanup contract end-to-end.

- [ ] **Step 3: Introduce `try/finally` cleanup around AI invocation**

After runtime view is materialized, AI execution should run inside a cleanup envelope that always attempts:

1. delete runtime agent root
2. restore project-owned files

Map restore failure to a clear `NodeFailureException`, for example:

```java
throw new RunStepService.NodeFailureException(
        "AGENT_QUARANTINE_RESTORE_FAILED",
        ex.getMessage(),
        false
);
```

- [ ] **Step 4: Audit cleanup outcomes**

Append audit events for:

- `agent_runtime_cleanup_started`
- `agent_runtime_cleanup_finished`
- `agent_runtime_restore_failed`

so failures are diagnosable after the fact.

- [ ] **Step 5: Re-run AI tests and verify pass**

Run: `cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.AiNodeExecutionServiceTest"`
Expected: PASS with explicit cleanup behavior on both success and failure paths.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java \
        backend/src/test/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionServiceTest.java
git commit -m "fix(runtime): restore project view after ai execution"
```

### Task 5: Keep Command Nodes Fully Outside Quarantine

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionService.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionServiceTest.java`

- [ ] **Step 1: Write failing command-node tests for quarantine bypass**

Add tests that prove:

- command execution uses project root directly
- command execution does not materialize runtime agent files
- command execution does not invoke quarantine cleanup/restore

Suggested test names:

```java
@Test
void commandNodeRunsAgainstProjectViewWithoutAgentRuntimeMaterialization()

@Test
void commandNodeNeverCallsAgentQuarantineService()
```

- [ ] **Step 2: Run command-node tests to verify failure**

Run: `cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.CommandNodeExecutionServiceTest"`
Expected: FAIL if current code or recent in-flight changes still assume command nodes participate in agent workspace setup.

- [ ] **Step 3: Remove any remaining command-node quarantine coupling**

Keep command working directory resolution on:

```java
runWorkspacePaths.resolveProjectScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run))
```

but ensure no quarantine or runtime-agent preparation is triggered on this path.

- [ ] **Step 4: Re-run command-node tests and verify pass**

Run: `cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.CommandNodeExecutionServiceTest"`
Expected: PASS with explicit non-quarantine behavior.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionService.java \
        backend/src/test/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionServiceTest.java
git commit -m "test(runtime): assert command nodes skip agent quarantine"
```

### Task 6: Align Publish Restore With The New Ownership Model

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunPublishServiceTest.java`

- [ ] **Step 1: Write failing publish tests for runtime-root deletion**

Add tests that prove publish sees only repo-owned files and never runtime agent artifacts, without relying on runtime-owned registration APIs.

Suggested tests:

```java
@Test
void publishDeletesRuntimeQwenRootBeforeRestoringRepoOwnedFiles() throws Exception

@Test
void publishSnapshotDoesNotContainRuntimeSkillsForAnySupportedAgent() throws Exception
```

- [ ] **Step 2: Run publish tests to verify failure**

Run: `cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunPublishServiceTest"`
Expected: FAIL because current tests and implementation still use `registerRuntimeOwnedPath(...)`.

- [ ] **Step 3: Replace publish-time restore with whole-root cleanup + restore**

`RunPublishService` should call the new quarantine restore API that:

- deletes runtime root wholesale
- deletes runtime markdown overrides if needed
- restores quarantined project files

No per-path runtime registration should remain in publish setup.

- [ ] **Step 4: Re-run publish tests and verify pass**

Run: `cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunPublishServiceTest"`
Expected: PASS with clean publish diffs.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java \
        backend/src/test/java/ru/hgd/sdlc/runtime/application/RunPublishServiceTest.java
git commit -m "fix(runtime): publish from restored project-owned agent view"
```

### Task 7: Add Regression Coverage For End-To-End Lifecycle Invariants

**Files:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeRegressionFlowTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/AgentWorkspaceQuarantineServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/CheckpointServiceQuarantineTest.java`

- [ ] **Step 1: Add end-to-end lifecycle assertions**

Cover at least:

- AI node checkpoint occurs before quarantine
- AI runtime skills do not survive node completion
- repo-owned `.qwen/skills/...` is restored after node finish
- command node in the same run still sees normal project view

- [ ] **Step 2: Run focused runtime regression tests**

Run: `cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RuntimeRegressionFlowTest" --tests "ru.hgd.sdlc.runtime.application.AgentWorkspaceQuarantineServiceTest" --tests "ru.hgd.sdlc.runtime.application.CheckpointServiceQuarantineTest" --tests "ru.hgd.sdlc.runtime.application.RunPublishServiceTest"`
Expected: PASS with no runtime/repo skill mixing.

- [ ] **Step 3: Run broader impacted backend suite**

Run: `cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.*" --tests "ru.hgd.sdlc.application.execution.service.*" --tests "ru.hgd.sdlc.runtime.RuntimeRegressionFlowTest"`
Expected: PASS.

- [ ] **Step 4: Commit**

```bash
git add backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeRegressionFlowTest.java \
        backend/src/test/java/ru/hgd/sdlc/runtime/application/AgentWorkspaceQuarantineServiceTest.java \
        backend/src/test/java/ru/hgd/sdlc/runtime/application/CheckpointServiceQuarantineTest.java \
        backend/src/test/java/ru/hgd/sdlc/runtime/application/RunPublishServiceTest.java
git commit -m "test(runtime): cover ai quarantine lifecycle invariants"
```

## Risks To Watch During Execution

- Current worktree already contains user changes in `backend/src/main/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionService.java` and `backend/src/test/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionServiceTest.java`. Task execution must preserve those edits and rebase the quarantine-bypass assertions onto them instead of reverting.
- Checkpoint ordering may actually be owned by `RunStepService` or another orchestrator not listed above. Task 2 must confirm the real call chain before editing.
- `codex` currently has both `AGENTS.md` and `AGENT.md` handling. The shared descriptor must encode that explicitly instead of inheriting qwen assumptions.
- Existing tests may implicitly rely on runtime-owned registration APIs. Remove that coupling rather than reintroducing manifest semantics under a new name.

## Acceptance Checklist

- [ ] AI-node pre-attempt checkpoint always runs in project view
- [ ] AI-node runtime root is materialized only after quarantine
- [ ] AI-node runtime root is deleted before restore
- [ ] repo-owned agent files are restored after AI completion and before publish
- [ ] command nodes never invoke quarantine
- [ ] behavior is shared across all supported coding agents

