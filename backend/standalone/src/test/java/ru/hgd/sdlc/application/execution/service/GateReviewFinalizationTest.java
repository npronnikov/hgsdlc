package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.hgd.sdlc.application.execution.GateCommandStateWriter;
import ru.hgd.sdlc.application.execution.GateDecisionTxService;
import ru.hgd.sdlc.application.execution.command.*;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCommentRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunStepAction.Outcome;
import ru.hgd.sdlc.runtime.support.ScheduledRunTestFixtures;
import ru.hgd.sdlc.application.execution.result.AcceptedGateReply;
import ru.hgd.sdlc.application.execution.support.ContentHashing;
import ru.hgd.sdlc.application.execution.support.GateApproveCommitService;
import ru.hgd.sdlc.application.execution.support.GateCommitIdentityResolver;
import ru.hgd.sdlc.application.execution.support.GateDecisionPreparation;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.project.ProjectCommitSettingsService;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.project.GateCommitIdentityMode;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Files;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class GateReviewFinalizationTest extends GateReviewDecisionTestBase {
    @Autowired ProjectCommitSettingsService commitSettings;
    @Autowired GateReviewCommentService comments;
    @Autowired GitReviewService gitReview;
    @Autowired RunCodeEditService codeEdits;
    @Autowired StepContextResolver stepContext;
    @Autowired InstructionTemplateRenderer templates;
    @SpyBean GateApproveCommitService commits;
    @SpyBean GateDecisionTxService transitions;
    @SpyBean ExecutionRunRepository approvalRuns;
    @Autowired ExecutionRunScheduleRepository schedules;
    @SpyBean GateCommandStateWriter commandState;
    @SpyBean GateReviewCommentRepository commentRows;
    @SpyBean GateDecisionPreparation decisionPreparation;
    @SpyBean RevisitWorkspaceService revisit;
    @Autowired OwnedAcpProcessState acpState;
    @Autowired RunActivityRegistry activities;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void approvalUsesFrozenPlatformIdentityAndSavedReviewInitiator(boolean viaReview) throws Exception {
        enablePlatformIdentity();
        assignee.setUsername("Alice_QA.2");
        if (viaReview) {
            start(GateReviewVerdict.APPROVE);
            vote(gate.getId(), decision(0, TeamRole.QA, GateReviewVerdict.APPROVE), actor(TeamRole.QA));
            vote(gate.getId(), decision(1, TeamRole.SA, GateReviewVerdict.APPROVE), actor(TeamRole.SA));
        } else {
            var request = new ApproveGateCommand(gate.getResourceVersion(), "approved", null);
            assertThrows(ValidationException.class, () -> admission.acceptApproval(gate.getId(), request, null, assignee));
            assertEquals(0, receiptCount());
            assertNull(pendingGate());
            assertEquals(202, admission.acceptApproval(gate.getId(), request, key(), assignee).status());
        }
        var identity = objectMapper.treeToValue(acceptedCommand().path("approval_identity"),
                GateCommitIdentityResolver.ApprovalIdentity.class);
        assertEquals("Alice_QA.2", identity.authorName());
        assertEquals("Alice_QA.2@hgsdlc.com", identity.authorEmail());
        assertEquals("Runtime Test", identity.committerName());
        assertEquals(identity, objectMapper.readValue(objectMapper.writeValueAsString(identity),
                GateCommitIdentityResolver.ApprovalIdentity.class));
        commitSettings.update(run.getProjectId(), GateCommitIdentityMode.TECHNICAL,
                commitSettings.get(run.getProjectId()).resourceVersion());
        settingsService.updateCatalogSettings(null, null, null, null, null, null, null, null, null,
                null, "New Local", "new@example.com", "test");
        assertTrue(apply());
        assertTrue(git("log", "-1", "--format=%B").contains("Approved-By: Alice_QA.2"));
        assertEquals(List.of(identity.authorName(), identity.authorEmail(), identity.committerName(), identity.committerEmail()),
                git("show", "-s", "--format=%an%n%ae%n%cn%n%ce", "HEAD").lines().toList());
        verify(commits).commitApproveRepositories(any(), any(), any(), eq("Alice_QA.2"), eq(identity), any());
    }

    @Test
    void acceptedGateCommandStillAppliesOnceAfterReceiptRetentionExpires() throws Exception {
        String key = key();
        var request = new ApproveGateCommand(gate.getResourceVersion(), "approval before retention expiry", null);
        assertEquals(202, admission.acceptApproval(gate.getId(), request, key, assignee).status());
        var expiredAt = java.time.OffsetDateTime.now().minusHours(25);
        jdbcTemplate.update("UPDATE idempotency_keys SET completed_at=? WHERE idempotency_key=?", expiredAt, key);
        var repository = fixtureContext.getBean(ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository.class);
        var transaction = new org.springframework.transaction.support.TransactionTemplate(
                fixtureContext.getBean(org.springframework.transaction.PlatformTransactionManager.class));
        assertEquals(1, transaction.<Integer>execute(status -> repository.deleteCompletedBefore(
                repository.databaseNow().minus(java.time.Duration.ofHours(24)), 1000)));
        assertEquals(0, receiptCount());
        assertNotNull(pendingGate());
        assertTrue(apply());
        assertEquals(GateStatus.APPROVED, savedGate().getStatus());
        assertEquals(1, gateTransitionCount());
        assertNull(pendingGate());
        assertThrows(ConflictException.class, () -> admission.acceptApproval(gate.getId(), request, key, assignee));
        assertEquals(1, gateTransitionCount());
    }

    @Test
    void invalidLegacyAndMissingHumanLoginFailBeforeGit() throws Exception {
        String baseline = git("rev-parse", "HEAD");
        enablePlatformIdentity();
        assignee.setUsername("legacy name");
        assertThrows(ValidationException.class, () -> admission.acceptApproval(gate.getId(),
                new ApproveGateCommand(gate.getResourceVersion(), null, null), key(), assignee));
        assertEquals(0, receiptCount());
        assertNull(pendingGate());
        // Missing user login can only be injected by a synthetic actor; reject it before Git in the owner command guard.
        assignee.setUsername(null);
        assertEquals(202, admission.acceptApproval(gate.getId(),
                new ApproveGateCommand(gate.getResourceVersion(), null, null), key(), assignee).status());
        assertFalse(apply());
        assertEquals("ACCEPTED", command().path("status").asText());
        assertEquals(baseline, git("rev-parse", "HEAD"));
        assertEquals(0, gateTransitionCount());
        verify(commits, never()).commitApproveRepositories(any(), any(), any(), any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void changedOrMissingAcceptedApprovalIdentityCannotApplyWithInvalidGateVersion(boolean missing) throws Exception {
        String baseline = git("rev-parse", "HEAD");
        enablePlatformIdentity();
        approve(key());
        var current = savedGate();
        var payload = (ObjectNode) objectMapper.readTree(current.getPayloadJson());
        var entry = (ObjectNode) payload.path("worker_commands").get(0);
        if (missing) entry.remove("approval_identity");
        else ((ObjectNode) entry.path("approval_identity")).put("authorName", "Intruder");
        current.setPayloadJson(objectMapper.writeValueAsString(payload));
        gateInstanceRepository.save(current);
        assertFalse(apply());
        assertEquals(baseline, git("rev-parse", "HEAD"));
        assertEquals(0, gateTransitionCount());
        assertEquals(1, receiptCount());
        verify(commits, never()).commitApproveRepositories(any(), any(), any(), any(), any(), any());
    }

    @Test
    void acceptedApprovalRejectsChangedAttemptVersionBeforeGit() throws Exception {
        String baseline = git("rev-parse", "HEAD");
        var key = key();
        var request = new ApproveGateCommand(gate.getResourceVersion(), "approved", null);
        var accepted = admission.acceptApproval(gate.getId(), request, key, assignee);
        assertEquals(202, accepted.status());
        var frozen = acceptedCommand().deepCopy();
        var queued = savedRun();
        var pendingGate = savedGate();
        var attempt = executions.findById(execution.getId()).orElseThrow();
        attempt.setStepSummaryJson("{\"concurrent_edit\":true}");
        attempt = executions.save(attempt);
        long changedAttemptVersion = attempt.getResourceVersion();

        assertFalse(apply());
        assertEquals(baseline, git("rev-parse", "HEAD"));
        verify(commits, never()).commitApproveRepositories(any(), any(), any(), any(), any(), any());
        assertEquals(RunStatus.QUEUED, savedRun().getStatus());
        assertEquals(queued.getResourceVersion(), savedRun().getResourceVersion());
        assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, savedGate().getStatus());
        assertEquals(pendingGate.getResourceVersion(), savedGate().getResourceVersion());
        assertNull(savedGate().getClosedAt());
        var retained = executions.findById(execution.getId()).orElseThrow();
        assertEquals(NodeExecutionStatus.WAITING_GATE, retained.getStatus());
        assertEquals(changedAttemptVersion, retained.getResourceVersion());
        assertEquals("{\"concurrent_edit\":true}", retained.getStepSummaryJson());
        assertEquals(gate.getId(), pendingGate());
        assertEquals(frozen, acceptedCommand());
        assertEquals(0, gateTransitionCount());
        assertEquals(1, auditEventRepository.findByRunIdOrderBySequenceNoAsc(run.getId()).stream()
                .filter(event -> "gate_worker_command_blocked".equals(event.getEventType())).count());
        assertEquals(accepted, admission.acceptApproval(gate.getId(), request, key, assignee));
        assertEquals(1, receiptCount());
    }

    @Test
    void acceptedApprovalNormalizesOptimisticConflictAndRollsBackAggregate() throws Exception {
        UUID scheduleId = ScheduledRunTestFixtures.attach(fixtureContext, run.getId(), "waiting_gate");
        var key = key();
        var request = new ApproveGateCommand(gate.getResourceVersion(), "approved", null);
        var accepted = admission.acceptApproval(gate.getId(), request, key, assignee);
        assertEquals(202, accepted.status());
        var queued = savedRun();
        var pendingGate = savedGate();
        var attempt = executions.findById(execution.getId()).orElseThrow();
        var frozen = acceptedCommand().deepCopy();
        long auditCount = auditEventRepository.countByRunId(run.getId());
        assertEquals("queued", schedules.findById(scheduleId).orElseThrow().getLastRunStatus());

        doThrow(new OptimisticLockingFailureException("simulated ordinary approval conflict"))
                .when(approvalRuns).flush();
        try {
            var conflict = assertThrows(ConflictException.class, this::apply);
            assertEquals("Gate approval conflicted with another update", conflict.getMessage());
            assertEquals(RunStatus.QUEUED, savedRun().getStatus());
            assertEquals(queued.getResourceVersion(), savedRun().getResourceVersion());
            assertEquals(queued.getCurrentNodeId(), savedRun().getCurrentNodeId());
            assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, savedGate().getStatus());
            assertEquals(pendingGate.getResourceVersion(), savedGate().getResourceVersion());
            assertNull(savedGate().getClosedAt());
            var retained = executions.findById(execution.getId()).orElseThrow();
            assertEquals(NodeExecutionStatus.WAITING_GATE, retained.getStatus());
            assertEquals(attempt.getResourceVersion(), retained.getResourceVersion());
            assertEquals(auditCount, auditEventRepository.countByRunId(run.getId()));
            assertEquals(0, gateTransitionCount());
            assertEquals("queued", schedules.findById(scheduleId).orElseThrow().getLastRunStatus());
            assertEquals(gate.getId(), pendingGate());
            assertEquals(frozen, acceptedCommand());
            assertEquals(1, receiptCount());
            assertEquals(accepted, admission.acceptApproval(gate.getId(), request, key, assignee));
        } finally {
            doCallRealMethod().when(approvalRuns).flush();
        }
        String headAfterEffect = git("rev-parse", "HEAD");
        assertTrue(apply());
        assertEquals(headAfterEffect, git("rev-parse", "HEAD"));
        assertEquals(GateStatus.APPROVED, savedGate().getStatus());
        assertEquals(NodeExecutionStatus.SUCCEEDED, executions.findById(execution.getId()).orElseThrow().getStatus());
        assertEquals(1, gateTransitionCount());
        assertNull(pendingGate());
    }

    @ParameterizedTest
    @CsvSource({"APPROVE,true,false", "REWORK,true,false", "REWORK,false,false",
            "APPROVE,true,true", "REWORK,true,true", "REWORK,false,true"})
    void acceptedDecisionSurvivesTransitionRollbackAndReplaysOriginalReceipt(GateReviewVerdict verdict, boolean keepChanges,
            boolean viaReview) throws Exception {
        var key = key();
        var approval = new ApproveGateCommand(gate.getResourceVersion(), "approve", null);
        var rework = new ReworkGateCommand(gate.getResourceVersion(), "reason", "repair", keepChanges, "new_session", null);
        Supplier<?> submit;
        if (viaReview) {
            reviews.startReview(gate.getId(), new StartGateReviewCommand(gate.getResourceVersion(), verdict,
                    "initial", verdict == GateReviewVerdict.REWORK ? rework : null, UUID.randomUUID()), assignee);
            vote(gate.getId(), decision(0, TeamRole.QA, verdict), actor(TeamRole.QA));
            var reviewer = actor(TeamRole.SA);
            var last = new SubmitGateReviewDecisionCommand(1L, TeamRole.SA, verdict, null, UUID.fromString(key));
            submit = () -> vote(gate.getId(), last, reviewer);
        } else {
            submit = verdict == GateReviewVerdict.APPROVE
                    ? () -> admission.acceptApproval(gate.getId(), approval, key, assignee)
                    : () -> admission.acceptRework(gate.getId(), GateKind.HUMAN_APPROVAL, rework, key, assignee);
        }
        String originalHead = git("rev-parse", "HEAD");
        var accepted = submit.get();
        var frozen = acceptedCommand().deepCopy();
        var acceptedRun = savedRun();
        var acceptedAttempt = executions.findById(execution.getId()).orElseThrow();
        var target = AopTestUtils.<GateDecisionTxService>getUltimateTargetObject(transitions);
        if (verdict == GateReviewVerdict.APPROVE) {
            doAnswer(call -> { call.callRealMethod(); throw new IllegalStateException("approval transition rolled back"); })
                    .when(target).completeAcceptedGateApproval(any(), any(), any(), any(), any(), any());
        } else {
            doAnswer(call -> { call.callRealMethod(); throw new IllegalStateException("rework transition rolled back"); })
                    .when(target).completeAcceptedGateRework(any(), any(), any(), any(), any(), any());
        }
        assertThrows(IllegalStateException.class, this::apply);
        assertEquals(RunStatus.QUEUED, savedRun().getStatus());
        assertEquals(acceptedRun.getResourceVersion(), savedRun().getResourceVersion());
        assertEquals(gate.getId(), pendingGate());
        assertNull(savedGate().getClosedAt());
        assertEquals(acceptedAttempt.getResourceVersion(), executions.findById(execution.getId()).orElseThrow().getResourceVersion());
        assertEquals(NodeExecutionStatus.WAITING_GATE, executions.findById(execution.getId()).orElseThrow().getStatus());
        assertEquals(frozen, acceptedCommand());
        assertEquals(0, gateTransitionCount());
        assertEquals(viaReview ? 3 : 1, receiptCount());
        assertEquals(0, incompleteReceipts());
        assertEquals(accepted, submit.get());
        String headAfterEffect = git("rev-parse", "HEAD");
        if (verdict == GateReviewVerdict.APPROVE) assertNotEquals(originalHead, headAfterEffect);
        else if (!keepChanges) assertFalse(Files.exists(repository().resolve("review.txt")));
        reset(transitions);
        assertTrue(apply());
        assertEquals(verdict == GateReviewVerdict.APPROVE ? GateStatus.APPROVED : GateStatus.REWORK_REQUESTED,
                savedGate().getStatus());
        assertEquals("APPLIED", command().path("status").asText());
        assertEquals(verdict == GateReviewVerdict.APPROVE ? "done" : "work", savedRun().getCurrentNodeId());
        assertEquals(NodeExecutionStatus.SUCCEEDED, executions.findById(execution.getId()).orElseThrow().getStatus());
        assertEquals(1, gateTransitionCount());
        assertEquals(headAfterEffect, git("rev-parse", "HEAD"));
        assertEquals(accepted, submit.get());
        assertEquals(1, gateTransitionCount());
        assertNull(pendingGate());
        assertEquals(0, incompleteReceipts());
    }

    @ParameterizedTest
    @EnumSource(GateReviewVerdict.class)
    void ownerTelemetryDuringGitOrRestoreDoesNotInvalidateAnAcceptedDecision(GateReviewVerdict verdict) throws Exception {
        if (verdict == GateReviewVerdict.APPROVE) approve(key());
        else admission.acceptRework(gate.getId(), GateKind.HUMAN_APPROVAL,
                new ReworkGateCommand(gate.getResourceVersion(), null, "repair", false, "new_session", null), key(), assignee);
        var before = savedRun().getResourceVersion();
        var now = Instant.now();
        var telemetry = new OwnedAcpProcessState.ProcessState(AcpProcessStatus.IDLE, 2147483647L, now, now, "test-telemetry");
        org.mockito.stubbing.Answer<Object> update = call -> {
            var result = call.callRealMethod();
            assertTrue(acpState.record(acpState.snapshot(worker.identity(), run.getId()).orElseThrow(), telemetry));
            assertEquals(before, savedRun().getResourceVersion());
            return result;
        };
        if (verdict == GateReviewVerdict.APPROVE) {
            doAnswer(update).when(decisionPreparation).prepareApproval(any(), any(), any(), any(), any(), any(), any(), any());
        } else {
            doAnswer(update).when(decisionPreparation).prepareRework(any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
        }
        assertTrue(apply());
        assertEquals(verdict == GateReviewVerdict.APPROVE ? GateStatus.APPROVED : GateStatus.REWORK_REQUESTED, savedGate().getStatus());
        assertEquals(1, gateTransitionCount());
        assertNull(pendingGate());
    }

    @Test
    void finalAssigneeReworkTransitionRollbackRetainsAcceptedDiscussionAndReceipt() throws Exception {
        start(GateReviewVerdict.APPROVE);
        vote(gate.getId(), decision(0, TeamRole.QA, GateReviewVerdict.REWORK), actor(TeamRole.QA));
        vote(gate.getId(), decision(1, TeamRole.SA, GateReviewVerdict.APPROVE), actor(TeamRole.SA));
        var root = comments.create(gate.getId(), comment("final-phase accepted feedback", true, assignee), assignee);
        String key = key();
        var request = new ReworkGateCommand(savedGate().getResourceVersion(), "final reason", "final frozen instruction", false, "new_session", null);
        var accepted = admission.acceptRework(gate.getId(), GateKind.HUMAN_APPROVAL, request, key, assignee);
        var frozen = acceptedCommand().deepCopy();
        String instruction = frozen.path("discussion").path("instruction").asText();
        assertTrue(instruction.contains("final frozen instruction"));
        assertTrue(instruction.contains("final reason"));
        assertTrue(instruction.contains("final-phase accepted feedback"));
        assertTrue(frozen.path("discussion").toString().contains(root.getId().toString()));
        var receiptIdentity = jdbcTemplate.queryForMap("select id, scope, request_hash, created_at from idempotency_keys where idempotency_key=?", key);
        var target = AopTestUtils.<GateDecisionTxService>getUltimateTargetObject(transitions);
        doAnswer(call -> { call.callRealMethod(); throw new IllegalStateException("before final rework commit"); })
                .when(target).completeAcceptedGateRework(any(), any(), any(), any(), any(), any());
        assertThrows(IllegalStateException.class, this::apply);
        assertEquals(GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION, savedGate().getStatus());
        assertEquals(GateReviewCycleStatus.RETURNED_TO_ASSIGNEE, savedCycle().getStatus());
        assertNull(savedGate().getClosedAt());
        assertEquals(NodeExecutionStatus.WAITING_GATE, executions.findById(execution.getId()).orElseThrow().getStatus());
        assertEquals(RunStatus.QUEUED, savedRun().getStatus());
        assertEquals(frozen, acceptedCommand());
        assertEquals(0, gateTransitionCount());
        assertEquals(0, incompleteReceipts());
        assertFalse(Files.exists(repository().resolve("review.txt")));
        reset(transitions);
        assertTrue(apply());
        assertEquals(GateStatus.REWORK_REQUESTED, savedGate().getStatus());
        assertEquals("work", savedRun().getCurrentNodeId());
        assertEquals(instruction, payload().path("instruction").asText());
        assertEquals(1, gateTransitionCount());
        assertEquals(1, jdbcTemplate.queryForObject("select count(*) from audit_events where event_type='revisit_workspace_restored'", Integer.class));
        assertEquals(receiptIdentity, jdbcTemplate.queryForMap("select id, scope, request_hash, created_at from idempotency_keys where idempotency_key=?", key));
        assertEquals(accepted, admission.acceptRework(gate.getId(), GateKind.HUMAN_APPROVAL, request, key, assignee));
    }

    @Test
    void fileSaveWaitsForOwnerApplicationAndRejectsPendingCommandAfterIoFailure() throws Exception {
        String previous = Files.readString(repository().resolve("review.txt"));
        var accepted = approve(key());
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var editing = new CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            assertTrue(release.await(10, TimeUnit.SECONDS));
            throw new IllegalStateException("Git unavailable");
        }).when(commits).commitApproveRepositories(any(), any(), any(), any(), any(), any());
        try (var pool = Executors.newFixedThreadPool(2)) {
            var application = pool.submit(() -> assertThrows(IllegalStateException.class, this::apply));
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            var save = pool.submit(() -> {
                editing.countDown();
                return assertThrows(ConflictException.class, () -> codeEdits.saveFile(run.getId(), "main/review.txt", "late edit\n",
                        ContentHashing.sha256Hex(previous)));
            });
            assertTrue(editing.await(10, TimeUnit.SECONDS));
            try { assertThrows(java.util.concurrent.TimeoutException.class, () -> save.get(250, TimeUnit.MILLISECONDS)); }
            finally { release.countDown(); }
            application.get(20, TimeUnit.SECONDS);
            save.get(20, TimeUnit.SECONDS);
        } finally { release.countDown(); }
        assertEquals(previous, Files.readString(repository().resolve("review.txt")));
        assertEquals(accepted.commandId().toString(), acceptedCommand().path("command_id").asText());
        assertEquals(0, gateTransitionCount());
        reset(commits);
        assertTrue(apply());
        assertEquals(1, gateTransitionCount());
    }

    @Test
    void reworkIoFailureRetainsFrozenCheckpointInstructionAndReceiptUntilAtomicRetry() throws Exception {
        var request = new ReworkGateCommand(gate.getResourceVersion(), "rework", "frozen repair", false, "new_session", null);
        var key = key();
        var accepted = admission.acceptRework(gate.getId(), GateKind.HUMAN_APPROVAL, request, key, assignee);
        var frozen = acceptedCommand().deepCopy();
        doThrow(new IllegalStateException("workspace unavailable")).when(revisit)
                .prepareOwnedRevisit(any(), any(), any(), anyBoolean(), any(), any());
        assertThrows(IllegalStateException.class, this::apply);
        assertEquals(frozen, acceptedCommand());
        assertEquals(gate.getId(), pendingGate());
        assertEquals(0, gateTransitionCount());
        assertEquals(0, incompleteReceipts());
        assertTrue(Files.exists(repository().resolve("review.txt")));
        reset(revisit);
        assertTrue(apply());
        assertFalse(Files.exists(repository().resolve("review.txt")));
        assertEquals(1, gateTransitionCount());
        assertEquals(frozen.path("discussion").path("instruction").asText(), payload().path("instruction").asText());
        assertEquals(accepted, admission.acceptRework(gate.getId(), GateKind.HUMAN_APPROVAL, request, key, assignee));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void composedReworkPreservesExactInstructionForDirectAndAutomaticReviewFinalization(boolean viaReview) throws Exception {
        comments.create(gate.getId(), comment("unchecked code comment", false, assignee), assignee);
        comments.create(gate.getId(), comment("unchecked general discussion", true, assignee), assignee);
        gate = savedGate();
        String expected = "Manual instruction\n\nmain/review.txt · HEAD · L1:1–L1:8\n• selected review comment";
        var command = new ReworkGateCommand(gate.getResourceVersion(), "decision comment remains separate",
                expected, true, "new_session", null, true);
        if (viaReview) {
            var started = reviews.startReview(gate.getId(), new StartGateReviewCommand(gate.getResourceVersion(),
                    GateReviewVerdict.REWORK, command.comment(), command, UUID.randomUUID()), assignee);
            assertTrue(objectMapper.readTree(started.cycle().initialDecisionPayloadJson()).path("reviewCommentsIncluded").asBoolean());
            vote(gate.getId(), new SubmitGateReviewDecisionCommand(0L, TeamRole.QA, GateReviewVerdict.REWORK,
                    "qa decision evidence", UUID.randomUUID()), actor(TeamRole.QA));
            vote(gate.getId(), new SubmitGateReviewDecisionCommand(1L, TeamRole.SA, GateReviewVerdict.REWORK,
                    "sa decision evidence", UUID.randomUUID()), actor(TeamRole.SA));
        } else admission.acceptRework(gate.getId(), GateKind.HUMAN_APPROVAL, command, key(), assignee);
        assertEquals(expected, acceptedCommand().path("discussion").path("instruction").asText());
        assertTrue(apply());
        assertEquals(GateStatus.REWORK_REQUESTED, savedGate().getStatus());
        assertEquals(expected, renderedReworkInstruction());
        assertEquals(1, gateTransitionCount());
    }

    @Test
    void lastVoteAndOutcomeCommandRollbackTogetherBeforeAcceptance() throws Exception {
        start(GateReviewVerdict.APPROVE);
        vote(gate.getId(), decision(0, TeamRole.QA, GateReviewVerdict.APPROVE), actor(TeamRole.QA));
        var sa = actor(TeamRole.SA);
        var last = decision(1, TeamRole.SA, GateReviewVerdict.APPROVE);
        var target = AopTestUtils.<GateCommandStateWriter>getUltimateTargetObject(commandState);
        doAnswer(call -> { call.callRealMethod(); throw new IllegalStateException("before final vote transaction commit"); })
                .when(target).save(any(), any(), eq("gate_review_outcome_accepted"), any(), any(), any());
        assertThrows(IllegalStateException.class, () -> vote(gate.getId(), last, sa));
        assertEquals(GateReviewCycleStatus.IN_PROGRESS, savedCycle().getStatus());
        assertEquals(1, savedCycle().getResourceVersion());
        assertNull(pendingGate());
        assertFalse(payload().has("worker_commands"));
        assertEquals(2, receiptCount());
        reset(commandState);
        var accepted = vote(gate.getId(), last, sa);
        assertEquals(202, accepted.status());
        assertEquals(3, receiptCount());
        assertTrue(apply());
        assertEquals(accepted, vote(gate.getId(), last, sa));
        assertEquals(1, gateTransitionCount());
    }

    @Test
    void resumedAutoCommandRevalidatesPersistedCycleBeforeGit() throws Exception {
        String baseline = git("rev-parse", "HEAD");
        start(GateReviewVerdict.APPROVE);
        vote(gate.getId(), decision(0, TeamRole.QA, GateReviewVerdict.APPROVE), actor(TeamRole.QA));
        vote(gate.getId(), decision(1, TeamRole.SA, GateReviewVerdict.APPROVE), actor(TeamRole.SA));
        var cycle = savedCycle();
        cycle.setStatus(GateReviewCycleStatus.RETURNED_TO_ASSIGNEE);
        cycles.save(cycle);
        assertThrows(ConflictException.class, this::apply);
        assertEquals(baseline, git("rev-parse", "HEAD"));
        assertEquals(0, gateTransitionCount());
    }

    @Test
    void concurrentDirectRetriesShareOneReceiptCommitAndTransition() throws Exception {
        var key = key();
        var results = GateReviewConcurrencyTest.race(() -> approve(key), () -> approve(key));
        assertEquals(results.get(0), results.get(1));
        assertInstanceOf(AcceptedGateReply.class, results.getFirst());
        assertEquals(1, receiptCount());
        assertEquals(0, gateTransitionCount());
        String base = git("rev-parse", "HEAD");
        assertTrue(apply());
        assertEquals(base, git("rev-parse", "HEAD^"));
        var committed = git("rev-parse", "HEAD");
        assertEquals(results.getFirst(), approve(key));
        assertEquals(committed, git("rev-parse", "HEAD"));
        assertEquals(1, gateTransitionCount());
        verify(wakeups).wakeAfterCommit(run.getId());
    }

    @Test
    void changedKeyBodyAndDisabledReplayActorCannotApplyAnotherFinalization() throws Exception {
        var key = key();
        approve(key);
        assertTrue(apply());
        assertThrows(ConflictException.class, () -> admission.acceptApproval(gate.getId(),
                new ApproveGateCommand(gate.getResourceVersion(), "different", null), key, assignee));
        assignee.setEnabled(false);
        assertThrows(ForbiddenException.class, () -> approve(key));
        assertEquals(1, gateTransitionCount());
        assertEquals(1, receiptCount());
    }

    @Test
    void failureAfterDatabaseCommitReplaysOriginalResultWithoutSecondTransitionOrCommit() throws Exception {
        String key = key();
        var accepted = approve(key);
        var queued = ownedWork();
        var target = AopTestUtils.<GateDecisionTxService>getUltimateTargetObject(transitions);
        doAnswer(call -> {
            call.callRealMethod();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { throw new IllegalStateException("lost application acknowledgement"); }
            });
            return null;
        }).when(target).completeAcceptedGateApproval(any(), any(), any(), any(), any(), any());
        assertThrows(IllegalStateException.class, this::apply);
        assertEquals(GateStatus.APPROVED, savedGate().getStatus());
        assertEquals("APPLIED", command().path("status").asText());
        assertNull(pendingGate());
        assertEquals(1, gateTransitionCount());
        assertEquals(1, receiptCount());
        assertEquals(0, incompleteReceipts());
        String committed = git("rev-parse", "HEAD");
        assertEquals(accepted, approve(key));
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(queued));
        assertEquals(committed, git("rev-parse", "HEAD"));
        assertEquals(1, gateTransitionCount());
    }

    @Test
    void stopDuringApprovalPreparationPreventsGitAndPreservesAcceptedReceipt() throws Exception {
        var key = key();
        var accepted = approve(key);
        var queued = ownedWork();
        var baseline = git("rev-parse", "HEAD");
        var inPreparation = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            inPreparation.countDown();
            assertTrue(release.await(10, TimeUnit.SECONDS));
            return call.callRealMethod();
        }).when(commits).commitApproveRepositories(any(), any(), any(), any(), any(), any());
        try (var pool = Executors.newSingleThreadExecutor()) {
            var owner = pool.submit(() -> {
                try (var writer = activities.enterWriter(run.getId())) {
                    return steps.processOwnedTickStep(queued);
                }
            });
            assertTrue(inPreparation.await(10, TimeUnit.SECONDS));
            try {
                stops.requestStop(run.getId(), null, locked -> {});
                assertEquals(RunStatus.STOPPING, savedRun().getStatus());
                assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, savedGate().getStatus());
                assertEquals(NodeExecutionStatus.WAITING_GATE, executions.findById(execution.getId()).orElseThrow().getStatus());
                assertEquals("ACCEPTED", command().path("status").asText());
                assertEquals(baseline, git("rev-parse", "HEAD"));
            } finally { release.countDown(); }
            assertEquals(Outcome.UNCHANGED, owner.get(20, TimeUnit.SECONDS));
        } finally { release.countDown(); }
        wakeOwnedRun(run.getId());
        waitForRunStatus(run.getId(), java.time.Duration.ofSeconds(10), RunStatus.CANCELLED);
        assertEquals(GateStatus.CANCELLED, savedGate().getStatus());
        assertEquals(NodeExecutionStatus.CANCELLED, executions.findById(execution.getId()).orElseThrow().getStatus());
        assertEquals("CANCELLED", command().path("status").asText());
        assertNull(pendingGate());
        assertEquals(accepted, approve(key));
        assertEquals(baseline, git("rev-parse", "HEAD"));
        assertEquals(0, gateTransitionCount());
    }

    @Test
    void acceptedApprovalRejectsWorkspaceMutationAndDoesNotApplyAfterStop() throws Exception {
        String content = Files.readString(repository().resolve("review.txt"));
        String head = git("rev-parse", "HEAD");
        var key = key();
        var accepted = approve(key);
        var queued = ownedWork();
        assertThrows(ConflictException.class, () -> codeEdits.saveFile(run.getId(), "main/review.txt", "late edit\n",
                ContentHashing.sha256Hex(content)));
        stop();
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(queued));
        assertEquals(GateStatus.CANCELLED, savedGate().getStatus());
        assertEquals("CANCELLED", command().path("status").asText());
        assertEquals(accepted, approve(key));
        assertEquals(0, gateTransitionCount());
        assertEquals(head, git("rev-parse", "HEAD"));
        assertEquals(content, Files.readString(repository().resolve("review.txt")));
    }

    @Test
    void cancelledReviewOutcomeNeverExecutesAgainAndReviewerReplayRemainsAvailable() throws Exception {
        start(GateReviewVerdict.APPROVE);
        vote(gate.getId(), decision(0, TeamRole.QA, GateReviewVerdict.APPROVE), actor(TeamRole.QA));
        var sa = actor(TeamRole.SA);
        var last = decision(1, TeamRole.SA, GateReviewVerdict.APPROVE);
        var accepted = vote(gate.getId(), last, sa);
        var queued = ownedWork();
        stop();
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(queued));
        assertEquals(GateStatus.CANCELLED, savedGate().getStatus());
        assertEquals(GateReviewCycleStatus.COMPLETED_UNANIMOUS, savedCycle().getStatus());
        assertEquals(accepted, vote(gate.getId(), last, sa));
        assertEquals(3, receiptCount());
        assertEquals(0, gateTransitionCount());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void directReworkExposesDecisionCommentThroughSingleInstructionField(boolean keyed) throws Exception {
        var command = new ReworkGateCommand(gate.getResourceVersion(), "direct decision feedback\nsecond line",
                "direct repair instruction", true, "new_session", null);
        if (!keyed) {
            assertThrows(ValidationException.class, () -> admission.acceptRework(gate.getId(), GateKind.HUMAN_APPROVAL, command, null, assignee));
            assertEquals(0, receiptCount());
            assertNull(pendingGate());
        }
        admission.acceptRework(gate.getId(), GateKind.HUMAN_APPROVAL, command, key(), assignee);
        assertTrue(apply());
        String instruction = renderedReworkInstruction();
        assertTrue(instruction.contains("direct repair instruction"));
        assertTrue(instruction.contains("direct decision feedback\n> second line"));
        assertTrue(instruction.contains(assignee.getUsername()));
        assertTrue(instruction.contains("DEV"));
        assertEquals("direct decision feedback\nsecond line", objectMapper.readTree(
                executions.findById(execution.getId()).orElseThrow().getStepSummaryJson()).path("comment").asText());
    }

    @ParameterizedTest
    @EnumSource(GateReviewVerdict.class)
    void finalReworkPreservesInitialAndFinalDecisionsAndEveryReviewerComment(GateReviewVerdict initialVerdict) throws Exception {
        reviews.startReview(gate.getId(), new StartGateReviewCommand(gate.getResourceVersion(), initialVerdict,
                "initial decision feedback", initialVerdict == GateReviewVerdict.REWORK
                ? new ReworkGateCommand(null, null, "initial repair instruction", true, "new_session", null) : null,
                UUID.randomUUID()), assignee);
        var qa = actor(TeamRole.QA);
        var sa = actor(TeamRole.SA);
        vote(gate.getId(), new SubmitGateReviewDecisionCommand(0L, TeamRole.QA,
                GateReviewVerdict.REWORK, "qa decision feedback", UUID.randomUUID()), qa);
        vote(gate.getId(), new SubmitGateReviewDecisionCommand(1L, TeamRole.SA,
                GateReviewVerdict.APPROVE, "sa decision feedback", UUID.randomUUID()), sa);
        comments.create(gate.getId(), comment("final general discussion", true, assignee), assignee);
        var command = new ReworkGateCommand(savedGate().getResourceVersion(), "final decision feedback",
                "final repair instruction", true, "new_session", null);
        admission.acceptRework(gate.getId(), GateKind.HUMAN_APPROVAL, command, key(), assignee);
        assertTrue(apply());
        String instruction = renderedReworkInstruction();
        for (String expected : List.of("initial decision feedback", "qa decision feedback", "sa decision feedback",
                "final decision feedback", "final repair instruction", "final general discussion",
                assignee.getUsername(), qa.getUsername(), sa.getUsername(), "DEV", "QA", "SA")) {
            assertTrue(instruction.contains(expected), expected);
        }
        if (initialVerdict == GateReviewVerdict.REWORK) assertTrue(instruction.contains("initial repair instruction"));
        assertTrue(instruction.contains("Initial assignee decision\nAuthor: " + assignee.getUsername() + " (DEV)"));
        assertTrue(instruction.contains("Reviewer decision\nAuthor: " + qa.getUsername() + " (QA)\nVerdict: REWORK"));
        assertTrue(instruction.contains("Reviewer decision\nAuthor: " + sa.getUsername() + " (SA)\nVerdict: APPROVE"));
        assertTrue(instruction.contains("Final assignee decision\nAuthor: " + assignee.getUsername() + " (DEV)"));
        assertTrue(instruction.indexOf("initial decision feedback") < instruction.indexOf("final decision feedback"));
        assertEquals(1, instruction.split("final repair instruction", -1).length - 1);
        assertEquals(1, gateTransitionCount());
        assertEquals(GateReviewCycleStatus.RETURNED_TO_ASSIGNEE, savedCycle().getStatus());
        assertEquals("changed\n", Files.readString(repository().resolve("review.txt")));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void discardReworkRestoresStagedIndexEvenWhenWorkingTreeMatchesCheckpoint(boolean retry) throws Exception {
        var file = repository().resolve("review.txt");
        git("add", "review.txt");
        Files.delete(file);
        var command = new ReworkGateCommand(gate.getResourceVersion(), null, "repair", false, "new_session", null);
        admission.acceptRework(gate.getId(), GateKind.HUMAN_APPROVAL, command, key(), assignee);
        if (retry) {
            var target = AopTestUtils.<GateDecisionTxService>getUltimateTargetObject(transitions);
            doThrow(new IllegalStateException("before transition")).when(target)
                    .completeAcceptedGateRework(any(), any(), any(), any(), any(), any());
            assertThrows(IllegalStateException.class, this::apply);
            assertEquals(0, gateTransitionCount());
            reset(transitions);
        }
        assertTrue(apply());
        assertFalse(Files.exists(file));
        assertEquals("", git("diff", "--cached", "--name-only"));
        assertEquals(1, gateTransitionCount());
    }

    @Test
    void changedFrozenCheckpointRejectsRetryBeforeAdditionalWorkspaceMutation() throws Exception {
        var command = new ReworkGateCommand(gate.getResourceVersion(), null, "repair", false, "new_session", null);
        admission.acceptRework(gate.getId(), GateKind.HUMAN_APPROVAL, command, key(), assignee);
        var target = AopTestUtils.<GateDecisionTxService>getUltimateTargetObject(transitions);
        doThrow(new IllegalStateException("before transition")).when(target)
                .completeAcceptedGateRework(any(), any(), any(), any(), any(), any());
        assertThrows(IllegalStateException.class, this::apply);
        var work = executions.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(), "work").orElseThrow();
        work.setCheckpointRef("refs/changed/checkpoint");
        executions.save(work);
        var file = repository().resolve("review.txt");
        Files.writeString(file, "must survive invalid retry");
        reset(transitions);
        assertThrows(ConflictException.class, this::apply);
        assertEquals("must survive invalid retry", Files.readString(file));
        assertEquals(0, gateTransitionCount());
        assertEquals(1, receiptCount());
    }

    @ParameterizedTest
    @CsvSource({"true,true", "true,false", "false,true", "false,false"})
    void commentOrReplyCommitsBeforeAcceptanceAndIsFrozenInRework(boolean root, boolean general) throws Exception {
        var base = comment("comment wins", general, assignee);
        var first = root ? null : comments.create(gate.getId(), base, assignee);
        var current = savedGate();
        var saved = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var entering = new CountDownLatch(1);
        if (root) {
            doAnswer(call -> {
                var result = call.callRealMethod();
                saved.countDown();
                assertTrue(release.await(10, TimeUnit.SECONDS));
                return result;
            }).when(commentRows).save(any());
        } else {
            doAnswer(call -> {
                var result = call.callRealMethod();
                saved.countDown();
                assertTrue(release.await(10, TimeUnit.SECONDS));
                return result;
            }).when(commentRows).saveReply(any());
        }
        try (var pool = Executors.newFixedThreadPool(2)) {
            var save = pool.submit(() -> root ? comments.create(gate.getId(), base, assignee).getId()
                    : comments.reply(gate.getId(), first.getId(), new CreateGateReviewReplyCommand("reply wins", UUID.randomUUID()), assignee).getId());
            assertTrue(saved.await(10, TimeUnit.SECONDS));
            var finish = pool.submit(() -> {
                entering.countDown();
                return admission.acceptRework(gate.getId(), GateKind.HUMAN_APPROVAL,
                        new ReworkGateCommand(current.getResourceVersion(), null, "general", true, "new_session", null), key(), assignee);
            });
            assertTrue(entering.await(10, TimeUnit.SECONDS));
            try { assertThrows(java.util.concurrent.TimeoutException.class, () -> finish.get(250, TimeUnit.MILLISECONDS)); }
            finally { release.countDown(); }
            UUID rowId = save.get(20, TimeUnit.SECONDS);
            assertEquals(202, finish.get(20, TimeUnit.SECONDS).status());
            assertTrue(acceptedCommand().path("discussion").toString().contains(rowId.toString()));
            assertTrue(acceptedCommand().path("discussion").path("instruction").asText().contains(root ? "comment wins" : "reply wins"));
            assertTrue(apply());
            assertEquals(1, gateTransitionCount());
        } finally { release.countDown(); }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void acceptedFinalizationRejectsNewCommentButReplaysAcceptedComment(boolean general) throws Exception {
        var existing = comment("accepted", general, assignee);
        var row = comments.create(gate.getId(), existing, assignee);
        var fresh = comment("late", general, assignee);
        gate = savedGate();
        approve(key());
        assertEquals(row.getId(), comments.create(gate.getId(), existing, assignee).getId());
        assertThrows(ConflictException.class, () -> comments.create(gate.getId(), fresh, assignee));
        assertTrue(apply());
        assertEquals(1, comments.list(gate.getId(), assignee).size());
        assertEquals(1, gateTransitionCount());
    }

    @Test
    void commentAndDecisionForOneOwnerRemainAtomicInEitherOrder() throws Exception {
        start(GateReviewVerdict.APPROVE);
        var qa = actor(TeamRole.QA);
        var base = comment("reviewer comment", true, qa);
        var results = GateReviewConcurrencyTest.race(() -> comments.create(gate.getId(), base, qa),
                () -> vote(gate.getId(), decision(0, TeamRole.QA, GateReviewVerdict.APPROVE), qa));
        assertTrue(results.stream().noneMatch(value -> value instanceof RuntimeException && !(value instanceof ConflictException)), results.toString());
        var slot = slots.findByCycleId(savedCycle().getId()).stream().filter(candidate -> candidate.getReviewerRole() == TeamRole.QA).findFirst().orElseThrow();
        assertEquals(GateReviewSlotStatus.APPROVED, slot.getStatus());
        assertEquals(qa.getId(), slot.getReviewerUserId());
        assertEquals(1, savedCycle().getResourceVersion());
        assertEquals(2 + comments.list(gate.getId(), qa).size(), receiptCount());
    }

    @Test
    void claimedOwnerCanFinishAfterLoginAndRoleChangeButOtherQaCannotTakeOver() throws Exception {
        start(GateReviewVerdict.APPROVE);
        var qa = actor(TeamRole.QA);
        String originalLogin = qa.getUsername();
        comments.create(gate.getId(), comment("claimed", true, qa), qa);
        var historical = slots.findByCycleId(savedCycle().getId()).stream()
                .filter(slot -> slot.getReviewerRole() == TeamRole.QA).findFirst().orElseThrow();
        historical.setReviewerUserId(qa.getId()); historical.setReviewerUsername(originalLogin);
        historical.setStatus(GateReviewSlotStatus.IN_PROGRESS); historical.setClaimedAt(Instant.now()); slots.save(historical);
        assertThrows(ForbiddenException.class, () -> vote(gate.getId(), decision(0, TeamRole.QA, GateReviewVerdict.REWORK), actor(TeamRole.QA)));
        qa.setUsername("renamed");
        qa.setTeamRole(TeamRole.DEV);
        var result = vote(gate.getId(), decision(0, TeamRole.QA, GateReviewVerdict.REWORK), qa).body().review().state();
        var slot = result.slots().stream().filter(candidate -> candidate.reviewerRole() == TeamRole.QA).findFirst().orElseThrow();
        assertEquals(qa.getId(), slot.reviewerUserId());
        assertEquals(originalLogin, slot.reviewerUsername());
        assertEquals(GateReviewSlotStatus.REWORK_REQUESTED, slot.status());
        assertEquals(3, receiptCount());
    }

    private void enablePlatformIdentity() {
        commitSettings.update(run.getProjectId(), GateCommitIdentityMode.PLATFORM_USER,
                commitSettings.get(run.getProjectId()).resourceVersion());
    }

    private AcceptedGateReply approve(String key) {
        return admission.acceptApproval(gate.getId(), new ApproveGateCommand(gate.getResourceVersion(), "approved", null), key, assignee).body();
    }

    private JsonNode payload() throws Exception { return objectMapper.readTree(savedGate().getPayloadJson()); }
    private JsonNode command() throws Exception { return payload().path("worker_commands").get(0); }
    private JsonNode acceptedCommand() throws Exception {
        var command = command();
        assertEquals("ACCEPTED", command.path("status").asText());
        return command;
    }
    private String key() { return UUID.randomUUID().toString(); }
    private int incompleteReceipts() { return jdbcTemplate.queryForObject("select count(*) from idempotency_keys where completed_at is null", Integer.class); }
    private int gateTransitionCount() { return jdbcTemplate.queryForObject("select count(*) from audit_events where event_type='transition_applied' and gate_id=?", Integer.class, gate.getId()); }

    private CreateGateReviewCommentCommand comment(String body, boolean general, User actor) {
        if (general) return new CreateGateReviewCommentCommand(null, null, null, null, null, null, null,
                null, null, body, UUID.randomUUID());
        var diff = gitReview.buildGateDiff(gate.getId(), "main/review.txt", null, actor);
        var range = new CreateGateReviewCommentCommand.SelectionRange(1, 1, 1, 8);
        var unsigned = new CreateGateReviewCommentCommand(null, null, "main", "review.txt", "HEAD", diff.baseSha(), diff.headSha(),
                range, "changed", body, UUID.randomUUID());
        String signature = comments.confirmContext(gate.getId(), unsigned, actor);
        return new CreateGateReviewCommentCommand(null, null, "main", "review.txt", "HEAD", diff.baseSha(), diff.headSha(),
                range, "changed", body, unsigned.clientRequestId(), null, signature);
    }

    private String git(String... arguments) throws Exception {
        var command = new ArrayList<>(List.of("git", "-C", repository().toString()));
        command.addAll(List.of(arguments));
        var process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), output);
        return output.trim();
    }

    private String renderedReworkInstruction() throws Exception {
        var flow = objectMapper.readValue(run.getFlowSnapshotJson(), ru.hgd.sdlc.application.catalog.workflow.result.FlowModel.class);
        String instruction = templates.renderInstruction("${step[\"approval\"].rework_instruction}", stepContext.resolve(savedRun(), flow));
        assertEquals(payload().path("instruction").asText(), instruction);
        return instruction;
    }
}
