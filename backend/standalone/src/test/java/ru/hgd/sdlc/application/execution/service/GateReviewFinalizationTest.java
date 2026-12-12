package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.SpyBean;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.command.GateApprovalTransitionCommand;
import ru.hgd.sdlc.application.execution.command.*;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.support.*;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.shared.ConflictException;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@org.springframework.test.context.event.RecordApplicationEvents
class GateReviewFinalizationTest extends GateReviewDecisionTestBase {
    @Autowired ru.hgd.sdlc.application.project.ProjectCommitSettingsService commitSettings;
    @Autowired org.springframework.test.context.event.ApplicationEvents events;
    @Autowired GateDecisionService decisions;
    @Autowired GateReviewFinalizationService finalizer;
    @Autowired RunRepositoryRepository repositories;
    @SpyBean GateApproveCommitService commits;
    @SpyBean RunStateTxService state;
    @SpyBean GateReviewRequestReceiptService receiptService;
    @Autowired GateReviewCommentService comments;
    @Autowired RunLifecycleService lifecycle;
    @Autowired RuntimeCommandService runtime;
    @SpyBean ru.hgd.sdlc.application.execution.port.out.GateReviewCommentRepository commentRows;
    @SpyBean ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository guardedGates;
    @SpyBean RevisitWorkspaceService revisit;
    @Autowired RunCodeEditService codeEdits;
    @Autowired ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig.ControllableTaskExecutor taskExecutor;
    @Autowired ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository receiptRows;
    @Autowired StepContextResolver stepContext;
    @Autowired InstructionTemplateRenderer templates;

    @Test
    void directApprovalWithoutKeyUsesLoginForTrailerAndPlatformIdentity() throws Exception {
        prepareGit();
        enablePlatformIdentity();
        assignee.setUsername("Alice_QA.2");

        decisions.approveGate(gate.getId(), new ApproveGateCommand(gate.getResourceVersion(), "approved", null), assignee);

        assertTrue(git("log", "-1", "--format=%B").contains("Approved-By: Alice_QA.2"));
        var identity = org.mockito.ArgumentCaptor.forClass(GateCommitIdentityResolver.ApprovalIdentity.class);
        verify(commits).commitApproveRepositories(any(), any(), any(), eq("Alice_QA.2"), identity.capture());
        assertEquals("Alice_QA.2", identity.getValue().authorName());
        assertEquals("Alice_QA.2@hgsdlc.com", identity.getValue().authorEmail());
        assertEquals("Runtime Test", identity.getValue().committerName());
        assertEquals(List.of(identity.getValue().authorName(), identity.getValue().authorEmail(),
                        identity.getValue().committerName(), identity.getValue().committerEmail()),
                git("show", "-s", "--format=%an%n%ae%n%cn%n%ce", "HEAD").lines().toList());
    }

    @Test
    void reservedApprovalFreezesIdentityAcrossProjectAndLocalGitSettingChanges() throws Exception {
        prepareGit();
        enablePlatformIdentity();
        assignee.setUsername("Alice_QA.2");
        var key = UUID.randomUUID();
        var command = new ApproveGateCommand(gate.getResourceVersion(), "approved", null);
        doThrow(new IllegalStateException("Git unavailable")).when(commits)
                .commitApproveRepositories(any(), any(), any(), any(), any());

        assertThrows(IllegalStateException.class, () -> decisions.approveGate(gate.getId(), command, key, assignee));
        var frozen = objectMapper.readTree(savedGate().getPayloadJson()).path(GateFinalizationIntent.PAYLOAD_KEY);
        assertEquals("Alice_QA.2", frozen.path("approvalIdentity").path("authorName").asText());
        assertEquals("Runtime Test", frozen.path("approvalIdentity").path("committerName").asText());
        var roundTrip = objectMapper.readValue(frozen.toString(), GateFinalizationIntent.class);
        assertEquals(roundTrip, objectMapper.readValue(objectMapper.writeValueAsString(roundTrip), GateFinalizationIntent.class));
        reset(commits);
        commitSettings.update(run.getProjectId(), ru.hgd.sdlc.domain.project.GateCommitIdentityMode.TECHNICAL,
                commitSettings.get(run.getProjectId()).resourceVersion());
        settingsService.updateCatalogSettings(null, null, null, null, null, null, null, null, null,
                null, "New Local", "new@example.com", "test");

        decisions.approveGate(gate.getId(), command, key, assignee);

        var identity = org.mockito.ArgumentCaptor.forClass(GateCommitIdentityResolver.ApprovalIdentity.class);
        verify(commits).commitApproveRepositories(any(), any(), any(), eq("Alice_QA.2"), identity.capture());
        assertEquals(roundTrip.approvalIdentity(), identity.getValue());
        assertTrue(git("log", "-1", "--format=%B").contains("Approved-By: Alice_QA.2"));
        assertEquals(List.of(identity.getValue().authorName(), identity.getValue().authorEmail(),
                        identity.getValue().committerName(), identity.getValue().committerEmail()),
                git("show", "-s", "--format=%an%n%ae%n%cn%n%ce", "HEAD").lines().toList());
    }

    @Test
    void invalidLegacyAndMissingHumanLoginFailBeforeGit() throws Exception {
        String baseline = prepareGit();
        enablePlatformIdentity();
        assignee.setUsername("legacy name");
        assertThrows(ru.hgd.sdlc.domain.shared.ValidationException.class,
                () -> decisions.approveGate(gate.getId(), new ApproveGateCommand(gate.getResourceVersion(), null, null), assignee));
        assignee.setUsername(null);
        assertThrows(ru.hgd.sdlc.domain.shared.ValidationException.class,
                () -> decisions.approveGate(gate.getId(), new ApproveGateCommand(gate.getResourceVersion(), null, null), assignee));
        assertEquals(baseline, git("rev-parse", "HEAD"));
        verify(commits, never()).commitApproveRepositories(any(), any(), any(), any(), any());
    }

    @Test
    void reviewCycleUsesSavedInitiatorLoginInsteadOfSystemActorId() throws Exception {
        prepareGit();
        enablePlatformIdentity();
        assignee.setUsername("Review_Initiator.2");
        start(GateReviewVerdict.APPROVE);
        reviews.reviewDecision(gate.getId(), decision(0, TeamRole.QA, GateReviewVerdict.APPROVE), actor(TeamRole.QA));
        reviews.reviewDecision(gate.getId(), decision(1, TeamRole.SA, GateReviewVerdict.APPROVE), actor(TeamRole.SA));

        var identity = org.mockito.ArgumentCaptor.forClass(GateCommitIdentityResolver.ApprovalIdentity.class);
        verify(commits).commitApproveRepositories(any(), any(), any(), eq("Review_Initiator.2"), identity.capture());
        assertEquals("Review_Initiator.2", identity.getValue().authorName());
        assertTrue(git("log", "-1", "--format=%B").contains("Approved-By: Review_Initiator.2"));
        assertEquals(List.of(identity.getValue().authorName(), identity.getValue().authorEmail(),
                        identity.getValue().committerName(), identity.getValue().committerEmail()),
                git("show", "-s", "--format=%an%n%ae%n%cn%n%ce", "HEAD").lines().toList());
    }

    @Test
    void benchmarkSystemApprovalKeepsTechnicalIdentityAndSystemTrailer() throws Exception {
        prepareGit();
        enablePlatformIdentity();
        run.setLaunchSource(RunLaunchSource.BENCHMARK);
        run = runRepository.save(run);

        decisions.approveGate(gate.getId(), new ApproveGateCommand(gate.getResourceVersion(), null, null),
                ru.hgd.sdlc.application.benchmark.BenchGatePolicyService.benchmarkSystemUser());

        var identity = org.mockito.ArgumentCaptor.forClass(GateCommitIdentityResolver.ApprovalIdentity.class);
        verify(commits).commitApproveRepositories(any(), any(), any(), eq("benchmark-system"), identity.capture());
        assertEquals(ru.hgd.sdlc.domain.project.GateCommitIdentityMode.TECHNICAL, identity.getValue().mode());
        assertTrue(git("log", "-1", "--format=%B").contains("Approved-By: benchmark-system"));
        assertEquals(List.of(identity.getValue().authorName(), identity.getValue().authorEmail(),
                        identity.getValue().committerName(), identity.getValue().committerEmail()),
                git("show", "-s", "--format=%an%n%ae%n%cn%n%ce", "HEAD").lines().toList());
    }

    @Test
    void legacyReservedIntentWithoutIdentityUsesTechnicalModeAfterProjectSwitch() throws Exception {
        prepareGit();
        var key = UUID.randomUUID();
        var command = new ApproveGateCommand(gate.getResourceVersion(), "approved", null);
        doThrow(new IllegalStateException("Git unavailable")).when(commits)
                .commitApproveRepositories(any(), any(), any(), any(), any());
        assertThrows(IllegalStateException.class, () -> decisions.approveGate(gate.getId(), command, key, assignee));
        var payload = (com.fasterxml.jackson.databind.node.ObjectNode) objectMapper.readTree(savedGate().getPayloadJson());
        var intent = (com.fasterxml.jackson.databind.node.ObjectNode) payload.path(GateFinalizationIntent.PAYLOAD_KEY);
        intent.remove("approvalIdentity");
        assertNull(objectMapper.readValue(intent.toString(), GateFinalizationIntent.class).approvalIdentity());
        var pending = savedGate();
        pending.setPayloadJson(objectMapper.writeValueAsString(payload));
        gateInstanceRepository.save(pending);
        enablePlatformIdentity();
        reset(commits);

        decisions.approveGate(gate.getId(), command, key, assignee);

        var identity = org.mockito.ArgumentCaptor.forClass(GateCommitIdentityResolver.ApprovalIdentity.class);
        verify(commits).commitApproveRepositories(any(), any(), any(), eq(assignee.getUsername()), identity.capture());
        assertEquals(ru.hgd.sdlc.domain.project.GateCommitIdentityMode.TECHNICAL, identity.getValue().mode());
        assertEquals("Runtime Test", identity.getValue().authorName());
    }

    @Test
    void changedFrozenApprovalIdentityRejectsRecoveryBeforeGitEffects() throws Exception {
        String baseline = prepareGit();
        enablePlatformIdentity();
        assignee.setUsername("Valid_Approver");
        var key = UUID.randomUUID();
        var command = new ApproveGateCommand(gate.getResourceVersion(), "approved", null);
        doThrow(new IllegalStateException("Git unavailable")).when(commits)
                .commitApproveRepositories(any(), any(), any(), any(), any());
        assertThrows(IllegalStateException.class, () -> decisions.approveGate(gate.getId(), command, key, assignee));
        reset(commits);

        var loads = new java.util.concurrent.atomic.AtomicInteger();
        var target = org.springframework.test.util.AopTestUtils
                .<ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository>getUltimateTargetObject(guardedGates);
        doAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            Optional<GateInstanceEntity> current = (Optional<GateInstanceEntity>) invocation.callRealMethod();
            if (loads.incrementAndGet() == 3) {
                GateInstanceEntity loaded = current.orElseThrow();
                var payload = (com.fasterxml.jackson.databind.node.ObjectNode) objectMapper.readTree(loaded.getPayloadJson());
                var frozen = (com.fasterxml.jackson.databind.node.ObjectNode) payload.path(GateFinalizationIntent.PAYLOAD_KEY);
                ((com.fasterxml.jackson.databind.node.ObjectNode) frozen.path("approvalIdentity"))
                        .put("authorName", "Intruder");
                String changed = objectMapper.writeValueAsString(payload);
                jdbcTemplate.update("update gate_instances set payload_json = ? where id = ?", changed, gate.getId());
                loaded.setPayloadJson(changed);
            }
            return current;
        }).when(target).findById(gate.getId());

        assertThrows(ConflictException.class, () -> decisions.recoverFinalization(gate.getId()));

        assertEquals(3, loads.get());
        assertEquals("Intruder", objectMapper.readTree(savedGate().getPayloadJson())
                .path(GateFinalizationIntent.PAYLOAD_KEY).path("approvalIdentity").path("authorName").asText());
        assertEquals(baseline, git("rev-parse", "HEAD"));
        assertEquals(0, transitionCount());
        verify(commits, never()).commitApproveRepositories(any(), any(), any(), any(), any());
    }

    private void enablePlatformIdentity() {
        commitSettings.update(run.getProjectId(), ru.hgd.sdlc.domain.project.GateCommitIdentityMode.PLATFORM_USER,
                commitSettings.get(run.getProjectId()).resourceVersion());
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "APPROVE,true,false", "REWORK,true,false", "REWORK,false,false",
            "APPROVE,true,true", "REWORK,true,true", "REWORK,false,true"
    })
    void startupRecoversReservedDecisionAfterAcpCleanup(GateReviewVerdict verdict, boolean keepChanges,
            boolean viaReview) throws Exception {
        addWorkCheckpoint(prepareGit());
        run.setAcpProcessStatus(AcpProcessStatus.IDLE);
        run.setAcpProcessPid(2147483647L);
        run.setAcpProcessStartedAt(Instant.now());
        run.setAcpProcessCommand("nonexistent-review-test-process");
        run = runRepository.save(run);
        long reservedRunVersion = run.getResourceVersion();
        var key = UUID.randomUUID();
        var approve = new ApproveGateCommand(gate.getResourceVersion(), "approve", null);
        var rework = new ReworkGateCommand(gate.getResourceVersion(), "rework", "repair", keepChanges, "new_session", null);
        java.util.function.Supplier<?> replay;
        if (verdict == GateReviewVerdict.APPROVE) {
            doThrow(new IllegalStateException("after Git before DB transition"))
                    .when(state).approveGateDecision(any(), any());
        } else {
            doThrow(new IllegalStateException("after restore before DB transition"))
                    .when(state).commitGateReworkTransition(any(), any());
        }
        if (viaReview) {
            reviews.startReview(gate.getId(), new StartGateReviewCommand(gate.getResourceVersion(), verdict,
                    "initial", verdict == GateReviewVerdict.REWORK ? rework : null, UUID.randomUUID()), assignee);
            reviews.reviewDecision(gate.getId(), decision(0, TeamRole.QA, verdict), actor(TeamRole.QA));
            var lastReviewer = actor(TeamRole.SA);
            var lastDecision = new SubmitGateReviewDecisionCommand(1L, TeamRole.SA, verdict, null, key);
            replay = () -> reviews.reviewDecision(gate.getId(), lastDecision, lastReviewer);
            replay.get(); // Automatic finalization records the failure and leaves the durable intent pending.
        } else {
            replay = verdict == GateReviewVerdict.APPROVE
                    ? () -> decisions.approveGate(gate.getId(), approve, key, assignee)
                    : () -> decisions.requestRework(gate.getId(), rework, key, assignee);
            assertThrows(IllegalStateException.class, replay::get);
        }
        var frozen = objectMapper.readTree(savedGate().getPayloadJson()).path(GateFinalizationIntent.PAYLOAD_KEY);
        assertFalse(frozen.isMissingNode());
        if (verdict == GateReviewVerdict.REWORK) {
            assertNull(objectMapper.treeToValue(frozen, GateFinalizationIntent.class).approvalIdentity());
        }
        assertEquals(reservedRunVersion, frozen.path("runVersion").asLong());
        assertEquals(0, transitionCount());
        String headAfterExternalEffect = git("rev-parse", "HEAD");
        reset(state);
        taskExecutor.rejectSubmissions("keep the recovered transition observable");
        try {
            runtime.recoverActiveRuns();
            var recoveredRun = runRepository.findById(run.getId()).orElseThrow();
            assertEquals(AcpProcessStatus.SUSPENDED, recoveredRun.getAcpProcessStatus());
            assertNull(recoveredRun.getAcpProcessPid());
            assertTrue(recoveredRun.getResourceVersion() > reservedRunVersion);
            assertEquals(verdict == GateReviewVerdict.APPROVE ? GateStatus.APPROVED : GateStatus.REWORK_REQUESTED,
                    savedGate().getStatus());
            assertEquals(frozen, objectMapper.readTree(savedGate().getPayloadJson()).path(GateFinalizationIntent.PAYLOAD_KEY));
            assertEquals(1, transitionCount());
            assertEquals(headAfterExternalEffect, git("rev-parse", "HEAD"));
            replay.get();
            finalizer.recoverPendingOutcomes();
            assertEquals(1, transitionCount());
            assertEquals(headAfterExternalEffect, git("rev-parse", "HEAD"));
            assertEquals(1, events.stream(GateReviewFinalizationService.Finalized.class).count());
            assertEquals(0, jdbcTemplate.queryForObject("select count(*) from idempotency_keys where completed_at is null", Integer.class));
        } finally {
            taskExecutor.acceptSubmissions();
        }
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(GateReviewVerdict.class)
    void reservedDecisionCanRetryTelemetryRaceBeforeFinalTransaction(GateReviewVerdict verdict) throws Exception {
        addWorkCheckpoint(prepareGit());
        var key = UUID.randomUUID();
        java.util.function.Supplier<?> replay;
        org.mockito.stubbing.Answer<Object> updateTelemetry = invocation -> {
            Object result = invocation.callRealMethod();
            var current = runRepository.findById(run.getId()).orElseThrow();
            current.setAcpProcessLastSeenAt(Instant.now());
            runRepository.save(current);
            return result;
        };
        if (verdict == GateReviewVerdict.APPROVE) {
            doAnswer(updateTelemetry).when(commits).commitApproveRepositories(any(), any(), any(), any(), any());
            var command = new ApproveGateCommand(gate.getResourceVersion(), "approve", null);
            replay = () -> decisions.approveGate(gate.getId(), command, key, assignee);
        } else {
            doAnswer(updateTelemetry).when(revisit).prepareRevisit(any(), any(), any(), eq(false), any());
            var command = new ReworkGateCommand(gate.getResourceVersion(), "rework", "repair", false, "new_session", null);
            replay = () -> decisions.requestRework(gate.getId(), command, key, assignee);
        }
        assertThrows(ConflictException.class, replay::get);
        assertEquals(0, transitionCount());
        String headAfterExternalEffect = git("rev-parse", "HEAD");
        reset(commits, revisit);
        replay.get();
        assertEquals(verdict == GateReviewVerdict.APPROVE ? GateStatus.APPROVED : GateStatus.REWORK_REQUESTED,
                savedGate().getStatus());
        assertEquals(1, transitionCount());
        assertEquals(headAfterExternalEffect, git("rev-parse", "HEAD"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void directReworkExposesDecisionCommentThroughSingleInstructionField(boolean keyed) throws Exception {
        addWorkCheckpoint(prepareGit());
        var command = new ReworkGateCommand(gate.getResourceVersion(), "direct decision feedback\nsecond line",
                "direct repair instruction", true, "new_session", null);
        if (keyed) decisions.requestRework(gate.getId(), command, UUID.randomUUID(), assignee);
        else decisions.requestRework(gate.getId(), command, assignee);

        String instruction = renderedReworkInstruction();
        assertTrue(instruction.contains("direct repair instruction"));
        assertTrue(instruction.contains("direct decision feedback\n> second line"));
        assertTrue(instruction.contains(assignee.getUsername()));
        assertTrue(instruction.contains("DEV"));
        assertEquals("direct decision feedback\nsecond line", objectMapper.readTree(
                executions.findById(execution.getId()).orElseThrow().getStepSummaryJson()).path("comment").asText());
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(GateReviewVerdict.class)
    void finalReworkPreservesInitialAndFinalDecisionsAndEveryReviewerComment(GateReviewVerdict initialVerdict) throws Exception {
        addWorkCheckpoint(prepareGit());
        reviews.startReview(gate.getId(), new StartGateReviewCommand(gate.getResourceVersion(), initialVerdict,
                "initial decision feedback", initialVerdict == GateReviewVerdict.REWORK
                ? new ReworkGateCommand(null, null, "initial repair instruction", true, "new_session", null) : null,
                UUID.randomUUID()), assignee);
        var qa = actor(TeamRole.QA);
        var sa = actor(TeamRole.SA);
        reviews.reviewDecision(gate.getId(), new SubmitGateReviewDecisionCommand(0L, TeamRole.QA,
                GateReviewVerdict.REWORK, "qa decision feedback", UUID.randomUUID()), qa);
        reviews.reviewDecision(gate.getId(), new SubmitGateReviewDecisionCommand(1L, TeamRole.SA,
                GateReviewVerdict.APPROVE, "sa decision feedback", UUID.randomUUID()), sa);
        comments.create(gate.getId(), comment("final general discussion", true), assignee);
        decisions.requestRework(gate.getId(), new ReworkGateCommand(savedGate().getResourceVersion(),
                "final decision feedback", "final repair instruction", true, "new_session", null), UUID.randomUUID(), assignee);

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
        assertEquals(1, transitionCount());
    }

    @Test
    void discardReworkRestoresStagedIndexWhenWorkingTreeAlreadyMatchesCheckpoint() throws Exception {
        String checkpoint = prepareGit();
        addWorkCheckpoint(checkpoint);
        git("add", "README.md");
        codeEdits.saveFile(run.getId(), "README.md", "baseline\n", ContentHashing.sha256Hex("reviewed change\n"));
        assertEquals("reviewed change", git("show", ":README.md"));
        assertEquals("", git("diff", "--name-only", checkpoint, "--", "."));
        assertEquals("README.md", git("diff", "--cached", "--name-only", checkpoint, "--", "."));

        var result = decisions.requestRework(gate.getId(), new ReworkGateCommand(gate.getResourceVersion(),
                "discard staged work", "repair", false, "new_session", null), UUID.randomUUID(), assignee);

        assertEquals(GateStatus.REWORK_REQUESTED, result.gate().getStatus());
        assertEquals("baseline\n", Files.readString(tempDir.resolve("main/README.md")));
        assertEquals("baseline", git("show", ":README.md"));
        assertEquals("", git("diff", "--cached", "--name-only", checkpoint, "--", "."));
        assertEquals(checkpoint, git("rev-parse", "HEAD"));
        assertEquals(1, transitionCount());
    }

    @Test
    void pendingDiscardRetryRestoresStagedIndexWhenWorkingTreeAlreadyMatchesCheckpoint() throws Exception {
        String checkpoint = prepareGit();
        addWorkCheckpoint(checkpoint);
        git("add", "README.md");
        codeEdits.saveFile(run.getId(), "README.md", "baseline\n", ContentHashing.sha256Hex("reviewed change\n"));
        var key = UUID.randomUUID();
        var command = new ReworkGateCommand(gate.getResourceVersion(), null, "repair", false, "new_session", null);
        doThrow(new IllegalStateException("after reservation before checkpoint restore"))
                .when(revisit).prepareRevisit(any(), any(), any(), eq(false), any());
        assertThrows(IllegalStateException.class, () -> decisions.requestRework(gate.getId(), command, key, assignee));
        assertTrue(savedGate().getPayloadJson().contains("finalization_intent"));
        assertEquals(1, jdbcTemplate.queryForObject("select count(*) from idempotency_keys where completed_at is null", Integer.class));
        assertEquals("baseline\n", Files.readString(tempDir.resolve("main/README.md")));
        assertEquals("reviewed change", git("show", ":README.md"));
        reset(revisit);

        var result = decisions.requestRework(gate.getId(), command, key, assignee);

        assertEquals(GateStatus.REWORK_REQUESTED, result.gate().getStatus());
        assertEquals("baseline\n", Files.readString(tempDir.resolve("main/README.md")));
        assertEquals("baseline", git("show", ":README.md"));
        assertEquals("", git("diff", "--cached", "--name-only", checkpoint, "--", "."));
        assertEquals(checkpoint, git("rev-parse", "HEAD"));
        assertEquals(1, transitionCount());
        assertEquals(1, receiptCount());
    }

    @Test
    void finalAssigneeReworkReceiptFlushFailureRollsBackAggregateAndStartupRecoversFrozenIntent() throws Exception {
        String checkpoint = prepareGit();
        addWorkCheckpoint(checkpoint);
        start(GateReviewVerdict.APPROVE);
        reviews.reviewDecision(gate.getId(), decision(0, TeamRole.QA, GateReviewVerdict.REWORK), actor(TeamRole.QA));
        reviews.reviewDecision(gate.getId(), decision(1, TeamRole.SA, GateReviewVerdict.APPROVE), actor(TeamRole.SA));
        var accepted = comments.create(gate.getId(), comment("final-phase accepted feedback", true), assignee);
        var beforeGate = savedGate();
        var beforeRun = runRepository.findById(run.getId()).orElseThrow();
        var beforeExecution = executions.findById(execution.getId()).orElseThrow();
        int beforeAudits = jdbcTemplate.queryForObject("select count(*) from audit_events", Integer.class);
        int beforeReceipts = receiptCount();
        var key = UUID.randomUUID();
        var command = new ReworkGateCommand(beforeGate.getResourceVersion(), "final reason", "final frozen instruction",
                false, "new_session", null);
        var target = org.springframework.test.util.AopTestUtils.<GateReviewRequestReceiptService>getUltimateTargetObject(receiptService);
        doAnswer(invocation -> {
            invocation.callRealMethod();
            // These reads share the real transaction after aggregate and receipt flush, before rollback.
            assertEquals("REWORK_REQUESTED", jdbcTemplate.queryForObject("select status from gate_instances where id = ?", String.class, gate.getId()));
            assertEquals("QUEUED", jdbcTemplate.queryForObject("select status from runs where id = ?", String.class, run.getId()));
            assertEquals("SUCCEEDED", jdbcTemplate.queryForObject("select status from node_executions where id = ?", String.class, execution.getId()));
            assertEquals(1, jdbcTemplate.queryForObject("select count(*) from audit_events where event_type = 'revisit_workspace_restored'", Integer.class));
            assertEquals(1, transitionCount());
            assertEquals(1, jdbcTemplate.queryForObject("select count(*) from idempotency_keys where idempotency_key = ? and completed_at is not null and response_json is not null", Integer.class, key.toString()));
            throw new IllegalStateException("after final Rework aggregate and receipt flush before commit");
        }).when(target).completeFinalization(any(), any());

        var failure = assertThrows(IllegalStateException.class, () -> decisions.requestRework(gate.getId(), command, key, assignee));
        assertEquals("after final Rework aggregate and receipt flush before commit", failure.getMessage());
        var pendingGate = savedGate();
        assertEquals(GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION, pendingGate.getStatus());
        assertNull(pendingGate.getClosedAt());
        assertEquals(beforeGate.getResourceVersion() + 1, pendingGate.getResourceVersion());
        assertEquals(RunStatus.WAITING_GATE, runRepository.findById(run.getId()).orElseThrow().getStatus());
        assertEquals(beforeRun.getResourceVersion(), runRepository.findById(run.getId()).orElseThrow().getResourceVersion());
        assertEquals(beforeRun.getCurrentNodeId(), runRepository.findById(run.getId()).orElseThrow().getCurrentNodeId());
        var rolledBackExecution = executions.findById(execution.getId()).orElseThrow();
        assertEquals(NodeExecutionStatus.WAITING_GATE, rolledBackExecution.getStatus());
        assertEquals(beforeExecution.getResourceVersion(), rolledBackExecution.getResourceVersion());
        assertNull(rolledBackExecution.getFinishedAt());
        assertEquals(beforeAudits, jdbcTemplate.queryForObject("select count(*) from audit_events", Integer.class));
        assertEquals(0, transitionCount());
        assertEquals(0, jdbcTemplate.queryForObject("select count(*) from audit_events where event_type = 'revisit_workspace_restored'", Integer.class));
        assertEquals(beforeReceipts + 1, receiptCount());
        assertEquals(1, jdbcTemplate.queryForObject("select count(*) from idempotency_keys where idempotency_key = ? and completed_at is null", Integer.class, key.toString()));
        var receiptIdentity = jdbcTemplate.queryForMap("select id, scope, request_hash, created_at from idempotency_keys where idempotency_key = ?", key.toString());
        var frozenJson = objectMapper.readTree(pendingGate.getPayloadJson()).path(GateFinalizationIntent.PAYLOAD_KEY);
        var frozen = objectMapper.treeToValue(frozenJson, GateFinalizationIntent.class);
        String pendingResponse = receiptRows.findByIdempotencyKeyAndScope(key.toString(), frozen.execution().receipt().scope()).orElseThrow().getResponseJson();
        assertTrue(pendingResponse == null || objectMapper.readTree(pendingResponse).isNull());
        assertEquals(GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION, frozen.originPhase());
        assertTrue(frozen.instruction().contains("final frozen instruction"));
        assertTrue(frozen.instruction().contains("final reason"));
        assertTrue(frozen.instruction().contains("Decision comment:\n> initial"));
        assertTrue(frozen.instruction().contains("final-phase accepted feedback"));
        assertEquals(List.of(accepted.getId()), frozen.includedCommentIds());
        assertEquals("baseline\n", Files.readString(tempDir.resolve("main/README.md")));
        assertEquals("baseline", git("show", ":README.md"));
        assertEquals(0, events.stream(GateReviewFinalizationService.Finalized.class).count());

        reset(receiptService);
        // Keep dispatch observable while preventing a new work node from changing this recovery fixture.
        taskExecutor.rejectSubmissions("intentional dispatch rejection after recovered final Rework");
        try {
            new ru.hgd.sdlc.application.execution.RuntimeRecoveryInitializer(runtime).run(null);
            var completedGate = savedGate();
            assertEquals(GateStatus.REWORK_REQUESTED, completedGate.getStatus());
            assertEquals(GateReviewCycleStatus.RETURNED_TO_ASSIGNEE, savedCycle().getStatus());
            assertEquals(RunStatus.QUEUED, runRepository.findById(run.getId()).orElseThrow().getStatus());
            assertEquals("work", runRepository.findById(run.getId()).orElseThrow().getCurrentNodeId());
            assertEquals(NodeExecutionStatus.SUCCEEDED, executions.findById(execution.getId()).orElseThrow().getStatus());
            assertEquals(frozenJson, objectMapper.readTree(completedGate.getPayloadJson()).path(GateFinalizationIntent.PAYLOAD_KEY));
            assertEquals(frozen.instruction(), objectMapper.readTree(completedGate.getPayloadJson()).path("instruction").asText());
            assertEquals(1, transitionCount());
            assertEquals(1, jdbcTemplate.queryForObject("select count(*) from audit_events where event_type = 'revisit_workspace_restored'", Integer.class));
            assertEquals(1, events.stream(GateReviewFinalizationService.Finalized.class).count());
            assertEquals(receiptIdentity, jdbcTemplate.queryForMap("select id, scope, request_hash, created_at from idempotency_keys where idempotency_key = ?", key.toString()));
            assertEquals(0, jdbcTemplate.queryForObject("select count(*) from idempotency_keys where completed_at is null", Integer.class));
            String savedResponse = receiptRows.findByIdempotencyKeyAndScope(key.toString(), frozen.execution().receipt().scope()).orElseThrow().getResponseJson();
            var replay = decisions.requestRework(gate.getId(), command, key, assignee);
            assertEquals(objectMapper.readTree(savedResponse), objectMapper.readTree(objectMapper.writeValueAsString(replay)));
            finalizer.recoverPendingOutcomes();
            assertEquals(1, transitionCount());
            assertEquals(1, events.stream(GateReviewFinalizationService.Finalized.class).count());
            assertEquals("baseline\n", Files.readString(tempDir.resolve("main/README.md")));
            assertEquals("baseline", git("show", ":README.md"));
            assertEquals(checkpoint, git("rev-parse", "HEAD"));
        } finally { taskExecutor.acceptSubmissions(); }
    }

    @Test
    void fileSaveWaitsForFinalizationAndRejectsPendingIntentAfterIoFailure() throws Exception {
        prepareGit();
        codeEdits.saveFile(run.getId(), "README.md", "edited before reservation\n", ContentHashing.sha256Hex("reviewed change\n"));
        var reserved = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var saveEntered = new java.util.concurrent.CountDownLatch(1);
        doAnswer(invocation -> {
            reserved.countDown();
            assertTrue(release.await(10, java.util.concurrent.TimeUnit.SECONDS));
            throw new IllegalStateException("Git unavailable");
        }).when(commits).commitApproveRepositories(any(), any(), any(), any(), any());
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var finish = pool.submit(() -> assertThrows(IllegalStateException.class, () -> decisions.approveGate(gate.getId(),
                    new ApproveGateCommand(gate.getResourceVersion(), null, null), UUID.randomUUID(), assignee)));
            assertTrue(reserved.await(10, java.util.concurrent.TimeUnit.SECONDS));
            var save = pool.submit(() -> {
                saveEntered.countDown();
                return assertThrows(ConflictException.class, () -> codeEdits.saveFile(run.getId(), "README.md", "late edit\n",
                        ContentHashing.sha256Hex("edited before reservation\n")));
            });
            assertTrue(saveEntered.await(10, java.util.concurrent.TimeUnit.SECONDS));
            assertThrows(java.util.concurrent.TimeoutException.class, () -> save.get(250, java.util.concurrent.TimeUnit.MILLISECONDS));
            release.countDown();
            finish.get(20, java.util.concurrent.TimeUnit.SECONDS);
            save.get(20, java.util.concurrent.TimeUnit.SECONDS);
        } finally { release.countDown(); }
        assertEquals("edited before reservation\n", Files.readString(tempDir.resolve("main/README.md")));
        assertEquals(0, transitionCount());
    }

    @Test
    void humanInputFileSaveRemainsAvailable() throws Exception {
        prepareGit();
        gate.setGateKind(GateKind.HUMAN_INPUT);
        gate.setStatus(GateStatus.AWAITING_INPUT);
        gate.setPayloadJson("{}");
        gateInstanceRepository.save(gate);
        codeEdits.saveFile(run.getId(), "README.md", "input edit\n", ContentHashing.sha256Hex("reviewed change\n"));
        assertEquals("input edit\n", Files.readString(tempDir.resolve("main/README.md")));
    }

    @Test
    void lastVerdictReceiptReplayFinishesPendingOutcomeOnceAndKeepsOriginalAcknowledgment() throws Exception {
        prepareGit();
        start(GateReviewVerdict.APPROVE);
        reviews.reviewDecision(gate.getId(), decision(0, TeamRole.QA, GateReviewVerdict.APPROVE), actor(TeamRole.QA));
        var sa = actor(TeamRole.SA);
        var lastCommand = decision(1, TeamRole.SA, GateReviewVerdict.APPROVE);
        doThrow(new IllegalStateException("first finalization Git failure"))
                .when(commits).commitApproveRepositories(any(), any(), any(), any(), any());
        var original = reviews.reviewDecision(gate.getId(), lastCommand, sa);
        assertEquals(GateReviewCycleStatus.COMPLETED_UNANIMOUS, original.cycle().status());
        assertEquals(GateStatus.REVIEW_IN_PROGRESS, original.phase());
        assertEquals(GateStatus.REVIEW_IN_PROGRESS, savedGate().getStatus());
        assertEquals(0, transitionCount());
        assertEquals(0, events.stream(GateReviewFinalizationService.Finalized.class).count());
        assertEquals(1, jdbcTemplate.queryForObject("select count(*) from idempotency_keys where completed_at is null", Integer.class));
        reset(commits);

        // Exact completed command receipt can drive the FIRST pending outcome to completion.
        assertEquals(original, reviews.reviewDecision(gate.getId(), lastCommand, sa));
        assertEquals(GateStatus.APPROVED, savedGate().getStatus());
        assertEquals(1, transitionCount());
        assertEquals(1, events.stream(GateReviewFinalizationService.Finalized.class).count());
        assertEquals("2", git("rev-list", "--count", "HEAD"));
        assertEquals(0, jdbcTemplate.queryForObject("select count(*) from idempotency_keys where completed_at is null", Integer.class));
        String completedHead = git("rev-parse", "HEAD");

        assertEquals(original, reviews.reviewDecision(gate.getId(), lastCommand, sa));
        finalizer.recoverPendingOutcomes();
        assertEquals(completedHead, git("rev-parse", "HEAD"));
        assertEquals(1, transitionCount());
        assertEquals(1, events.stream(GateReviewFinalizationService.Finalized.class).count());
        verify(commits, times(1)).commitApproveRepositories(any(), any(), any(), any(), any());
    }

    @Test
    void recoveryBeforeReservationUsesPersistedOutcomeWithoutNewVotes() throws Exception {
        prepareGit();
        start(GateReviewVerdict.APPROVE);
        doThrow(new IllegalStateException("reservation unavailable")).when(receiptService).reserveFinalization(any(), any(), any(), any(), any(), any());
        reviews.reviewDecision(gate.getId(), decision(0, TeamRole.QA, GateReviewVerdict.APPROVE), actor(TeamRole.QA));
        reviews.reviewDecision(gate.getId(), decision(1, TeamRole.SA, GateReviewVerdict.APPROVE), actor(TeamRole.SA));
        assertEquals(GateReviewCycleStatus.COMPLETED_UNANIMOUS, savedCycle().getStatus());
        assertFalse(savedGate().getPayloadJson().contains("finalization_intent"));
        assertEquals(3, receiptCount());
        assertEquals(0, events.stream(GateReviewFinalizationService.Finalized.class).count());
        reset(receiptService);
        new ru.hgd.sdlc.application.execution.RuntimeRecoveryInitializer(runtime).run(null);
        assertEquals(GateStatus.APPROVED, savedGate().getStatus());
        assertEquals(1, transitionCount());
        assertEquals(1, events.stream(GateReviewFinalizationService.Finalized.class).count());
        runtime.recoverActiveRuns();
        assertEquals(1, events.stream(GateReviewFinalizationService.Finalized.class).count());
    }

    @Test
    void resumedAutoIntentRevalidatesPersistedCycleBeforeGit() throws Exception {
        String baseline = prepareGit();
        start(GateReviewVerdict.APPROVE);
        doThrow(new IllegalStateException("Git unavailable")).when(commits).commitApproveRepositories(any(), any(), any(), any(), any());
        reviews.reviewDecision(gate.getId(), decision(0, TeamRole.QA, GateReviewVerdict.APPROVE), actor(TeamRole.QA));
        reviews.reviewDecision(gate.getId(), decision(1, TeamRole.SA, GateReviewVerdict.APPROVE), actor(TeamRole.SA));
        var cycle = savedCycle();
        cycle.setStatus(GateReviewCycleStatus.RETURNED_TO_ASSIGNEE);
        cycles.save(cycle);
        reset(commits);
        assertThrows(ConflictException.class, () -> decisions.recoverFinalization(gate.getId()));
        assertEquals(baseline, git("rev-parse", "HEAD"));
        assertEquals(0, transitionCount());
    }

    @Test
    void concurrentDirectRetriesShareOneReceiptCommitAndTransition() throws Exception {
        prepareGit();
        var key = UUID.randomUUID();
        var command = new ApproveGateCommand(gate.getResourceVersion(), "same request", null);
        var results = GateReviewConcurrencyTest.race(() -> decisions.approveGate(gate.getId(), command, key, assignee),
                () -> decisions.approveGate(gate.getId(), command, key, assignee));
        assertTrue(results.stream().noneMatch(value -> value instanceof Throwable), results.toString());
        assertEquals(1, transitionCount());
        assertEquals(1, receiptCount());
        assertEquals("2", git("rev-list", "--count", "HEAD"));
        assertEquals(1, events.stream(GateReviewFinalizationService.Finalized.class).count());
    }


    @Test
    void reservationBeforeGitBlocksMutationAndRetryReconcilesExistingCommitCompletesReceiptAtomically() throws Exception {
        String initialHead = prepareGit();
        var command = new ApproveGateCommand(gate.getResourceVersion(), "approve", null);
        UUID key = UUID.randomUUID();
        doAnswer(invocation -> {
            assertTrue(savedGate().getPayloadJson().contains("finalization_intent"));
            assertEquals(gate.getResourceVersion() + 1, savedGate().getResourceVersion());
            assertEquals(1, jdbcTemplate.queryForObject("select count(*) from idempotency_keys where completed_at is null", Integer.class));
            throw new IllegalStateException("after reservation before Git");
        }).when(commits).commitApproveRepositories(any(), any(), any(), any(), any());
        assertThrows(IllegalStateException.class, () -> decisions.approveGate(gate.getId(), command, key, assignee));
        assertEquals(initialHead, git("rev-parse", "HEAD"));
        assertThrows(ConflictException.class, () -> reviews.startReview(gate.getId(), new StartGateReviewCommand(
                savedGate().getResourceVersion(), GateReviewVerdict.APPROVE, null, null, UUID.randomUUID()), assignee));
        reset(commits);
        doThrow(new IllegalStateException("after Git before DB")).when(state).approveGateDecision(any(), any());
        assertThrows(IllegalStateException.class, () -> decisions.approveGate(gate.getId(), command, key, assignee));
        String committed = git("rev-parse", "HEAD");
        assertNotEquals(initialHead, committed);
        assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, savedGate().getStatus());
        assertEquals(0, transitionCount());
        reset(state);
        var result = decisions.approveGate(gate.getId(), command, key, assignee);
        assertEquals(GateStatus.APPROVED, result.gate().getStatus());
        assertEquals(1, transitionCount());
        assertEquals(committed, git("rev-parse", "HEAD"));
        assertEquals(0, jdbcTemplate.queryForObject("select count(*) from idempotency_keys where completed_at is null", Integer.class));
        assertEquals(result.gate().getResourceVersion(), decisions.approveGate(gate.getId(), command, key, assignee).gate().getResourceVersion());
        assertEquals(1, transitionCount());
    }

    @Test
    void unanimousVerdictAcknowledgmentRemainsOriginalWhileFinalizerUsesPersistedInitiatorAndOneDeterministicKey() throws Exception {
        prepareGit();
        start(GateReviewVerdict.APPROVE);
        reviews.reviewDecision(gate.getId(), decision(0, TeamRole.QA, GateReviewVerdict.APPROVE), actor(TeamRole.QA));
        var sa = actor(TeamRole.SA);
        var command = decision(savedCycle().getResourceVersion(), TeamRole.SA, GateReviewVerdict.APPROVE);
        var acknowledgment = reviews.reviewDecision(gate.getId(), command, sa);
        assertEquals(GateStatus.REVIEW_IN_PROGRESS, acknowledgment.phase());
        assertEquals(GateReviewCycleStatus.COMPLETED_UNANIMOUS, acknowledgment.cycle().status());
        assertEquals(GateStatus.APPROVED, savedGate().getStatus());
        assertEquals(acknowledgment, reviews.reviewDecision(gate.getId(), command, sa));
        finalizer.finalizeIfReady(savedCycle().getId());
        finalizer.recoverPendingOutcomes();
        assertEquals(1, transitionCount());
        assertTrue(savedGate().getPayloadJson().contains(assignee.getId().toString()));
        assertTrue(savedGate().getPayloadJson().contains("gate-review-system"));
        assertEquals(4, receiptCount());
    }

    @Test
    void reworkIoFailureRetainsFrozenCheckpointInstructionAndReceiptUntilAtomicRetry() throws Exception {
        String checkpoint = prepareGit();
        addWorkCheckpoint(checkpoint);
        var comment = comments.create(gate.getId(), comment("accepted before reservation", true), assignee);
        var command = new ReworkGateCommand(gate.getResourceVersion(), "rework", "general", false, "new_session", null);
        var key = UUID.randomUUID();
        doThrow(new IllegalStateException("after restore before DB")).when(state).commitGateReworkTransition(any(), any());
        assertThrows(IllegalStateException.class, () -> decisions.requestRework(gate.getId(), command, key, assignee));
        assertEquals("baseline\n", Files.readString(tempDir.resolve("main/README.md")));
        assertEquals(0, transitionCount());
        assertEquals(0, jdbcTemplate.queryForObject("select count(*) from audit_events", Integer.class));
        assertTrue(savedGate().getPayloadJson().contains(comment.getId().toString()));
        assertTrue(savedGate().getPayloadJson().contains(checkpoint));
        assertThrows(ConflictException.class, () -> comments.create(gate.getId(), comment("too late"), assignee));
        assertEquals(comment.getId(), comments.list(gate.getId(), assignee).getFirst().getId());
        reset(state);
        var result = decisions.requestRework(gate.getId(), command, key, assignee);
        assertEquals(GateStatus.REWORK_REQUESTED, result.gate().getStatus());
        assertEquals(1, transitionCount());
        assertTrue(result.gate().getPayloadJson().contains("accepted before reservation"));
        assertEquals(0, jdbcTemplate.queryForObject("select count(*) from idempotency_keys where completed_at is null", Integer.class));
        assertEquals(result.gate().getResourceVersion(), decisions.requestRework(gate.getId(), command, key, assignee).gate().getResourceVersion());
    }

    @Test
    void receiptFailureAfterFlushRollsBackWholeApprovalAndRecoveryReusesGitCommit() throws Exception {
        prepareGit();
        var command = new ApproveGateCommand(gate.getResourceVersion(), "approve", null);
        var key = UUID.randomUUID();
        var target = org.springframework.test.util.AopTestUtils.<GateReviewRequestReceiptService>getUltimateTargetObject(receiptService);
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new IllegalStateException("receipt flush failed before commit");
        }).when(target).completeFinalization(any(), any());
        assertThrows(IllegalStateException.class, () -> decisions.approveGate(gate.getId(), command, key, assignee));
        assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, savedGate().getStatus());
        assertEquals(NodeExecutionStatus.WAITING_GATE, executions.findById(execution.getId()).orElseThrow().getStatus());
        assertEquals(RunStatus.WAITING_GATE, runRepository.findById(run.getId()).orElseThrow().getStatus());
        assertEquals(0, transitionCount());
        assertEquals(1, jdbcTemplate.queryForObject("select count(*) from idempotency_keys where completed_at is null", Integer.class));
        String committed = git("rev-parse", "HEAD");
        reset(receiptService);
        finalizer.recoverPendingOutcomes();
        assertEquals(GateStatus.APPROVED, savedGate().getStatus());
        assertEquals(committed, git("rev-parse", "HEAD"));
        assertEquals(1, transitionCount());
        assertEquals(GateStatus.APPROVED, decisions.approveGate(gate.getId(), command, key, assignee).gate().getStatus());
    }

    @Test
    void runtimeRecoveryAppliesPersistedUnanimousOutcomeWithoutNewVotes() throws Exception {
        prepareGit();
        start(GateReviewVerdict.APPROVE);
        doThrow(new IllegalStateException("Git unavailable")).when(commits).commitApproveRepositories(any(), any(), any(), any(), any());
        reviews.reviewDecision(gate.getId(), decision(0, TeamRole.QA, GateReviewVerdict.APPROVE), actor(TeamRole.QA));
        reviews.reviewDecision(gate.getId(), decision(1, TeamRole.SA, GateReviewVerdict.APPROVE), actor(TeamRole.SA));
        assertEquals(GateReviewCycleStatus.COMPLETED_UNANIMOUS, savedCycle().getStatus());
        assertEquals(GateStatus.REVIEW_IN_PROGRESS, savedGate().getStatus());
        assertEquals(0, transitionCount());
        reset(commits);
        new ru.hgd.sdlc.application.execution.RuntimeRecoveryInitializer(runtime).run(null);
        assertEquals(GateStatus.APPROVED, savedGate().getStatus());
        assertEquals(1, transitionCount());
        assertEquals(2, slots.findByCycleId(savedCycle().getId()).stream().filter(slot -> slot.getStatus() == GateReviewSlotStatus.APPROVED).count());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void commentFirstBarrierIncludesSuccessfulSaveInFrozenRework(boolean general) throws Exception {
        String checkpoint = prepareGit();
        addWorkCheckpoint(checkpoint);
        var saved = new java.util.concurrent.CountDownLatch(1);
        var finalizeEntered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        doAnswer(invocation -> {
            var result = invocation.callRealMethod();
            saved.countDown();
            assertTrue(release.await(10, java.util.concurrent.TimeUnit.SECONDS));
            return result;
        }).when(commentRows).save(any());
        var gateTarget = org.springframework.test.util.AopTestUtils.<ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository>getUltimateTargetObject(guardedGates);
        doAnswer(invocation -> {
            finalizeEntered.countDown();
            return invocation.callRealMethod();
        }).when(gateTarget).findByIdForUpdate(gate.getId());
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var save = pool.submit(() -> comments.create(gate.getId(), comment("comment wins", general), assignee));
            assertTrue(saved.await(10, java.util.concurrent.TimeUnit.SECONDS));
            var finish = pool.submit(() -> decisions.requestRework(gate.getId(), new ReworkGateCommand(gate.getResourceVersion(),
                    null, "general", true, "new_session", null), UUID.randomUUID(), assignee));
            assertTrue(finalizeEntered.await(10, java.util.concurrent.TimeUnit.SECONDS));
            release.countDown();
            var accepted = save.get(20, java.util.concurrent.TimeUnit.SECONDS);
            var result = finish.get(20, java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(result.gate().getPayloadJson().contains(accepted.getId().toString()));
            assertTrue(result.gate().getPayloadJson().contains("comment wins"));
            assertEquals(1, transitionCount());
        } finally { release.countDown(); }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void replyFirstBarrierIncludesSuccessfulSaveInFrozenRework(boolean general) throws Exception {
        String checkpoint = prepareGit();
        addWorkCheckpoint(checkpoint);
        var root = comments.create(gate.getId(), comment("root context", general), assignee);
        var saved = new java.util.concurrent.CountDownLatch(1);
        var finalizeEntered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        doAnswer(invocation -> {
            var result = invocation.callRealMethod();
            saved.countDown();
            assertTrue(release.await(10, java.util.concurrent.TimeUnit.SECONDS));
            return result;
        }).when(commentRows).saveReply(any());
        var gateTarget = org.springframework.test.util.AopTestUtils.<ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository>getUltimateTargetObject(guardedGates);
        doAnswer(invocation -> {
            finalizeEntered.countDown();
            return invocation.callRealMethod();
        }).when(gateTarget).findByIdForUpdate(gate.getId());
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var save = pool.submit(() -> comments.reply(gate.getId(), root.getId(), new CreateGateReviewReplyCommand("reply wins", UUID.randomUUID()), assignee));
            assertTrue(saved.await(10, java.util.concurrent.TimeUnit.SECONDS));
            var finish = pool.submit(() -> decisions.requestRework(gate.getId(), new ReworkGateCommand(gate.getResourceVersion(),
                    null, "general", true, "new_session", null), UUID.randomUUID(), assignee));
            assertTrue(finalizeEntered.await(10, java.util.concurrent.TimeUnit.SECONDS));
            release.countDown();
            var accepted = save.get(20, java.util.concurrent.TimeUnit.SECONDS);
            var result = finish.get(20, java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(result.gate().getPayloadJson().contains(accepted.getId().toString()));
            assertTrue(result.gate().getPayloadJson().contains("reply wins"));
            assertEquals(1, transitionCount());
        } finally { release.countDown(); }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void finalizationFirstBarrierRejectsNewCommentButReplaysAcceptedComment(boolean general) throws Exception {
        prepareGit();
        var commentCommand = comment("already accepted", general);
        var accepted = comments.create(gate.getId(), commentCommand, assignee);
        var replyCommand = new CreateGateReviewReplyCommand("accepted reply", UUID.randomUUID());
        var reply = comments.reply(gate.getId(), accepted.getId(), replyCommand, assignee);
        var reserved = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        doAnswer(invocation -> {
            reserved.countDown();
            assertTrue(release.await(10, java.util.concurrent.TimeUnit.SECONDS));
            return invocation.callRealMethod();
        }).when(commits).commitApproveRepositories(any(), any(), any(), any(), any());
        try (var pool = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var finish = pool.submit(() -> decisions.approveGate(gate.getId(), new ApproveGateCommand(gate.getResourceVersion(), null, null), UUID.randomUUID(), assignee));
            assertTrue(reserved.await(10, java.util.concurrent.TimeUnit.SECONDS));
            assertThrows(ConflictException.class, () -> comments.create(gate.getId(), comment("late", general), assignee));
            assertEquals(accepted.getId(), comments.create(gate.getId(), commentCommand, assignee).getId());
            assertThrows(ConflictException.class, () -> comments.reply(gate.getId(), accepted.getId(),
                    new CreateGateReviewReplyCommand("late reply", UUID.randomUUID()), assignee));
            assertEquals(reply.getId(), comments.reply(gate.getId(), accepted.getId(), replyCommand, assignee).getId());
            release.countDown();
            finish.get(20, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(1, comments.list(gate.getId(), assignee).size());
        } finally { release.countDown(); }
    }

    @Test
    void cancellationSharesWorkflowLockAndGateGuardWithPendingFinalization() throws Exception {
        prepareGit();
        // Test the finalization/cancellation lock, not continuation scheduling after unlock.
        // The fixture's "done" command has no on_success transition: if it runs first,
        // it legitimately fails the run before cancellation can acquire the lock.
        taskExecutor.rejectSubmissions("keep continuation out of the cancellation lock test");
        var reserved = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var cancelEntered = new java.util.concurrent.CountDownLatch(1);
        doAnswer(invocation -> {
            reserved.countDown();
            assertTrue(release.await(10, java.util.concurrent.TimeUnit.SECONDS));
            return invocation.callRealMethod();
        }).when(commits).commitApproveRepositories(any(), any(), any(), any(), any());
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var finish = pool.submit(() -> decisions.approveGate(gate.getId(), new ApproveGateCommand(gate.getResourceVersion(), null, null), UUID.randomUUID(), assignee));
            assertTrue(reserved.await(10, java.util.concurrent.TimeUnit.SECONDS));
            var cancel = pool.submit(() -> { cancelEntered.countDown(); return lifecycle.cancelRun(run.getId(), assignee); });
            try {
                assertTrue(cancelEntered.await(10, java.util.concurrent.TimeUnit.SECONDS));
                // Finalization owns the workflow lock throughout external I/O.
                assertThrows(java.util.concurrent.TimeoutException.class,
                        () -> cancel.get(100, java.util.concurrent.TimeUnit.MILLISECONDS));
                verify(state, never()).cancelRun(any(), any());
            } finally {
                release.countDown();
            }
            assertEquals(GateStatus.APPROVED, finish.get(20, java.util.concurrent.TimeUnit.SECONDS).gate().getStatus());
            assertEquals(RunStatus.CANCELLED, cancel.get(20, java.util.concurrent.TimeUnit.SECONDS).getStatus());
            assertEquals(RunStatus.CANCELLED, runRepository.findById(run.getId()).orElseThrow().getStatus());
            verify(state).cancelRun(eq(run.getId()), any());
            assertEquals(1, transitionCount());
        } finally {
            release.countDown();
            taskExecutor.acceptSubmissions();
        }
    }

    @Test
    void failureAfterDatabaseCommitReplaysOriginalResultWithoutSecondTransitionOrCommit() throws Exception {
        prepareGit();
        var command = new ApproveGateCommand(gate.getResourceVersion(), "approve", null);
        var key = UUID.randomUUID();
        var target = org.springframework.test.util.AopTestUtils.<GateReviewRequestReceiptService>getUltimateTargetObject(receiptService);
        doAnswer(invocation -> {
            invocation.callRealMethod();
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override public void afterCommit() { throw new IllegalStateException("lost response after DB commit"); }
                    });
            return null;
        }).when(target).completeFinalization(any(), any());
        assertThrows(IllegalStateException.class, () -> decisions.approveGate(gate.getId(), command, key, assignee));
        assertEquals(GateStatus.APPROVED, savedGate().getStatus());
        assertEquals(1, transitionCount());
        assertEquals(0, jdbcTemplate.queryForObject("select count(*) from idempotency_keys where completed_at is null", Integer.class));
        String committed = git("rev-parse", "HEAD");
        reset(receiptService);
        assertEquals(GateStatus.APPROVED, decisions.approveGate(gate.getId(), command, key, assignee).gate().getStatus());
        assertEquals(committed, git("rev-parse", "HEAD"));
        assertEquals(1, transitionCount());
    }

    @Test
    void cancelledPendingIntentNeverExecutesAgainAndReviewerReplayRemainsAvailable() throws Exception {
        String baseline = prepareGit();
        start(GateReviewVerdict.APPROVE);
        var qa = actor(TeamRole.QA);
        var command = decision(0, TeamRole.QA, GateReviewVerdict.APPROVE);
        var response = reviews.reviewDecision(gate.getId(), command, qa);
        doThrow(new IllegalStateException("Git unavailable")).when(commits).commitApproveRepositories(any(), any(), any(), any(), any());
        reviews.reviewDecision(gate.getId(), decision(1, TeamRole.SA, GateReviewVerdict.APPROVE), actor(TeamRole.SA));
        lifecycle.cancelRun(run.getId(), assignee);
        reset(commits);
        runtime.recoverActiveRuns();
        assertNull(finalizer.finalizeIfReady(savedCycle().getId()));
        assertEquals(GateStatus.CANCELLED, savedGate().getStatus());
        assertEquals(baseline, git("rev-parse", "HEAD"));
        assertEquals(0, transitionCount());
        assertEquals(response, reviews.reviewDecision(gate.getId(), command, qa));
        verify(commits, never()).commitApproveRepositories(any(), any(), any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void composedReworkPreservesExactInstructionForDirectAndAutomaticReviewFinalization(boolean viaReview) throws Exception {
        addWorkCheckpoint(prepareGit());
        comments.create(gate.getId(), comment("unchecked code comment"), assignee);
        comments.create(gate.getId(), comment("unchecked general discussion", true), assignee);
        String expected = "Manual instruction\n\nmain/README.md · HEAD · L1:1–L1:9\n• selected review comment";
        var command = new ReworkGateCommand(gate.getResourceVersion(), "decision comment remains separate",
                expected, true, "new_session", null, true);
        if (viaReview) {
            var started = reviews.startReview(gate.getId(), new StartGateReviewCommand(gate.getResourceVersion(),
                    GateReviewVerdict.REWORK, command.comment(), command, UUID.randomUUID()), assignee);
            assertEquals(Boolean.TRUE, objectMapper.readValue(started.cycle().initialDecisionPayloadJson(),
                    ReworkGateCommand.class).reviewCommentsIncluded());
            reviews.reviewDecision(gate.getId(), new SubmitGateReviewDecisionCommand(0L, TeamRole.QA,
                    GateReviewVerdict.REWORK, "qa decision evidence", UUID.randomUUID()), actor(TeamRole.QA));
            reviews.reviewDecision(gate.getId(), new SubmitGateReviewDecisionCommand(1L, TeamRole.SA,
                    GateReviewVerdict.REWORK, "sa decision evidence", UUID.randomUUID()), actor(TeamRole.SA));
        } else {
            decisions.requestRework(gate.getId(), command, UUID.randomUUID(), assignee);
        }
        assertEquals(GateStatus.REWORK_REQUESTED, savedGate().getStatus());
        assertEquals(expected, renderedReworkInstruction());
        assertEquals(1, transitionCount());
    }

    @Test
    void automaticReworkUsesInitialFrozenPoliciesAndAllCommentsAndCompletesOnce() throws Exception {
        String sha = prepareGit();
        addWorkCheckpoint(sha);
        comments.create(gate.getId(), comment("before review"), assignee);
        var initial = new StartGateReviewCommand(gate.getResourceVersion(), GateReviewVerdict.REWORK, "initial reason",
                new ReworkGateCommand(null, null, "initial instruction", true, "new_session", null), UUID.randomUUID());
        reviews.startReview(gate.getId(), initial, assignee);
        var root = comments.create(gate.getId(), comment("during review"), assignee);
        var reply = comments.reply(gate.getId(), root.getId(), new CreateGateReviewReplyCommand("accepted reply", UUID.randomUUID()), actor(TeamRole.SA));
        var generalRoot = comments.create(gate.getId(), comment("general review", true), assignee);
        var generalReply = comments.reply(gate.getId(), generalRoot.getId(), new CreateGateReviewReplyCommand("general reply", UUID.randomUUID()), actor(TeamRole.QA));
        reviews.reviewDecision(gate.getId(), new SubmitGateReviewDecisionCommand(0L, TeamRole.QA,
                GateReviewVerdict.REWORK, "qa unanimous feedback", UUID.randomUUID()), actor(TeamRole.QA));
        var result = reviews.reviewDecision(gate.getId(), new SubmitGateReviewDecisionCommand(1L, TeamRole.SA,
                GateReviewVerdict.REWORK, "sa unanimous feedback", UUID.randomUUID()), actor(TeamRole.SA));
        assertEquals(GateReviewCycleStatus.COMPLETED_UNANIMOUS, result.cycle().status());
        assertEquals(GateStatus.REWORK_REQUESTED, savedGate().getStatus());
        assertEquals("reviewed change\n", Files.readString(tempDir.resolve("main/README.md")));
        assertTrue(savedGate().getPayloadJson().contains("initial instruction"));
        String instruction = renderedReworkInstruction();
        assertTrue(instruction.contains("initial reason"));
        assertTrue(instruction.contains("qa unanimous feedback"));
        assertTrue(instruction.contains("sa unanimous feedback"));
        assertEquals(1, instruction.split("initial instruction", -1).length - 1);
        assertEquals(1, instruction.split("initial reason", -1).length - 1);
        assertTrue(savedGate().getPayloadJson().contains("before review"));
        assertTrue(savedGate().getPayloadJson().contains("during review"));
        assertTrue(savedGate().getPayloadJson().contains("accepted reply"));
        assertTrue(savedGate().getPayloadJson().contains(reply.getId().toString()));
        assertTrue(savedGate().getPayloadJson().contains(reply.getAuthorUsername()));
        assertTrue(savedGate().getPayloadJson().contains("General discussion"));
        assertTrue(savedGate().getPayloadJson().contains("general review"));
        assertTrue(savedGate().getPayloadJson().contains("general reply"));
        assertTrue(savedGate().getPayloadJson().contains(generalRoot.getId().toString()));
        assertTrue(savedGate().getPayloadJson().contains(generalReply.getId().toString()));
        assertEquals(1, transitionCount());
        assertEquals(0, jdbcTemplate.queryForObject("select count(*) from audit_events where event_type = 'revisit_workspace_restored'", Integer.class));
    }

    @Test
    void finalAssigneeReworkUsesExplicitPoliciesAfterDisagreement() throws Exception {
        String sha = prepareGit();
        addWorkCheckpoint(sha);
        start(GateReviewVerdict.APPROVE);
        reviews.reviewDecision(gate.getId(), decision(0, TeamRole.QA, GateReviewVerdict.REWORK), actor(TeamRole.QA));
        reviews.reviewDecision(gate.getId(), decision(1, TeamRole.SA, GateReviewVerdict.APPROVE), actor(TeamRole.SA));
        var result = decisions.requestRework(gate.getId(), new ReworkGateCommand(savedGate().getResourceVersion(),
                "final reason", "final instruction", true, "new_session", null), UUID.randomUUID(), assignee);
        assertEquals(GateStatus.REWORK_REQUESTED, result.gate().getStatus());
        assertEquals("reviewed change\n", Files.readString(tempDir.resolve("main/README.md")));
        assertTrue(result.gate().getPayloadJson().contains("final instruction"));
        assertEquals(GateReviewCycleStatus.RETURNED_TO_ASSIGNEE, savedCycle().getStatus());
        assertEquals(1, transitionCount());
    }

    @Test
    void changedKeyBodyAndDisabledReplayActorCannotApplyAnotherFinalization() throws Exception {
        prepareGit();
        var key = UUID.randomUUID();
        var command = new ApproveGateCommand(gate.getResourceVersion(), "original", null);
        decisions.approveGate(gate.getId(), command, key, assignee);
        assertThrows(ConflictException.class, () -> decisions.approveGate(gate.getId(),
                new ApproveGateCommand(gate.getResourceVersion(), "different", null), key, assignee));
        assignee.setEnabled(false);
        assertThrows(ru.hgd.sdlc.domain.shared.ForbiddenException.class,
                () -> decisions.approveGate(gate.getId(), command, key, assignee));
        assertEquals(1, transitionCount());
    }

    @Test
    void changedFrozenCheckpointRejectsRetryBeforeAdditionalWorkspaceMutation() throws Exception {
        String sha = prepareGit();
        addWorkCheckpoint(sha);
        var key = UUID.randomUUID();
        var command = new ReworkGateCommand(gate.getResourceVersion(), null, "repair", false, "new_session", null);
        doThrow(new IllegalStateException("before transition")).when(state).commitGateReworkTransition(any(), any());
        assertThrows(IllegalStateException.class, () -> decisions.requestRework(gate.getId(), command, key, assignee));
        var work = executions.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(), "work").orElseThrow();
        work.setCheckpointRef("refs/changed/checkpoint");
        executions.save(work);
        Files.writeString(tempDir.resolve("main/README.md"), "must survive invalid retry");
        reset(state);
        assertThrows(ConflictException.class, () -> decisions.requestRework(gate.getId(), command, key, assignee));
        assertEquals("must survive invalid retry", Files.readString(tempDir.resolve("main/README.md")));
        assertEquals(0, transitionCount());
    }

    @Test
    void transitionCannotBypassPendingIntentWithAnotherActorOrMissingReceipt() throws Exception {
        prepareGit();
        var captured = new java.util.concurrent.atomic.AtomicReference<GateApprovalTransitionCommand>();
        doAnswer(invocation -> {
            captured.set(invocation.getArgument(0));
            throw new IllegalStateException("capture before DB");
        }).when(state).approveGateDecision(any(), any());
        assertThrows(IllegalStateException.class, () -> decisions.approveGate(gate.getId(),
                new ApproveGateCommand(gate.getResourceVersion(), null, null), UUID.randomUUID(), assignee));
        reset(state);
        assertThrows(ConflictException.class, () -> state.approveGateDecision(captured.get(), GateDecisionExecution.human("another actor")));
        assertEquals(0, transitionCount());
        assertEquals(1, jdbcTemplate.queryForObject("select count(*) from idempotency_keys where completed_at is null", Integer.class));
    }

    @Test
    void directCompletionDispatchesOnlyAfterActualTransitionAndReplayNeverDispatches() throws Exception {
        prepareGit();
        var key = UUID.randomUUID();
        var command = new ApproveGateCommand(gate.getResourceVersion(), "dispatch once", null);
        decisions.approveGate(gate.getId(), command, key, assignee);
        assertEquals(1, events.stream(GateReviewFinalizationService.Finalized.class).count());
        decisions.approveGate(gate.getId(), command, key, assignee);
        finalizer.recoverPendingOutcomes();
        assertEquals(1, events.stream(GateReviewFinalizationService.Finalized.class).count());
    }

    @Test
    void commentAndDecisionForOneOwnerRemainAtomicInEitherOrder() throws Exception {
        prepareGit();
        start(GateReviewVerdict.APPROVE);
        var qa = actor(TeamRole.QA);
        var base = comment("reviewer comment");
        var comment = new CreateGateReviewCommentCommand(0L, TeamRole.QA, base.repositoryAlias(), base.filePath(), base.diffSide(),
                base.baseSha(), base.headSha(), base.range(), base.selectedText(), base.body(), base.clientRequestId());
        var results = GateReviewConcurrencyTest.race(() -> comments.create(gate.getId(), comment, qa),
                () -> reviews.reviewDecision(gate.getId(), decision(0, TeamRole.QA, GateReviewVerdict.APPROVE), qa));
        assertTrue(results.stream().noneMatch(value -> value instanceof RuntimeException && !(value instanceof ConflictException)), results.toString());
        var slot = slots.findByCycleId(savedCycle().getId()).stream().filter(candidate -> candidate.getReviewerRole() == TeamRole.QA).findFirst().orElseThrow();
        assertEquals(GateReviewSlotStatus.APPROVED, slot.getStatus());
        assertEquals(qa.getId(), slot.getReviewerUserId());
        assertEquals(1, savedCycle().getResourceVersion());
        int acceptedComments = comments.list(gate.getId(), qa).size();
        assertEquals(2 + acceptedComments, receiptCount());
    }

    @Test
    void claimedOwnerCanFinishAfterLoginAndRoleChangeButOtherQaCannotTakeOver() throws Exception {
        prepareGit();
        start(GateReviewVerdict.APPROVE);
        var qa = actor(TeamRole.QA);
        String originalLogin = qa.getUsername();
        var base = comment("claimed");
        comments.create(gate.getId(), new CreateGateReviewCommentCommand(0L, TeamRole.QA, base.repositoryAlias(), base.filePath(),
                base.diffSide(), base.baseSha(), base.headSha(), base.range(), base.selectedText(), base.body(), base.clientRequestId()), qa);
        var historical = slots.findByCycleId(savedCycle().getId()).stream()
                .filter(slot -> slot.getReviewerRole() == TeamRole.QA).findFirst().orElseThrow();
        historical.setReviewerUserId(qa.getId()); historical.setReviewerUsername(originalLogin);
        historical.setStatus(GateReviewSlotStatus.IN_PROGRESS); historical.setClaimedAt(Instant.now()); slots.save(historical);
        assertThrows(ru.hgd.sdlc.domain.shared.ForbiddenException.class, () -> reviews.reviewDecision(gate.getId(), decision(0, TeamRole.QA, GateReviewVerdict.REWORK), actor(TeamRole.QA)));
        qa.setUsername("renamed");
        qa.setTeamRole(TeamRole.DEV);
        var result = reviews.reviewDecision(gate.getId(), decision(0, TeamRole.QA, GateReviewVerdict.REWORK), qa);
        var slot = result.slots().stream().filter(candidate -> candidate.reviewerRole() == TeamRole.QA).findFirst().orElseThrow();
        assertEquals(qa.getId(), slot.reviewerUserId());
        assertEquals(originalLogin, slot.reviewerUsername());
        assertEquals(GateReviewSlotStatus.REWORK_REQUESTED, slot.status());
        assertEquals(3, receiptCount());
    }

    void addWorkCheckpoint(String sha) {
        executions.save(NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId()).nodeId("work")
                .nodeKind("command").attemptNo(1).status(NodeExecutionStatus.SUCCEEDED)
                .startedAt(Instant.now().minusSeconds(60)).finishedAt(Instant.now().minusSeconds(50))
                .preAttemptSha(sha).checkpointRef("refs/test/work/base").build());
    }
    CreateGateReviewCommentCommand comment(String body, String context) throws Exception {
        if (!"RUN_ARTIFACT".equals(context)) return comment(body, "GENERAL".equals(context));
        String path = ".hgsdlc/nodes/work/attempt-1/report.md";
        var payload = (com.fasterxml.jackson.databind.node.ObjectNode) objectMapper.readTree(savedGate().getPayloadJson());
        if (!payload.has("run_scope_changes")) {
            payload.putArray("run_scope_changes").addObject().put("path", path).put("status", "added");
            var current = savedGate();
            current.setPayloadJson(payload.toString());
            gate = gateInstanceRepository.save(current);
        }
        var source = tempDir.resolve(path);
        Files.createDirectories(source.getParent());
        Files.writeString(source, "reviewed artifact\n");
        return new CreateGateReviewCommentCommand(null, null, null, null, null, null, null,
                new CreateGateReviewCommentCommand.SelectionRange(1, 1, 1, 9), "reviewed", body,
                UUID.randomUUID(), new CreateGateReviewCommentCommand.ArtifactContext(path,
                        ru.hgd.sdlc.domain.shared.util.ChecksumUtil.sha256("reviewed artifact\n")));
    }

    CreateGateReviewCommentCommand comment(String body, boolean general) throws Exception {
        return general ? new CreateGateReviewCommentCommand(null, null, null, null, null, null, null,
                null, null, body, UUID.randomUUID()) : comment(body);
    }

    CreateGateReviewCommentCommand comment(String body) throws Exception {
        String sha = git("rev-parse", "HEAD");
        return new CreateGateReviewCommentCommand(null, null, "main", "README.md", "HEAD", sha, sha,
                new CreateGateReviewCommentCommand.SelectionRange(1, 1, 1, 9), "reviewed", body, UUID.randomUUID());
    }

    String prepareGit() throws Exception {
        var root = Files.createDirectories(tempDir.resolve("main"));
        git("init", "-b", "main");
        git("config", "user.name", "Review Test");
        git("config", "user.email", "review@example.com");
        Files.writeString(root.resolve("README.md"), "baseline\n");
        git("add", "README.md");
        git("commit", "-m", "baseline");
        String sha = git("rev-parse", "HEAD");
        repositories.saveAll(List.of(RunRepositoryEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .alias("main").repoUrl("file:///unused").targetBranch("main").workBranch("main")
                .baseHeadSha(sha).createdAt(Instant.now()).updatedAt(Instant.now()).build()));
        run.setWorkBranch("main");
        run = runRepository.save(run);
        Files.writeString(root.resolve("README.md"), "reviewed change\n");
        return sha;
    }
    String git(String... arguments) throws Exception {
        var command = new ArrayList<>(List.of("git", "-C", tempDir.resolve("main").toString()));
        command.addAll(List.of(arguments));
        var process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), output);
        return output.trim();
    }
    int transitionCount() { return jdbcTemplate.queryForObject("select count(*) from audit_events where event_type = 'transition_applied'", Integer.class); }

    String renderedReworkInstruction() throws Exception {
        var flow = objectMapper.readValue(run.getFlowSnapshotJson(), ru.hgd.sdlc.application.catalog.workflow.result.FlowModel.class);
        String instruction = templates.renderInstruction("${step[\"approval\"].rework_instruction}", stepContext.resolve(run, flow));
        assertEquals(objectMapper.readTree(savedGate().getPayloadJson()).path("instruction").asText(), instruction);
        return instruction;
    }
}
