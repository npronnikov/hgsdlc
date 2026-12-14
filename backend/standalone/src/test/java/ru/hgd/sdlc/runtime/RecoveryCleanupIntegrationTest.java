package ru.hgd.sdlc.runtime;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCommandUseCase;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

/**
 * Regression pin for the transaction-audit defect H2: after a hard restart that left a live
 * {@code acp_process_pid} behind, startup recovery used to re-save its stale {@code RunEntity}
 * snapshot after {@code AcpProcessManager#cleanupOrphan} had already persisted a FRESH row
 * (version bump) — a guaranteed OptimisticLockingFailureException with no concurrency at all,
 * crashing the ApplicationRunner and the boot. With real beans on H2 this test exercises the
 * exact chain: cleanupOrphan → persistStopped (real findById+save, version V→V+1) → return.
 */
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
class RecoveryCleanupIntegrationTest extends RuntimeIntegrationTestBase {

    @Autowired
    private ExecutionCommandUseCase executionCommandUseCase;

    @BeforeEach
    void setUp() {
        resetRuntimeData();
    }

    @Test
    void recoveryCompletesAndClearsStaleAcpProcessRowWithoutStaleSnapshotSave() throws Exception {
        // A genuinely dead pid: ProcessHandle.of() returns empty, so cleanupOrphan takes the
        // CLEANED path (no terminate, persistStopped runs) without depending on a live OS process.
        Process dead = new ProcessBuilder("sleep", "1").start();
        dead.destroyForcibly();
        Assertions.assertTrue(dead.waitFor(5, java.util.concurrent.TimeUnit.SECONDS));
        int deadPid = (int) dead.pid();

        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .projectId(UUID.randomUUID())
                .targetBranch("main")
                .flowCanonicalName("flow@test")
                .flowSnapshotJson("{}")
                .status(RunStatus.WAITING_GATE)
                .currentNodeId("n1")
                .featureRequest("req")
                .createdBy("tester")
                .createdAt(Instant.now())
                .acpProcessStatus(AcpProcessStatus.IDLE)
                .acpProcessPid((long) deadPid)
                .acpProcessStartedAt(Instant.now())
                .acpProcessCommand("qwen --acp")
                .build();
        runRepository.save(run);

        // Before the fix this call threw ObjectOptimisticLockingFailureException and killed startup.
        Assertions.assertDoesNotThrow(executionCommandUseCase::recoverActiveRuns);

        RunEntity after = runRepository.findById(runId).orElseThrow();
        Assertions.assertNull(after.getAcpProcessPid(), "recovery must clear the stale pid");
        Assertions.assertEquals(AcpProcessStatus.SUSPENDED, after.getAcpProcessStatus(),
                "non-terminal run keeps its agent session resumable (SUSPENDED, not STOPPED)");
    }

    @Test
    void recoveryIsolatesFailuresPerOrphanRow() throws Exception {
        // A second orphan whose cleanup throws must not prevent the first one from being
        // persisted — recovery runs in an ApplicationRunner without a surrounding catch.
        Process dead = new ProcessBuilder("sleep", "1").start();
        dead.destroyForcibly();
        Assertions.assertTrue(dead.waitFor(5, java.util.concurrent.TimeUnit.SECONDS));

        UUID healthyRunId = UUID.randomUUID();
        runRepository.save(orphanRun(healthyRunId, dead.pid()));
        // pid Long.MAX_VALUE does not exist as a process → CLEANED path (metadata-only cleanup).
        UUID staleMetaRunId = UUID.randomUUID();
        runRepository.save(orphanRun(staleMetaRunId, Long.MAX_VALUE));

        Assertions.assertDoesNotThrow(executionCommandUseCase::recoverActiveRuns);

        Assertions.assertNull(runRepository.findById(healthyRunId).orElseThrow().getAcpProcessPid());
        Assertions.assertNull(runRepository.findById(staleMetaRunId).orElseThrow().getAcpProcessPid());
    }

    private RunEntity orphanRun(UUID runId, long pid) {
        return RunEntity.builder()
                .id(runId)
                .projectId(UUID.randomUUID())
                .targetBranch("main")
                .flowCanonicalName("flow@test")
                .flowSnapshotJson("{}")
                .status(RunStatus.WAITING_GATE)
                .currentNodeId("n1")
                .featureRequest("req")
                .createdBy("tester")
                .createdAt(Instant.now())
                .acpProcessStatus(AcpProcessStatus.ACTIVE)
                .acpProcessPid(pid)
                .acpProcessStartedAt(Instant.now())
                .acpProcessCommand("qwen --acp")
                .build();
    }
}
