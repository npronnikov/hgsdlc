package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.RunLifecycleService;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = ru.hgd.sdlc.bootstrap.HgdSdlcApplication.class)
@ActiveProfiles("test")
class DebugContinuationLegacyGuardTest {
    @Autowired RunLifecycleService lifecycle;
    @Autowired ExecutionRunRepository runs;

    @Test
    void oldDebugRetryAndRecoverRequireCheckpointContinuation() {
        RunEntity failed = debugRun(RunStatus.FAILED);
        RunEntity crashed = debugRun(RunStatus.CRASHED);

        assertEquals("DEBUG_CONTINUATION_REQUIRED",
                assertThrows(ConflictException.class, () -> lifecycle.retryRun(failed.getId(), null)).getMessage());
        assertEquals("DEBUG_CONTINUATION_REQUIRED",
                assertThrows(ConflictException.class, () -> lifecycle.recoverCrashedRun(crashed.getId(), null))
                        .getMessage());
    }

    private RunEntity debugRun(RunStatus status) {
        return runs.save(RunEntity.builder().id(UUID.randomUUID()).projectId(UUID.randomUUID())
                .targetBranch("main").flowCanonicalName("flow").flowSnapshotJson("{}")
                .currentNodeId("A").featureRequest("test").status(status).debugMode(true)
                .createdBy("tester").createdAt(Instant.now()).build());
    }
}
