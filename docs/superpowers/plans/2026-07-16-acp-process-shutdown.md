# ACP Process Shutdown Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Ensure ACP agent process trees are killed on graceful backend shutdown and during startup recovery after backend crash or kill.

**Architecture:** Keep lifecycle ownership in `AcpProcessManager`. Replace ad hoc parent-only waiting with one shared process-tree terminator used by tracked process stop/suspend/shutdown and recorded PID orphan cleanup.

**Tech Stack:** Java 21, Spring Boot, JUnit 5, Mockito, Gradle.

---

## File Structure

- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessManager.java`
  - Add a shared process-tree capture and termination helper.
  - Use it from `destroy(AcpRunProcess)` and `cleanupOrphan(...)`.
- Modify: `backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessManagerTest.java`
  - Add tests for force-killing surviving descendants.
  - Add tests for graceful shutdown stopping both active and idle tracked processes.
  - Add tests for startup orphan cleanup force-killing a TERM-resistant process tree.

---

### Task 1: Add Failing ACP Process Termination Tests

**Files:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessManagerTest.java`

- [ ] **Step 1: Add a failing test for descendants that survive graceful destroy**

Add this test method to `AcpProcessManagerTest`:

```java
@Test
void stopForceKillsDescendantThatSurvivesGracefulTermination() throws Exception {
    SettingsService settingsService = Mockito.mock(SettingsService.class);
    RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
    ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
    AcpProcessManager manager = new AcpProcessManager(
            settingsService,
            runWorkspacePaths,
            runRepository,
            new ObjectMapper()
    );
    UUID runId = UUID.randomUUID();
    Process process = Mockito.mock(Process.class);
    ProcessHandle parent = Mockito.mock(ProcessHandle.class);
    ProcessHandle child = Mockito.mock(ProcessHandle.class);
    AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
    Mockito.when(process.isAlive()).thenReturn(true);
    Mockito.when(process.pid()).thenReturn(2000L);
    Mockito.when(process.toHandle()).thenReturn(parent);
    Mockito.when(process.descendants()).thenReturn(Stream.of(child));
    Mockito.when(process.waitFor(Mockito.anyLong(), Mockito.eq(TimeUnit.SECONDS))).thenReturn(true);
    Mockito.when(parent.pid()).thenReturn(2000L);
    Mockito.when(parent.descendants()).thenReturn(Stream.of(child));
    Mockito.when(parent.isAlive()).thenReturn(false);
    Mockito.when(child.pid()).thenReturn(2001L);
    Mockito.when(child.isAlive()).thenReturn(true);
    putProcess(manager, new AcpRunProcess(
            runId,
            "qwen",
            "qwen --acp",
            process,
            connection,
            Path.of("/tmp/run-a"),
            Instant.EPOCH,
            new AcpRunProcess.State(AcpProcessStatus.ACTIVE, Instant.EPOCH)
    ));

    manager.stop(runId, "test stop");

    Mockito.verify(connection).close();
    Mockito.verify(child).destroy();
    Mockito.verify(child).destroyForcibly();
}
```

- [ ] **Step 2: Add a failing test for startup orphan cleanup**

Add this test method to `AcpProcessManagerTest`:

```java
@Test
void cleanupOrphanForceKillsRecordedProcessTree() throws Exception {
    SettingsService settingsService = Mockito.mock(SettingsService.class);
    RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
    ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
    AcpProcessManager manager = new AcpProcessManager(
            settingsService,
            runWorkspacePaths,
            runRepository,
            new ObjectMapper()
    );
    Process orphan = new ProcessBuilder(
            "bash",
            "-lc",
            "trap '' TERM; bash -lc \"trap '' TERM; sleep 30\" & wait"
    ).start();
    List<Long> descendantPids = List.of();
    UUID runId = UUID.randomUUID();
    RunEntity run = RunEntity.builder()
            .id(runId)
            .status(RunStatus.WAITING_GATE)
            .acpProcessPid(orphan.pid())
            .acpProcessStatus(AcpProcessStatus.ACTIVE)
            .build();
    Mockito.when(runRepository.findById(runId)).thenReturn(java.util.Optional.of(run));
    try {
        descendantPids = waitForDescendantPids(orphan);

        manager.cleanupOrphan(runId, orphan.pid(), Instant.EPOCH, "qwen --acp");

        Assertions.assertTrue(orphan.waitFor(2, TimeUnit.SECONDS));
        Assertions.assertFalse(ProcessHandle.of(orphan.pid()).map(ProcessHandle::isAlive).orElse(false));
        for (Long descendantPid : descendantPids) {
            Assertions.assertFalse(ProcessHandle.of(descendantPid).map(ProcessHandle::isAlive).orElse(false));
        }
        Assertions.assertEquals(AcpProcessStatus.SUSPENDED, run.getAcpProcessStatus());
        Assertions.assertNull(run.getAcpProcessPid());
        Mockito.verify(runRepository).save(run);
    } finally {
        for (Long descendantPid : descendantPids) {
            ProcessHandle.of(descendantPid).ifPresent(ProcessHandle::destroyForcibly);
        }
        orphan.descendants().forEach(ProcessHandle::destroyForcibly);
        orphan.destroyForcibly();
    }
}
```

- [ ] **Step 3: Add a direct graceful shutdown test**

Add a test named `shutdownStopsIdleAndActiveTrackedProcesses` that:

- Creates two tracked `AcpRunProcess` entries in the manager map.
- Gives one process `AcpProcessStatus.IDLE`.
- Gives the other process `AcpProcessStatus.ACTIVE`.
- Calls `manager.shutdown()`.
- Verifies both connections close, both parent handles receive `destroy()`, both run records are marked `STOPPED`, and both `acpProcessPid` values are cleared.

- [ ] **Step 4: Add helpers for process-handle tests**

Add this helper near `putProcess(...)`:

```java
private List<Long> waitForDescendantPids(Process process) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
    while (System.nanoTime() < deadline) {
        List<Long> descendants = process.descendants()
                .map(ProcessHandle::pid)
                .toList();
        if (!descendants.isEmpty()) {
            return descendants;
        }
        Thread.sleep(25);
    }
    Assertions.fail("Timed out waiting for orphan descendant process");
    return List.of();
}

private void stubTrackedProcess(Process process, ProcessHandle parent, long pid) {
    Mockito.when(process.isAlive()).thenReturn(true);
    Mockito.when(process.pid()).thenReturn(pid);
    Mockito.when(process.toHandle()).thenReturn(parent);
    Mockito.when(parent.pid()).thenReturn(pid);
    Mockito.when(parent.descendants()).thenReturn(Stream.empty());
    Mockito.when(parent.isAlive()).thenReturn(true, false);
}
```

- [ ] **Step 5: Run tests to verify RED**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManagerTest"
```

Expected: FAIL. At least one new test should fail because the current implementation does not force-kill descendants when the parent process exits after graceful destroy.

---

### Task 2: Implement Shared Process-Tree Termination

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessManager.java`

- [ ] **Step 1: Add imports**

Add:

```java
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
```

- [ ] **Step 2: Add a wait constant**

Inside `AcpProcessManager`:

```java
private static final Duration PROCESS_TERMINATION_WAIT = Duration.ofSeconds(2);
```

- [ ] **Step 3: Replace orphan cleanup body**

Change `cleanupOrphan(...)` to:

```java
@Override
public void cleanupOrphan(UUID runId, Long pid, Instant startedAt, String command) {
    if (pid == null) {
        persistStopped(runId, AcpProcessStatus.SUSPENDED);
        return;
    }
    ProcessHandle.of(pid).ifPresent(this::terminateProcessTree);
    persistStopped(runId, AcpProcessStatus.SUSPENDED);
}
```

- [ ] **Step 4: Replace tracked process destroy**

Change `destroy(AcpRunProcess process)` to:

```java
private void destroy(AcpRunProcess process) {
    ProcessHandle handle = process.process().toHandle();
    List<ProcessHandle> processTree = captureProcessTree(handle);
    process.connection().close();
    terminateCapturedProcessTree(processTree);
}
```

- [ ] **Step 5: Add helper methods**

Add these private methods:

```java
private void terminateProcessTree(ProcessHandle handle) {
    terminateCapturedProcessTree(captureProcessTree(handle));
}

private List<ProcessHandle> captureProcessTree(ProcessHandle handle) {
    List<ProcessHandle> processTree = new ArrayList<>(handle.descendants()
            .sorted(Comparator.comparing(ProcessHandle::pid).reversed())
            .toList());
    processTree.add(handle);
    return processTree;
}

private void terminateCapturedProcessTree(List<ProcessHandle> processTree) {
    for (ProcessHandle handle : processTree) {
        if (handle.isAlive()) {
            handle.destroy();
        }
    }
    if (waitForExit(processTree, PROCESS_TERMINATION_WAIT)) {
        return;
    }
    for (ProcessHandle handle : processTree) {
        if (handle.isAlive()) {
            handle.destroyForcibly();
        }
    }
}

private boolean waitForExit(List<ProcessHandle> processTree, Duration timeout) {
    long deadline = System.nanoTime() + timeout.toNanos();
    while (processTree.stream().anyMatch(ProcessHandle::isAlive)) {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
            return false;
        }
        try {
            TimeUnit.NANOSECONDS.sleep(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(50)));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
    return true;
}
```

- [ ] **Step 6: Run targeted tests to verify GREEN**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManagerTest"
```

Expected: PASS.

---

### Task 3: Verify Existing Recovery Contract Still Holds

**Files:**
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunLifecycleServiceTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessManagerTest.java`

- [ ] **Step 1: Run recovery and ACP tests**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManagerTest" --tests "ru.hgd.sdlc.runtime.application.RunLifecycleServiceTest"
```

Expected: PASS.

- [ ] **Step 2: Run full backend tests if targeted tests pass**

Run:

```bash
cd backend && ./gradlew test
```

Expected: PASS.
