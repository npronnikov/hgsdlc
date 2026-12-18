package ru.hgd.sdlc.adapters.persistence.execution;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.execution.port.out.FailureSnapshotRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.FailureSnapshotOperationEntity;
import ru.hgd.sdlc.domain.execution.FailureSnapshotStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
@Import(RuntimeIntegrationTestConfig.class)
class FailureSnapshotRepositoryTest extends RuntimeIntegrationTestBase {
    @Autowired FailureSnapshotRepository snapshots;
    @Autowired FailureSnapshotOperationJpaRepository jpa;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;

    private final UUID runId = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-01-01T10:00:00Z");

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM runs WHERE id = ?", runId);
    }

    @Test
    void createIfAbsentKeepsOneOperationPerRunAndRequestKey() {
        insertRun();
        FailureSnapshotOperationEntity first = snapshots.createIfAbsent(operation("same-key", now));
        FailureSnapshotOperationEntity duplicate = operation("same-key", now.plusSeconds(1));

        FailureSnapshotOperationEntity returned = snapshots.createIfAbsent(duplicate);

        assertEquals(first.getId(), returned.getId());
        assertEquals(first.getId(), snapshots.findByRunIdAndRequestKey(runId, "same-key").orElseThrow().getId());
        assertEquals(1L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM failure_snapshot_operations WHERE run_id = ?", Long.class, runId));
        assertThrows(DataIntegrityViolationException.class, () -> jpa.saveAndFlush(duplicate));
    }

    @Test
    void lockedReservationKeepsTheOriginalOperationAndRollsBackWithTheRunTransaction() {
        insertRun();
        var first = operation("locked", now);
        var duplicate = operation("locked", now.plusSeconds(1));

        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            jdbc.queryForObject("SELECT id FROM runs WHERE id = ? FOR UPDATE", UUID.class, runId);
            assertEquals(first.getId(), snapshots.createForLockedRun(first).getId());
            assertEquals(first.getId(), snapshots.createForLockedRun(duplicate).getId());
            status.setRollbackOnly();
        });

        assertTrue(snapshots.findByRunIdAndRequestKey(runId, "locked").isEmpty());
    }

    @Test
    void repositoryStatesJsonAndLatestLookupRoundTripAcrossAliases() {
        insertRun();
        String states = "{\"api\":{\"status\":\"PENDING\"},\"web\":{\"status\":\"SUCCEEDED\"}}";
        FailureSnapshotOperationEntity older = operation("old", now);
        older.setRepositoryStatesJson(states);
        snapshots.createIfAbsent(older);
        FailureSnapshotOperationEntity newer = snapshots.createIfAbsent(operation("new", now.plusSeconds(1)));

        assertEquals(states, snapshots.findByIdAndRunId(older.getId(), runId).orElseThrow()
                .getRepositoryStatesJson());
        assertEquals(newer.getId(), snapshots.findLatestByRunId(runId).orElseThrow().getId());
        assertTrue(snapshots.findByIdAndRunId(newer.getId(), UUID.randomUUID()).isEmpty());
    }

    @Test
    void updateRepositoryStateChangesJsonStatusFlagAndVersionTogether() {
        insertRun();
        FailureSnapshotOperationEntity created = snapshots.createIfAbsent(operation("updated", now));
        FailureSnapshotOperationEntity stale = jpa.findById(created.getId()).orElseThrow();
        String states = "{\"api\":{\"status\":\"SUCCEEDED\"},\"web\":{\"status\":\"FAILED\"}}";

        FailureSnapshotOperationEntity updated = snapshots.updateRepositoryState(
                created.getId(), created.getResourceVersion(), states, FailureSnapshotStatus.PARTIAL, false);

        assertEquals(states, updated.getRepositoryStatesJson());
        assertEquals(FailureSnapshotStatus.PARTIAL, updated.getStatus());
        assertFalse(updated.isHasUnresolvedLocalSnapshot());
        assertTrue(updated.getResourceVersion() > created.getResourceVersion());
        assertTrue(updated.getUpdatedAt().isAfter(created.getUpdatedAt()));
        stale.setRepositoryStatesJson("stale");
        assertThrows(OptimisticLockingFailureException.class, () -> jpa.saveAndFlush(stale));

        assertThrows(OptimisticLockingFailureException.class,
                () -> snapshots.updateRepositoryState(created.getId(), created.getResourceVersion(),
                        "{\"api\":\"stale\"}", FailureSnapshotStatus.FAILED, false));

        FailureSnapshotOperationEntity loaded = snapshots.findByIdAndRunId(created.getId(), runId).orElseThrow();
        assertEquals(updated.getResourceVersion(), loaded.getResourceVersion());
        assertEquals(states, loaded.getRepositoryStatesJson());
        assertEquals(FailureSnapshotStatus.PARTIAL, loaded.getStatus());
        assertFalse(loaded.isHasUnresolvedLocalSnapshot());
    }

    @Test
    void unresolvedLookupReturnsOnlyMatchingRunAndOperations() {
        insertRun();
        FailureSnapshotOperationEntity unresolved = snapshots.createIfAbsent(operation("unresolved", now));
        FailureSnapshotOperationEntity resolved = snapshots.createIfAbsent(operation("resolved", now.plusSeconds(1)));
        snapshots.updateRepositoryState(resolved.getId(), resolved.getResourceVersion(), "{}",
                FailureSnapshotStatus.SUCCEEDED, false);

        assertEquals(List.of(unresolved.getId()), snapshots.findUnresolvedByRunId(runId).stream()
                .map(FailureSnapshotOperationEntity::getId).toList());
        assertTrue(snapshots.findUnresolvedByRunId(UUID.randomUUID()).isEmpty());
    }

    @Test
    void deletingRunCascadesToFailureSnapshotOperations() {
        insertRun();
        snapshots.createIfAbsent(operation("purged", now));

        jdbc.update("DELETE FROM runs WHERE id = ?", runId);

        assertEquals(0L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM failure_snapshot_operations WHERE run_id = ?", Long.class, runId));
    }

    private void insertRun() {
        resetRuntimeData();
        var project = createProject(initGitRemoteRepoOnce().toUri().toString());
        persistOwnedRunFixture(RunEntity.builder()
                .id(runId)
                .projectId(project.getId())
                .targetBranch("main")
                .flowCanonicalName("test/failure-snapshot")
                .flowSnapshotJson("{}")
                .status(RunStatus.FAILED)
                .currentNodeId("finish")
                .featureRequest("persistence test")
                .createdBy("test")
                .createdAt(now)
                .build());
    }

    private FailureSnapshotOperationEntity operation(String requestKey, Instant createdAt) {
        return FailureSnapshotOperationEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .requestKey(requestKey)
                .branchName("failure/snapshot")
                .requestedBy("test-user")
                .status(FailureSnapshotStatus.PENDING)
                .repositoryStatesJson("{}")
                .hasUnresolvedLocalSnapshot(true)
                .createdAt(createdAt)
                .updatedAt(createdAt)
                .build();
    }

}
