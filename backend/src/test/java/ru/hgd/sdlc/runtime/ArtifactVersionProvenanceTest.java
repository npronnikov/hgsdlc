package ru.hgd.sdlc.runtime;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
class ArtifactVersionProvenanceTest extends RuntimeIntegrationTestBase {
    @Autowired
    private AuditTxService auditTxService;

    @BeforeEach
    void setUp() {
        resetRuntimeData();
    }

    @Test
    void legacyWritesStillUpsertOneRowAndRetainLegacyIdentity() {
        UUID runId = UUID.randomUUID();
        ArtifactVersionEntity first = legacyWrite(runId, "first");
        ArtifactVersionEntity second = legacyWrite(runId, "second");

        Assertions.assertEquals(first.getId(), second.getId());
        List<Map<String, Object>> rows = rows(runId);
        Assertions.assertEquals(1, rows.size());
        Assertions.assertEquals("legacy", rows.getFirst().get("IDENTITY_KEY"));
        Assertions.assertNull(rows.getFirst().get("NODE_EXECUTION_ID"));
        Assertions.assertEquals(2, ((Number) rows.getFirst().get("VERSION_NO")).intValue());
        Assertions.assertEquals("second", rows.getFirst().get("PATH"));
    }

    @Test
    void executionWritesKeepDistinctRowsAndIncrementVersionAcrossAttempts() {
        UUID runId = UUID.randomUUID();
        createPerAttemptRun(runId);
        ArtifactVersionEntity legacy = legacyWrite(runId, "legacy-path");
        UUID firstExecution = UUID.randomUUID();
        UUID secondExecution = UUID.randomUUID();

        ArtifactVersionEntity first = executionWrite(runId, firstExecution, "first-path");
        ArtifactVersionEntity firstUpdated = executionWrite(runId, firstExecution, "first-updated");
        ArtifactVersionEntity second = executionWrite(runId, secondExecution, "second-path");
        ArtifactVersionEntity firstUpdatedAgain = executionWrite(runId, firstExecution, "first-final");

        Assertions.assertEquals(first.getId(), firstUpdated.getId());
        Assertions.assertEquals(first.getId(), firstUpdatedAgain.getId());
        Assertions.assertNotEquals(first.getId(), second.getId());
        Assertions.assertNotEquals(legacy.getId(), first.getId());
        Assertions.assertEquals(5, firstUpdatedAgain.getVersionNo());
        Assertions.assertEquals(4, second.getVersionNo());

        List<Map<String, Object>> rows = rows(runId);
        Assertions.assertEquals(3, rows.size());
        Map<String, Object> legacyRow = rowWithIdentity(rows, "legacy");
        Assertions.assertEquals(legacy.getId(), legacyRow.get("ID"));
        Assertions.assertEquals("legacy-path", legacyRow.get("PATH"));
        Assertions.assertEquals(1, ((Number) legacyRow.get("VERSION_NO")).intValue());
        Assertions.assertNull(legacyRow.get("NODE_EXECUTION_ID"));
        Assertions.assertEquals(firstExecution, rowWithIdentity(rows, firstExecution.toString()).get("NODE_EXECUTION_ID"));
        Assertions.assertEquals(secondExecution, rowWithIdentity(rows, secondExecution.toString()).get("NODE_EXECUTION_ID"));
        Assertions.assertEquals("first-final", rowWithIdentity(rows, firstExecution.toString()).get("PATH"));
    }

    @Test
    void concurrentExecutionsReceiveDistinctIncreasingVersionNumbers() throws Exception {
        UUID runId = UUID.randomUUID();
        createPerAttemptRun(runId);

        int writers = 8;
        CountDownLatch ready = new CountDownLatch(writers);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(writers);
        try {
            List<Future<ArtifactVersionEntity>> writes = new java.util.ArrayList<>();
            for (int i = 0; i < writers; i++) {
                UUID executionId = UUID.randomUUID();
                writes.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Concurrent writers were not released");
                    }
                    return executionWrite(runId, executionId, executionId.toString());
                }));
            }
            Assertions.assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            List<Integer> versions = new java.util.ArrayList<>();
            for (Future<ArtifactVersionEntity> write : writes) {
                versions.add(write.get(20, TimeUnit.SECONDS).getVersionNo());
            }
            versions.sort(Integer::compareTo);
            Assertions.assertEquals(List.of(1, 2, 3, 4, 5, 6, 7, 8), versions);
            Assertions.assertEquals(writers, rows(runId).size());
        } finally {
            start.countDown();
            executor.shutdownNow();
        }
    }

    private void createPerAttemptRun(UUID runId) {
        runRepository.save(RunEntity.builder()
                .id(runId)
                .projectId(UUID.randomUUID())
                .targetBranch("main")
                .flowCanonicalName("flow@test")
                .flowSnapshotJson("{}")
                .checkpointMode("PER_ATTEMPT")
                .status(RunStatus.CREATED)
                .currentNodeId("node")
                .featureRequest("test")
                .createdBy("tester")
                .createdAt(java.time.Instant.now())
                .build());
    }

    private ArtifactVersionEntity legacyWrite(UUID runId, String path) {
        return auditTxService.recordArtifactVersion(
                runId, "node", "key", path, ArtifactScope.RUN, ArtifactKind.PRODUCED, "checksum", 1);
    }

    private ArtifactVersionEntity executionWrite(UUID runId, UUID executionId, String path) {
        return auditTxService.recordArtifactVersion(
                runId, executionId, "node", "key", path, ArtifactScope.RUN, ArtifactKind.PRODUCED, "checksum", 1);
    }

    private List<Map<String, Object>> rows(UUID runId) {
        return jdbcTemplate.queryForList(
                "SELECT id, identity_key, node_execution_id, version_no, path FROM artifact_versions WHERE run_id = ?",
                runId);
    }

    private Map<String, Object> rowWithIdentity(List<Map<String, Object>> rows, String identityKey) {
        return rows.stream().filter(row -> identityKey.equals(row.get("IDENTITY_KEY"))).findFirst().orElseThrow();
    }
}
