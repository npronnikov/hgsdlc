# Windows Shell And Logical Path Corrections Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Correct Windows Bash execution, workspace path containment, logical glob compatibility, and shell-layer ownership without running the full test suite.

**Architecture:** Application services emit logical command names and logical slash-separated paths. The process adapter owns host shell discovery and `ProcessBuilder` configuration. Each behavioral correction is proved by one isolated red-green test cycle.

**Tech Stack:** Java 21, Spring Boot 3.3, JUnit 5, ArchUnit, Gradle 8.8.

## Global Constraints

- Do not run `./gradlew test` without a `--tests` selector.
- Run only one test method per command.
- Preserve existing public REST and flow schema contracts.
- Do not add dependencies.
- Do not include unrelated working-tree changes in commits.

---

### Task 1: Preserve Bash Positional Arguments On Windows

**Files:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/infrastructure/process/DefaultProcessExecutionAdapterTest.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/shared/DefaultProcessExecutionAdapter.java:88-99`

**Interfaces:**
- Consumes: `ProcessExecutionPort.ProcessExecutionRequest.command()`.
- Produces: Windows process execution that preserves the original `bash -c/-lc` argument contract.

- [ ] **Step 1: Write the failing Windows regression test**

Add a JUnit test guarded by `@EnabledOnOs(OS.WINDOWS)` that executes:

```java
List.of(
        ProcessShells.bashExecutable(),
        "-c",
        "printf '%s' \"$1\"",
        "command-name",
        "preserved-value"
)
```

through `DefaultProcessExecutionAdapter` and asserts that stdout is `preserved-value`.

- [ ] **Step 2: Run only the new test and verify RED**

Run:

```powershell
.\gradlew.bat test --tests "ru.hgd.sdlc.adapters.plugin.shared.DefaultProcessExecutionAdapterTest.windowsBashCommandWithPositionalArgumentsPreservesBashSemantics"
```

Expected: FAIL because the prepared command contains only Bash and the temporary script.

- [ ] **Step 3: Restrict temporary-script materialization**

Change `materializeWindowsBashScriptIfNeeded` so only commands of exactly three elements are materialized:

```java
if (!isWindows() || command == null || command.size() != 3 || !isBashCommand(command.getFirst())) {
    return new PreparedCommand(command, null);
}
```

Commands with positional arguments retain their original `-c/-lc` invocation.

- [ ] **Step 4: Run only the new test and verify GREEN**

Repeat the command from Step 2. Expected: PASS.

- [ ] **Step 5: Commit the isolated correction**

```powershell
git add backend/src/main/java/ru/hgd/sdlc/adapters/plugin/shared/DefaultProcessExecutionAdapter.java backend/src/test/java/ru/hgd/sdlc/runtime/infrastructure/process/DefaultProcessExecutionAdapterTest.java
git commit -m "fix(process): preserve bash positional arguments"
```

### Task 2: Reject Prompt Paths That Escape The Workspace

**Files:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/AgentPromptBuilderTest.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/AgentPromptBuilder.java:338-351`

**Interfaces:**
- Consumes: artifact context path and `RunEntity.workspaceRoot`.
- Produces: workspace-relative prompt path only when the suffix remains inside the workspace.

- [ ] **Step 1: Write the failing containment test**

Add `buildDoesNotRelativizeInputPathThatEscapesWorkspace`. Build a prompt with workspace root `/tmp/workspace/run-1` and context path `/tmp/workspace/run-1/../secret.md`. Assert:

```java
assertFalse(prompt.contains("questions: ../secret.md"));
assertTrue(prompt.contains("questions: /tmp/workspace/run-1/../secret.md"));
```

- [ ] **Step 2: Run only the new test and verify RED**

```powershell
.\gradlew.bat test --tests "ru.hgd.sdlc.application.execution.AgentPromptBuilderTest.buildDoesNotRelativizeInputPathThatEscapesWorkspace"
```

Expected: FAIL because the current lexical prefix branch returns `../secret.md`.

- [ ] **Step 3: Validate and normalize the lexical suffix**

Before returning the suffix, reject it when `LogicalPathUtil.escapesRelativeRoot(relative)` is true and otherwise return `LogicalPathUtil.normalizeRelative(relative)`.

- [ ] **Step 4: Run only the new test and verify GREEN**

Repeat the command from Step 2. Expected: PASS.

- [ ] **Step 5: Commit the isolated correction**

```powershell
git add backend/src/main/java/ru/hgd/sdlc/application/execution/AgentPromptBuilder.java backend/src/test/java/ru/hgd/sdlc/runtime/application/AgentPromptBuilderTest.java
git commit -m "fix(prompt): reject workspace path escapes"
```

### Task 3: Restore Logical Glob Compatibility

**Files:**
- Create: `backend/src/test/java/ru/hgd/sdlc/domain/shared/util/LogicalPathUtilTest.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/shared/util/LogicalPathUtil.java:73-103`

**Interfaces:**
- Consumes: slash-separated Java-style glob and logical path.
- Produces: deterministic matching for stars, question marks, character classes, brace alternatives, and escapes.

- [ ] **Step 1: Add and run the brace-alternative RED test**

```java
@Test
void matchesBraceAlternatives() {
    assertTrue(LogicalPathUtil.matchesGlob("{src,test}/*.java", "src/App.java"));
}
```

Run only:

```powershell
.\gradlew.bat test --tests "ru.hgd.sdlc.domain.shared.util.LogicalPathUtilTest.matchesBraceAlternatives"
```

Expected: FAIL because braces are escaped as literals.

- [ ] **Step 2: Implement brace alternatives and verify GREEN**

Extend `globToRegex` with balanced, non-nested `{a,b}` alternatives that compile to `(?:a|b)`. Repeat only the test from Step 1; expected PASS.

- [ ] **Step 3: Add and run the character-class RED test**

```java
@Test
void matchesCharacterClasses() {
    assertTrue(LogicalPathUtil.matchesGlob("file[0-9].txt", "file7.txt"));
}
```

Run only `LogicalPathUtilTest.matchesCharacterClasses`. Expected: FAIL.

- [ ] **Step 4: Implement character classes and verify GREEN**

Preserve valid `[abc]`, `[a-z]`, and negated `[!a]` classes while preventing `/` from matching. Repeat only the test from Step 3; expected PASS.

- [ ] **Step 5: Add and run the escape RED test**

```java
@Test
void matchesEscapedMetacharacters() {
    assertTrue(LogicalPathUtil.matchesGlob("literal\\*.txt", "literal*.txt"));
}
```

Run only `LogicalPathUtilTest.matchesEscapedMetacharacters`. Expected: FAIL.

- [ ] **Step 6: Implement backslash escaping and verify GREEN**

Treat backslash as escaping the following glob metacharacter instead of always converting it to `/`. Repeat only the test from Step 5; expected PASS.

- [ ] **Step 7: Commit the glob correction**

```powershell
git add backend/src/main/java/ru/hgd/sdlc/domain/shared/util/LogicalPathUtil.java backend/src/test/java/ru/hgd/sdlc/domain/shared/util/LogicalPathUtilTest.java
git commit -m "fix(paths): preserve logical glob syntax"
```

### Task 4: Move Host Shell Policy To The Adapter Layer

**Files:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeArchitectureTest.java`
- Move: `backend/src/main/java/ru/hgd/sdlc/application/shared/util/ProcessShells.java` to `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/shared/ProcessShells.java`
- Move: `backend/src/test/java/ru/hgd/sdlc/application/shared/util/ProcessShellsTest.java` to `backend/src/test/java/ru/hgd/sdlc/adapters/plugin/shared/ProcessShellsTest.java`
- Modify imports in `AcpProcessManager.java`, `AcpProcessManagerTest.java`, and `Phase0WorkspaceMigrationScriptTest.java`
- Modify command construction in `CommandNodeExecutionService.java` and expectations in `CommandNodeExecutionServiceTest.java`

**Interfaces:**
- Consumes: logical application command `bash -lc <instruction>`.
- Produces: adapter-owned host executable discovery and Bash environment configuration.

- [ ] **Step 1: Add the failing architecture rule**

Add `applicationSharedLayerMustNotUseProcessBuilder`:

```java
noClasses()
        .that().resideInAPackage("ru.hgd.sdlc.application.shared..")
        .should().dependOnClassesThat()
        .haveFullyQualifiedName("java.lang.ProcessBuilder")
        .check(RUNTIME_CLASSES);
```

- [ ] **Step 2: Run only the new architecture test and verify RED**

```powershell
.\gradlew.bat test --tests "ru.hgd.sdlc.runtime.RuntimeArchitectureTest.applicationSharedLayerMustNotUseProcessBuilder"
```

Expected: FAIL naming `application.shared.util.ProcessShells`.

- [ ] **Step 3: Move ProcessShells and keep logical commands in application**

Change the package to `ru.hgd.sdlc.adapters.plugin.shared`. In `CommandNodeExecutionService`, use the configured shell string unchanged and default to `bash`; use `List.of("bash", "-lc", instruction)` for instruction commands. Update tests and adapter imports accordingly.

- [ ] **Step 4: Run only the architecture test and verify GREEN**

Repeat the command from Step 2. Expected: PASS.

- [ ] **Step 5: Commit the layer correction**

```powershell
git add -A backend/src/main/java/ru/hgd/sdlc/application/shared/util/ProcessShells.java backend/src/main/java/ru/hgd/sdlc/adapters/plugin/shared/ProcessShells.java backend/src/test/java/ru/hgd/sdlc/application/shared/util/ProcessShellsTest.java backend/src/test/java/ru/hgd/sdlc/adapters/plugin/shared/ProcessShellsTest.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionService.java backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessManager.java backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeArchitectureTest.java backend/src/test/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionServiceTest.java backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessManagerTest.java backend/src/test/java/ru/hgd/sdlc/runtime/support/Phase0WorkspaceMigrationScriptTest.java
git commit -m "refactor(process): keep host shell policy in adapters"
```

### Task 5: Restore Quoting Fixtures And Remove The Obsolete Plan

**Files:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/ExpectedMutationsGlobValidationTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/GlobArtifactRefDbResolutionTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/GlobProducedArtifactSnapshotTest.java`
- Delete: `docs/superpowers/plans/2026-07-11-scm-git-hexagonal-refactor.md`

**Interfaces:**
- Consumes: existing integration fixtures.
- Produces: quote-sensitive `#` contents and removal of an inapplicable implementation plan.

- [ ] **Step 1: Restore the fixture text**

Restore `# Alpha`, `# Alerts tasks`, `# Requirements`, `# Old`, `# Updated`, and `# Beta` inside the already quoted shell strings. This is test-data restoration; it does not require a new production test.

- [ ] **Step 2: Delete the obsolete SCM plan**

Delete only `docs/superpowers/plans/2026-07-11-scm-git-hexagonal-refactor.md`, as approved in the design.

- [ ] **Step 3: Commit repository cleanup**

```powershell
git add -A backend/src/test/java/ru/hgd/sdlc/runtime/ExpectedMutationsGlobValidationTest.java backend/src/test/java/ru/hgd/sdlc/runtime/GlobArtifactRefDbResolutionTest.java backend/src/test/java/ru/hgd/sdlc/runtime/GlobProducedArtifactSnapshotTest.java docs/superpowers/plans/2026-07-11-scm-git-hexagonal-refactor.md
git commit -m "test(runtime): preserve quoted shell fixtures"
```

### Task 6: Static Verification

**Files:**
- No production edits.

**Interfaces:**
- Consumes: all preceding commits.
- Produces: reviewable diff with no whitespace or stale-reference errors.

- [ ] **Step 1: Check whitespace**

Run `git diff HEAD~5 --check`.

- [ ] **Step 2: Check stale package references**

Run:

```powershell
rg "application\.shared\.util\.ProcessShells" backend/src -g "*.java"
```

Expected: no matches.

- [ ] **Step 3: Inspect final status and diff summary**

Run `git status --short` and `git diff HEAD~5 --stat`. Do not run the full test suite.

## Self-Review

- Spec coverage: Bash arguments, prompt containment, glob parity, adapter ownership, quoting fixtures, and stale-plan removal each have an explicit task.
- Placeholder scan: no deferred implementation placeholders remain.
- Type consistency: all test selectors use the packages declared by their source files; `ProcessShells` ends in `ru.hgd.sdlc.adapters.plugin.shared`.

---

### Review Correction 1: Preserve Three-Element Bash Semantics

**Files:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/infrastructure/process/DefaultProcessExecutionAdapterTest.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/shared/DefaultProcessExecutionAdapter.java`

- [x] Add a regression test that prepares a three-element `bash -lc` command and asserts that the prepared command retains `-lc`, uses a fixed `source` wrapper, keeps `$0` as `bash`, and shifts the script argument.
- [x] Run only the new test and verify RED because the current prepared command is only `bash <script>`.
- [x] Change the prepared command to `bash <mode> 'script=$1; shift; source "$script"' bash <script>`.
- [x] Re-run the test and verify GREEN.

### Review Correction 2: Discover Non-Standard Git Bash Installations

**Files:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/adapters/plugin/shared/ProcessShellsTest.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/shared/ProcessShells.java`

- [x] Add failing tests for a per-user `%LOCALAPPDATA%/Programs/Git` installation and a Git root inferred from a `PATH` entry.
- [x] Build candidates from environment-derived roots before the existing fixed fallback roots.
- [x] Re-run the focused tests and verify GREEN.

### Review Correction 3: Compile Logical Globs Once Per Scan

**Files:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/domain/shared/util/LogicalPathUtilTest.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/shared/util/LogicalPathUtil.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/shared/DefaultWorkspaceAdapter.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ArtifactPathResolver.java`

- [x] Add a test for a reusable compiled logical matcher and verify RED because no compile API exists.
- [x] Add `compileGlob(String)` returning a reusable predicate and make `matchesGlob` delegate to it.
- [x] Compile once outside filesystem/database streams and verify focused tests GREEN.

### Review Correction 4: Restore Quote-Sensitive Fixtures

**Files:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/ExpectedMutationsGlobValidationTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/GlobArtifactRefDbResolutionTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/GlobProducedArtifactSnapshotTest.java`

- [x] Restore `# Alpha`, `# Alerts tasks`, `# Requirements`, `# Old`, `# Updated`, and `# Beta` in the quoted shell commands.
- [x] Run the affected focused integration tests when their required test environment is available.
