package ru.hgd.sdlc.adapters.persistence.execution;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.FileSystemUtils;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.application.execution.service.RunCleanupTxService;
import ru.hgd.sdlc.application.execution.service.OwnedRunWorkspaceRetention;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.settings.WorkspaceRetentionSettings;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.DiskSpacePort;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import ru.hgd.sdlc.runtime.support.RunTestProjects;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
@DirtiesContext
class GateReviewPersistenceTest extends RuntimeIntegrationTestBase {
    @Autowired GateReviewCycleRepository cycles;
    @Autowired GateReviewSlotRepository slots;
    @Autowired GateReviewCommentRepository comments;
    @Autowired ExecutionGateInstanceRepository gates;
    @Autowired ExecutionRunRepository runs;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired EntityManager entityManager;
    @Autowired RunCleanupTxService purge;
    @Autowired WorkerRegistrationSession worker;
    @Autowired WorkerRegistryRepository registry;
    @Autowired RunActivityRegistry activities;
    @Autowired WorkspaceRetentionSettings retentionSettings;
    @Autowired DiskSpacePort disks;
    @Autowired ClockPort clock;
    @Autowired RunWorkspaceCleanupLogRepository cleanupLogs;
    @Autowired RunChangeRecorder changes;
    @Autowired SystemSettingStore settings;

    private TransactionTemplate tx;
    private UUID runId;
    private UUID gateId;
    private final Instant time = Instant.parse("2026-01-01T12:00:00Z");

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(transactionManager);
        runId = UUID.randomUUID();
        gateId = UUID.randomUUID();
        persistOwnedRunFixture(run(runId));
        gates.save(GateInstanceEntity.builder().id(gateId).runId(runId)
                .nodeExecutionId(UUID.randomUUID()).nodeId("approval").gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.REVIEW_IN_PROGRESS).assigneeRole("DEV").openedAt(time).build());
    }

    @AfterEach
    void cleanUp() {
        gates.deleteByRunIdIn(List.of(runId));
        runs.deleteByIdIn(List.of(runId));
        jdbc.update("delete from workspace_cleanup_jobs where target_kind='RUN' and target_key=?", runId.toString());
    }

    @Test
    void recoveryCandidatesContainOnlyUnanimousCyclesWhoseGateStillAwaitsApplication() {
        var pending = cycle();
        pending.setStatus(GateReviewCycleStatus.COMPLETED_UNANIMOUS);
        pending.setCompletedAt(time.plusSeconds(1));
        cycles.save(pending);
        for (var status : List.of(GateStatus.APPROVED, GateStatus.REWORK_REQUESTED, GateStatus.CANCELLED,
                GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION, GateStatus.REVIEW_IN_PROGRESS)) {
            var historicalGate = gates.save(GateInstanceEntity.builder().id(UUID.randomUUID()).runId(runId)
                    .nodeExecutionId(UUID.randomUUID()).nodeId("history").gateKind(GateKind.HUMAN_APPROVAL)
                    .status(status).openedAt(time).closedAt(status == GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION
                            ? null : time.plusSeconds(2)).build());
            var historicalCycle = cycle();
            historicalCycle.setGateId(historicalGate.getId());
            historicalCycle.setStatus(GateReviewCycleStatus.COMPLETED_UNANIMOUS);
            historicalCycle.setCompletedAt(time.plusSeconds(1));
            cycles.save(historicalCycle);
        }
        assertEquals(List.of(pending.getId()), cycles.findUnanimousOutcomes().stream()
                .map(GateReviewCycleEntity::getId).toList());
        // A still-open cycle that has not reached agreement is not recoverable either.
        pending = cycles.findById(pending.getId()).orElseThrow();
        pending.setStatus(GateReviewCycleStatus.IN_PROGRESS);
        pending.setCompletedAt(null);
        cycles.save(pending);
        assertTrue(cycles.findUnanimousOutcomes().isEmpty());
    }

    @Test
    void cycleAndSlotPreserveSnapshotsAndIndependentVersions() {
        GateReviewCycleEntity cycle = cycles.save(cycle());
        GateReviewSlotEntity slot = slots.save(slot(cycle.getId(), TeamRole.QA));
        GateReviewSlotEntity otherRole = slots.save(slot(cycle.getId(), TeamRole.SA));
        UUID owner = UUID.randomUUID();
        saveVerdict(slot.getId(), owner, "qa-at-claim");
        GateReviewCycleEntity loadedCycle = cycles.findByGateId(gateId).orElseThrow();
        GateReviewSlotEntity loadedSlot = slots.findByCycleId(cycle.getId()).getFirst();
        assertEquals(GateReviewVerdict.REWORK, loadedCycle.getInitialVerdict());
        assertEquals("{\"instruction\":\"revise\",\"keep_changes\":true}", loadedCycle.getInitialDecisionPayloadJson());
        assertEquals(cycle.getInitiatedByUserId(), loadedCycle.getInitiatedByUserId());
        assertEquals("assignee-at-start", loadedCycle.getInitiatedByUsername());
        assertEquals(time, loadedCycle.getStartedAt());
        assertNull(loadedCycle.getCompletedAt());
        assertEquals(GateReviewCycleStatus.IN_PROGRESS, loadedCycle.getStatus());
        assertEquals(0, loadedCycle.getResourceVersion());
        assertEquals(owner, loadedSlot.getReviewerUserId());
        assertEquals("qa-at-claim", loadedSlot.getReviewerUsername());
        assertEquals(TeamRole.QA, loadedSlot.getReviewerRole());
        assertEquals(GateReviewSlotStatus.APPROVED, loadedSlot.getStatus());
        assertNotNull(loadedSlot.getClaimedAt());
        assertEquals(1, loadedSlot.getResourceVersion());
        GateReviewSlotEntity unaffected = slots.findByCycleId(cycle.getId()).stream()
                .filter(value -> value.getId().equals(otherRole.getId())).findFirst().orElseThrow();
        assertEquals(GateReviewSlotStatus.PENDING, unaffected.getStatus());
        assertEquals(0, unaffected.getResourceVersion());
        loadedSlot.setStatus(GateReviewSlotStatus.REWORK_REQUESTED);
        loadedSlot.setDecisionComment("please revise");
        loadedSlot.setDecidedAt(time.plusSeconds(1));
        slots.save(loadedSlot);
        loadedCycle.setStatus(GateReviewCycleStatus.RETURNED_TO_ASSIGNEE);
        loadedCycle.setCompletedAt(time.plusSeconds(2));
        cycles.save(loadedCycle);
        assertEquals("please revise", slots.findByCycleId(cycle.getId()).getFirst().getDecisionComment());
        assertEquals(time.plusSeconds(1), slots.findByCycleId(cycle.getId()).getFirst().getDecidedAt());
        assertEquals(time.plusSeconds(2), cycles.findByGateId(gateId).orElseThrow().getCompletedAt());
        assertEquals(2, slots.findByCycleId(cycle.getId()).getFirst().getResourceVersion());
        assertEquals(1, cycles.findByGateId(gateId).orElseThrow().getResourceVersion());
    }

    @Test
    void onlyOneCyclePerGateAndOneRolePerCycle() {
        GateReviewCycleEntity cycle = cycles.save(cycle());
        assertThrows(DataIntegrityViolationException.class, () -> cycles.save(cycle()));
        slots.save(slot(cycle.getId(), TeamRole.QA));
        assertThrows(DataIntegrityViolationException.class, () -> slots.save(slot(cycle.getId(), TeamRole.QA)));
        slots.save(slot(cycle.getId(), TeamRole.SA));
        assertEquals(2, slots.findByCycleId(cycle.getId()).size());
    }

    @Test
    void foreignKeysRejectOrphansAndCommentsForAnotherGateCycle() {
        GateReviewCycleEntity orphan = cycle();
        orphan.setGateId(UUID.randomUUID());
        assertThrows(DataIntegrityViolationException.class, () -> cycles.save(orphan));
        assertThrows(DataIntegrityViolationException.class, () -> slots.save(slot(UUID.randomUUID(), TeamRole.QA)));
        GateReviewCycleEntity cycle = cycles.save(cycle());
        GateReviewCommentEntity orphanComment = comment(UUID.randomUUID(), UUID.randomUUID(), time);
        orphanComment.setGateId(UUID.randomUUID());
        assertThrows(DataIntegrityViolationException.class, () -> comments.save(orphanComment));
        GateReviewCommentEntity wrongCycle = comment(UUID.randomUUID(), UUID.randomUUID(), time);
        wrongCycle.setReviewCycleId(UUID.randomUUID());
        assertThrows(DataIntegrityViolationException.class, () -> comments.save(wrongCycle));
        UUID otherGateId = UUID.randomUUID();
        gates.save(GateInstanceEntity.builder().id(otherGateId).runId(runId).nodeExecutionId(UUID.randomUUID())
                .nodeId("other").gateKind(GateKind.HUMAN_APPROVAL).status(GateStatus.APPROVED).openedAt(time).build());
        GateReviewCommentEntity crossGate = comment(UUID.randomUUID(), UUID.randomUUID(), time);
        crossGate.setGateId(otherGateId);
        crossGate.setReviewCycleId(cycle.getId());
        assertThrows(DataIntegrityViolationException.class, () -> comments.save(crossGate));
    }

    @Test
    void commentsRoundTripContextAndStableOrderAtEqualTimes() {
        UUID author = UUID.randomUUID();
        UUID lower = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID higher = UUID.fromString("00000000-0000-0000-0000-000000000002");
        GateReviewCycleEntity cycle = cycles.save(cycle());
        GateReviewCommentEntity second = comment(higher, author, time);
        second.setReviewCycleId(cycle.getId());
        comments.save(second);
        comments.save(comment(lower, author, time));
        UUID earlierId = UUID.fromString("00000000-0000-0000-0000-000000000003");
        comments.save(comment(earlierId, author, time.minusSeconds(1)));
        List<GateReviewCommentEntity> loaded = comments.findByGateIdOrderByCreatedAtAscIdAsc(gateId);
        assertEquals(List.of(earlierId, lower, higher), loaded.stream().map(GateReviewCommentEntity::getId).toList());
        GateReviewCommentEntity value = loaded.getLast();
        assertEquals(gateId, value.getGateId());
        assertEquals(cycle.getId(), value.getReviewCycleId());
        assertEquals(author, value.getAuthorUserId());
        assertEquals("author-snapshot", value.getAuthorUsername());
        assertEquals("QA", value.getAuthorRole());
        assertEquals("api", value.getRepositoryAlias());
        assertEquals("src/Foo.java", value.getFilePath());
        assertEquals("HEAD", value.getDiffSide());
        assertEquals("a".repeat(40), value.getBaseSha());
        assertEquals("b".repeat(64), value.getHeadSha());
        assertEquals(4, value.getStartLine());
        assertEquals(2, value.getStartColumn());
        assertEquals(8, value.getEndLine());
        assertEquals(12, value.getEndColumn());
        assertEquals("immutable snippet\nline 2", value.getSelectedText());
        assertEquals("comment body", value.getBody());
        assertEquals(time, value.getCreatedAt());
        assertEquals(second.getClientRequestId(), value.getClientRequestId());
    }

    @Test
    void generalContextRoundTripsAndDatabaseRejectsEveryPartialContext() {
        var general = GateReviewCommentEntity.builder().id(UUID.randomUUID()).gateId(gateId)
                .authorUserId(UUID.randomUUID()).authorUsername("general-author").authorRole("QA")
                .body("general feedback").createdAt(time).clientRequestId(UUID.randomUUID()).build();
        comments.save(general);
        var loaded = comments.findById(general.getId()).orElseThrow();
        assertEquals("general feedback", loaded.getBody());
        assertNull(loaded.getRepositoryAlias()); assertNull(loaded.getFilePath()); assertNull(loaded.getDiffSide());
        assertNull(loaded.getBaseSha()); assertNull(loaded.getHeadSha()); assertNull(loaded.getSelectedText());
        assertNull(loaded.getStartLine()); assertNull(loaded.getStartColumn());
        assertNull(loaded.getEndLine()); assertNull(loaded.getEndColumn());
        var code = comments.save(comment(UUID.randomUUID(), UUID.randomUUID(), time));
        for (String column : List.of("repository_alias", "file_path", "diff_side", "base_sha", "head_sha", "selected_text",
                "start_line", "start_column", "end_line", "end_column")) {
            assertThrows(DataIntegrityViolationException.class,
                    () -> jdbc.update("update gate_review_comments set " + column + " = null where id = ?", code.getId()), column);
            String value = column.endsWith("line") || column.endsWith("column") ? "1" : "'HEAD'";
            assertThrows(DataIntegrityViolationException.class,
                    () -> jdbc.update("update gate_review_comments set " + column + " = " + value + " where id = ?", general.getId()), column);
        }
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("update gate_review_comments set diff_side = 'INVALID' where id = ?", code.getId()));
        assertEquals(2, comments.findByGateIdOrderByCreatedAtAscIdAsc(gateId).size());
    }

    @Test
    void commentRequestUniquenessUsesAuthorAndGate() {
        UUID author = UUID.randomUUID();
        GateReviewCommentEntity first = comments.save(comment(UUID.randomUUID(), author, time));
        GateReviewCommentEntity duplicate = comment(UUID.randomUUID(), author, time);
        duplicate.setClientRequestId(first.getClientRequestId());
        assertThrows(DataIntegrityViolationException.class, () -> comments.save(duplicate));
        duplicate.setAuthorUserId(UUID.randomUUID());
        comments.save(duplicate);
        assertEquals(2, comments.findByGateIdOrderByCreatedAtAscIdAsc(gateId).size());
        UUID otherGateId = UUID.randomUUID();
        gates.save(GateInstanceEntity.builder().id(otherGateId).runId(runId).nodeExecutionId(UUID.randomUUID())
                .nodeId("other").gateKind(GateKind.HUMAN_APPROVAL).status(GateStatus.APPROVED).openedAt(time).build());
        GateReviewCommentEntity otherGateComment = comment(UUID.randomUUID(), author, time);
        otherGateComment.setGateId(otherGateId);
        otherGateComment.setClientRequestId(first.getClientRequestId());
        comments.save(otherGateComment);
        assertEquals(1, comments.findByGateIdOrderByCreatedAtAscIdAsc(otherGateId).size());
    }

    @Test
    void userRenameAndDeletionDoNotChangeOrDeleteSnapshots() {
        UUID userId = UUID.randomUUID();
        jdbc.update("insert into users(id,username,display_name,role,password_hash,enabled,created_at) values (?,?,?,?,?,?,?)",
                userId, "snapshot-user-" + userId, "Reviewer", "TEAM_MEMBER", "hash", true, time);
        try {
            GateReviewCycleEntity cycle = cycle();
            cycle.setInitiatedByUserId(userId);
            cycles.save(cycle);
            GateReviewSlotEntity slot = slots.save(slot(cycle.getId(), TeamRole.QA));
            saveVerdict(slot.getId(), userId, "original-name");
            comments.save(comment(UUID.randomUUID(), userId, time));
            jdbc.update("update users set username = ? where id = ?", "renamed-" + userId, userId);
            jdbc.update("delete from users where id = ?", userId);
            assertEquals(userId, cycles.findByGateId(gateId).orElseThrow().getInitiatedByUserId());
            assertEquals("assignee-at-start", cycles.findByGateId(gateId).orElseThrow().getInitiatedByUsername());
            assertEquals(userId, slots.findByCycleId(cycle.getId()).getFirst().getReviewerUserId());
            assertEquals("original-name", slots.findByCycleId(cycle.getId()).getFirst().getReviewerUsername());
            assertEquals(userId, comments.findByGateIdOrderByCreatedAtAscIdAsc(gateId).getFirst().getAuthorUserId());
            assertEquals("author-snapshot", comments.findByGateIdOrderByCreatedAtAscIdAsc(gateId).getFirst().getAuthorUsername());
        } finally {
            jdbc.update("delete from users where id = ?", userId);
        }
    }

    @Test
    void persistedCommentCannotBeOverwritten() {
        GateReviewCommentEntity saved = comments.save(comment(UUID.randomUUID(), UUID.randomUUID(), time));
        saved.setBody("edited");
        saved.setAuthorUsername("edited");
        saved.setSelectedText("edited");
        saved.setRepositoryAlias("edited");
        saved.setFilePath("edited.java");
        saved.setDiffSide("BASE");
        saved.setBaseSha("c".repeat(40));
        saved.setHeadSha("d".repeat(40));
        saved.setStartLine(99);
        saved.setClientRequestId(UUID.randomUUID());
        comments.save(saved);
        GateReviewCommentEntity loaded = comments.findByGateIdOrderByCreatedAtAscIdAsc(gateId).getFirst();
        assertEquals("comment body", loaded.getBody());
        assertEquals("author-snapshot", loaded.getAuthorUsername());
        assertEquals("immutable snippet\nline 2", loaded.getSelectedText());
        assertEquals("api", loaded.getRepositoryAlias());
        assertEquals("src/Foo.java", loaded.getFilePath());
        assertEquals("HEAD", loaded.getDiffSide());
        assertEquals("a".repeat(40), loaded.getBaseSha());
        assertEquals("b".repeat(64), loaded.getHeadSha());
        assertEquals(4, loaded.getStartLine());
    }

    @Test
    void optimisticCycleAndSlotConflictsRejectStaleWrites() {
        GateReviewCycleEntity savedCycle = cycles.save(cycle());
        GateReviewCycleEntity staleCycle = cycles.findByGateId(gateId).orElseThrow();
        savedCycle.setStatus(GateReviewCycleStatus.COMPLETED_UNANIMOUS);
        cycles.save(savedCycle);
        staleCycle.setStatus(GateReviewCycleStatus.RETURNED_TO_ASSIGNEE);
        assertThrows(OptimisticLockingFailureException.class, () -> cycles.save(staleCycle));
        GateReviewSlotEntity savedSlot = slots.save(slot(savedCycle.getId(), TeamRole.QA));
        GateReviewSlotEntity staleSlot = slots.findByCycleId(savedCycle.getId()).getFirst();
        saveVerdict(savedSlot.getId(), UUID.randomUUID(), "owner");
        staleSlot.setStatus(GateReviewSlotStatus.APPROVED);
        assertThrows(OptimisticLockingFailureException.class, () -> slots.save(staleSlot));
    }

    @Test
    void gateGuardBlocksConcurrentMutationUntilCommit() throws Exception {
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch attempting = new CountDownLatch(1);
        CountDownLatch acquired = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var holder = pool.submit(() -> tx.executeWithoutResult(status -> {
                gates.findByIdForShare(gateId).orElseThrow();
                locked.countDown();
                await(release);
            }));
            assertTrue(locked.await(10, TimeUnit.SECONDS));
            var writer = pool.submit(() -> tx.executeWithoutResult(status -> {
                attempting.countDown();
                gates.findByIdForUpdate(gateId).orElseThrow();
                acquired.countDown();
            }));
            assertTrue(attempting.await(10, TimeUnit.SECONDS));
            assertFalse(acquired.await(250, TimeUnit.MILLISECONDS));
            release.countDown();
            holder.get(15, TimeUnit.SECONDS);
            writer.get(15, TimeUnit.SECONDS);
            assertEquals(0, acquired.getCount());
        } finally {
            release.countDown();
        }
    }

    @Test
    void gateCycleSlotGuardsRollbackTheirStateTogether() {
        GateReviewCycleEntity cycle = cycles.save(cycle());
        GateReviewSlotEntity slot = slots.save(slot(cycle.getId(), TeamRole.QA));
        tx.executeWithoutResult(status -> {
            GateInstanceEntity gate = gates.findByIdForUpdate(gateId).orElseThrow();
            GateReviewCycleEntity lockedCycle = cycles.findByIdForUpdate(cycle.getId()).orElseThrow();
            GateReviewSlotEntity lockedSlot = slots.findByIdForUpdate(slot.getId()).orElseThrow();
            gate.setStatus(GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION);
            lockedCycle.setStatus(GateReviewCycleStatus.RETURNED_TO_ASSIGNEE);
            lockedSlot.setStatus(GateReviewSlotStatus.APPROVED);
            entityManager.flush();
            status.setRollbackOnly();
        });
        assertEquals(GateStatus.REVIEW_IN_PROGRESS, gates.findById(gateId).orElseThrow().getStatus());
        assertEquals(GateReviewCycleStatus.IN_PROGRESS, cycles.findByGateId(gateId).orElseThrow().getStatus());
        assertEquals(GateReviewSlotStatus.PENDING, slots.findByCycleId(cycle.getId()).getFirst().getStatus());
    }

    @Test
    void guardsRequireAnOuterMutationTransaction() {
        GateReviewCycleEntity cycle = cycles.save(cycle());
        GateReviewSlotEntity slot = slots.save(slot(cycle.getId(), TeamRole.QA));
        Class<org.springframework.transaction.IllegalTransactionStateException> exception =
                org.springframework.transaction.IllegalTransactionStateException.class;
        assertThrows(exception, () -> gates.findByIdForShare(gateId));
        assertThrows(exception, () -> gates.findByIdForUpdate(gateId));
        assertThrows(exception, () -> cycles.findByIdForUpdate(cycle.getId()));
        assertThrows(exception, () -> slots.findByIdForUpdate(slot.getId()));
        assertEquals(GateReviewSlotStatus.PENDING, slots.findByCycleId(cycle.getId()).getFirst().getStatus());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void actualRunPurgeDeletesReviewDependentsAndRetainsOtherGate(boolean artifact) {
        GateReviewCycleEntity cycle = cycles.save(cycle());
        slots.save(slot(cycle.getId(), TeamRole.QA));
        GateReviewCommentEntity comment = comment(UUID.randomUUID(), UUID.randomUUID(), time);
        comment.setReviewCycleId(cycle.getId());
        if (artifact) {
            comment.setContextType("RUN_ARTIFACT");
            comment.setRepositoryAlias(null); comment.setFilePath(null); comment.setDiffSide(null);
            comment.setBaseSha(null); comment.setHeadSha(null);
            comment.setArtifactPath(".hgsdlc/nodes/work/attempt-1/report.md");
            comment.setArtifactContentSha256("a".repeat(64));
        }
        comments.save(comment);
        var reply = GateReviewReplyEntity.builder().id(UUID.randomUUID()).gateId(gateId).rootCommentId(comment.getId())
                .authorUserId(UUID.randomUUID()).authorUsername("reply author").authorRole("SA")
                .body("purge this reply").createdAt(time).clientRequestId(UUID.randomUUID()).build();
        comments.saveReply(reply);
        assertEquals(1, comments.findByGateIdOrderByCreatedAtAscIdAsc(gateId).getFirst().getReplies().size());
        comments.save(comment(UUID.randomUUID(), UUID.randomUUID(), time));
        UUID retainedRunId = UUID.randomUUID();
        UUID retainedGateId = UUID.randomUUID();
        persistOwnedRunFixture(run(retainedRunId));
        gates.save(GateInstanceEntity.builder().id(retainedGateId).runId(retainedRunId)
                .nodeExecutionId(UUID.randomUUID()).nodeId("retained").gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.APPROVED).openedAt(time).build());
        GateReviewCommentEntity retained = comment(UUID.randomUUID(), UUID.randomUUID(), time);
        retained.setGateId(retainedGateId);
        comments.save(retained);
        try {
            purge.purgeRunData(List.of(runId), List.of(gateId), Instant.now());
            assertTrue(gates.findById(gateId).isEmpty());
            assertTrue(runs.findById(runId).isEmpty());
            assertTrue(cycles.findByGateId(gateId).isEmpty());
            assertTrue(slots.findByCycleId(cycle.getId()).isEmpty());
            assertTrue(comments.findByGateIdOrderByCreatedAtAscIdAsc(gateId).isEmpty());
            assertEquals(0, jdbc.queryForObject("select count(*) from gate_review_replies where gate_id = ?", Integer.class, gateId));
            assertEquals(1, comments.findByGateIdOrderByCreatedAtAscIdAsc(retainedGateId).size());
        } finally {
            gates.deleteByRunIdIn(List.of(retainedRunId));
            runs.deleteByIdIn(List.of(retainedRunId));
        }
    }

    @Test
    void actualWorkspaceCleanupRetainsReviewHistory() throws Exception {
        int retention = settings.getWorkspaceRetentionDaysTerminal();
        int minDisk = settings.getDiskMinFreeGb();
        RunEntity run = runs.findById(runId).orElseThrow();
        Path root = Path.of(run.getWorkspaceRoot());
        Files.createDirectories(root.resolve("main"));
        Path code = Files.writeString(root.resolve("main/code.java"), "old workspace");
        run.setFinishedAt(Instant.now().minus(10000, ChronoUnit.DAYS));
        runs.save(run);
        // The native directory and writer-fence adapter has its own Linux coverage. Keep the
        // current retention service, owner registration, claim transaction and persistence here.
        var workspaceArea = mock(OwnedWorkspaceRetentionArea.class);
        var directory = mock(OwnedWorkspaceRetentionArea.RunDirectory.class);
        when(workspaceArea.root()).thenReturn(Path.of(worker.workspaceRoot()));
        when(workspaceArea.mounted()).thenReturn(true);
        when(workspaceArea.noNativeWriters(runId)).thenReturn(true);
        when(workspaceArea.openRun(runId)).thenReturn(Optional.of(directory));
        when(directory.hasContentsToDelete()).thenReturn(true);
        when(directory.deleteContents(any())).thenAnswer(call -> {
            assertTrue(call.<BooleanSupplier>getArgument(0).getAsBoolean());
            long bytes = Files.size(code);
            FileSystemUtils.deleteRecursively(root.resolve("main"));
            return bytes;
        });
        var workspaceCleanup = new OwnedRunWorkspaceRetention(worker, registry, activities,
                new OwnedWorkspaceRetentionStoreImpl(jdbc, changes), workspaceArea, retentionSettings,
                disks, clock, cleanupLogs, transactionManager);
        GateReviewCycleEntity cycle = cycles.save(cycle());
        slots.save(slot(cycle.getId(), TeamRole.QA));
        comments.save(comment(UUID.randomUUID(), UUID.randomUUID(), time));
        try {
            settings.updateWorkspaceRetentionDaysTerminal(1, "test");
            settings.updateDiskMinFreeGb(0, "test");
            assertEquals(1, workspaceCleanup.cleanup("test", false).deletedRunCount());
            assertFalse(Files.exists(root.resolve("main")));
            assertNotNull(runs.findById(runId).orElseThrow().getClearedAt());
            assertTrue(gates.findById(gateId).isPresent());
            assertTrue(cycles.findByGateId(gateId).isPresent());
            assertEquals(1, slots.findByCycleId(cycle.getId()).size());
            assertEquals(1, comments.findByGateIdOrderByCreatedAtAscIdAsc(gateId).size());
        } finally {
            settings.updateWorkspaceRetentionDaysTerminal(retention, "test");
            settings.updateDiskMinFreeGb(minDisk, "test");
            jdbc.update("delete from run_workspace_cleanup_log where run_id = ?", runId);
        }
    }

    private void saveVerdict(UUID slotId, UUID ownerId, String username) {
        tx.executeWithoutResult(status -> {
            var slot = slots.findByIdForUpdate(slotId).orElseThrow();
            slot.setReviewerUserId(ownerId);
            slot.setReviewerUsername(username);
            slot.setClaimedAt(time);
            slot.setDecidedAt(time);
            slot.setStatus(GateReviewSlotStatus.APPROVED);
            slots.save(slot);
        });
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("barrier timed out");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private RunEntity run(UUID id) {
        return RunEntity.builder().id(id).projectId(RunTestProjects.activeProject(projectRepository)).targetBranch("main")
                .flowCanonicalName("test/review").flowSnapshotJson("{}").checkpointMode("PER_ATTEMPT").status(RunStatus.COMPLETED)
                .currentNodeId("approval").featureRequest("persistence test").createdBy("test").createdAt(time).build();
    }

    private GateReviewCycleEntity cycle() {
        return GateReviewCycleEntity.builder().id(UUID.randomUUID()).gateId(gateId)
                .initialVerdict(GateReviewVerdict.REWORK)
                .initialDecisionPayloadJson("{\"instruction\":\"revise\",\"keep_changes\":true}")
                .initiatedByUserId(UUID.randomUUID()).initiatedByUsername("assignee-at-start")
                .status(GateReviewCycleStatus.IN_PROGRESS).startedAt(time).build();
    }

    private GateReviewSlotEntity slot(UUID cycleId, TeamRole role) {
        return GateReviewSlotEntity.builder().id(UUID.randomUUID()).reviewCycleId(cycleId)
                .reviewerRole(role).status(GateReviewSlotStatus.PENDING).build();
    }

    private GateReviewCommentEntity comment(UUID id, UUID author, Instant createdAt) {
        return GateReviewCommentEntity.builder().id(id).gateId(gateId).authorUserId(author)
                .authorUsername("author-snapshot").authorRole("QA").repositoryAlias("api")
                .filePath("src/Foo.java").diffSide("HEAD").baseSha("a".repeat(40)).headSha("b".repeat(64))
                .startLine(4).startColumn(2).endLine(8).endColumn(12)
                .selectedText("immutable snippet\nline 2").body("comment body")
                .createdAt(createdAt).clientRequestId(UUID.randomUUID()).build();
    }
}
