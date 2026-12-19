package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.RunNodeTransitionTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.acp.AcpPreparedTurn;
import ru.hgd.sdlc.application.execution.acp.AcpSessionOperation;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunStepAction.Outcome;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerAdapter;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.result.RunScopeChangeEntry;
import ru.hgd.sdlc.application.execution.service.AiClarificationGateService;
import ru.hgd.sdlc.application.execution.service.OwnedAcpAttemptStart;
import ru.hgd.sdlc.application.execution.service.OwnedAcpClarification;
import ru.hgd.sdlc.application.execution.service.OwnedRunAdmission;
import ru.hgd.sdlc.application.execution.service.OwnedRunStartupRecovery;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopFinalizer;
import ru.hgd.sdlc.application.execution.service.OwnedRunWorkspacePreparation;
import ru.hgd.sdlc.application.execution.service.RunPublishService;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.execution.support.CheckpointService;
import ru.hgd.sdlc.application.execution.support.RunResumePolicy;
import ru.hgd.sdlc.application.execution.support.RunScopeSnapshotService;
import ru.hgd.sdlc.application.settings.RuntimeModelSelection;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import({RuntimeIntegrationTestConfig.class, AiClarificationRestartIntegrationTest.ClarificationTestConfig.class,
        OwnedRunCreationPostgresTest.RequirementsConfig.class})
@DirtiesContext
class AiClarificationRestartIntegrationTest extends RuntimeIntegrationTestBase {
    private static final String SESSION_ID = "original-clarification-session";

    @Autowired ExecutionNodeExecutionRepository executions;
    @SpyBean AiClarificationGateService clarifications;
    @Autowired AcpProcessLifecyclePort acpProcesses;
    @Autowired RunScopeSnapshotService runScopeSnapshots;
    @Autowired WorkerRegistryRepository registry;
    @Autowired WorkerModelCatalogStore modelCatalog;
    @Autowired RuntimeModelSelection modelSelection;
    @Autowired OwnedRunAdmission.PlacementRequirements placementRequirements;
    @Autowired RunWorkerQueueRepository queue;
    @Autowired OwnedRunStartupRecovery startupRecovery;
    @Autowired OwnedRunStopFinalizer stopFinalizer;
    @Autowired OwnedRunWorkspacePreparation preparation;
    @Autowired CheckpointService checkpoints;
    @Autowired RunStepService steps;
    @Autowired RunPublishService publish;
    @Autowired RunResumePolicy resumePolicy;
    @SpyBean NodeExecutionTxService nodeWrites;
    @SpyBean RunNodeTransitionTxService transitions;
    @MockBean RunWorkerAdapter workerTransport;

    private Project project;
    private User actor;
    private String token;
    private Identity owner;
    private ClarificationProbe originalProbe;
    private OwnedAcpAttemptStart starter;
    private OwnedAcpClarification continuation;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        jdbcTemplate.update("DELETE FROM run_workers WHERE worker_id = ?", "clarification-owner");
        String remote = initGitRemoteRepoOnce().toUri().toString();
        settingsService.updateAllowParallelRuns(true, "test");
        configureRuntime(tempDir.resolve("workspace"), remote);
        project = createProject(remote);
        actor = userRepository.findByUsername("admin").orElseThrow();
        token = loginAsAdmin();
        owner = new Identity("clarification-owner", UUID.randomUUID());
        assertTrue(registry.insertStarting(new Registration(owner, URI.create("http://clarification-owner:8080/internal"),
                tempDir.resolve("worker-pvc").toString(), "compatible", 2)));
        long revision = placementRequirements.current().settingsRevision();
        assertTrue(registry.recordSettingsApplied(owner, revision, 2));
        assertTrue(registry.markReady(owner, revision));
        var selection = modelSelection.forAgent("codex");
        var timeout = placementRequirements.current().heartbeatTimeout();
        var lookup = modelCatalog.readOrRequest(selection);
        if (lookup.snapshot().isEmpty()) {
            var claim = modelCatalog.claim(selection, owner, timeout, lookup.checkId().orElseThrow()).orElseThrow();
            assertTrue(modelCatalog.finish(claim, WorkerModelCatalogStore.Outcome.PUBLISH,
                    List.of(new AcpModelInfo("stub-acp-model", "Stub ACP Model", "Integration fixture")), timeout));
        }
        reset(acpProcesses);
        when(acpProcesses.hasCapacity(any())).thenReturn(true);
        when(acpProcesses.reserveRunSlot(any())).thenReturn(true);
        originalProbe = new ClarificationProbe();
        starter = new OwnedAcpAttemptStart(originalProbe.acp, nodeWrites, preparation, checkpoints);
        continuation = new OwnedAcpClarification(clarifications, queue, acpProcesses, originalProbe.acp);
    }

    @Test
    void queuedAnswerRestartsInSameAttemptAndClaimedRunCrashes() throws Exception {
        var flow = createPublishedFlow("clarification-restart", flowYaml("clarification-restart", "result.txt", "done"), "work");
        var exactFlow = createPublishedFlow("clarification-exact",
                flowYaml("clarification-exact", "result.txt", "done")
                        .replace("enabled: true", "enabled: true, assignee: TEAM_MEMBER"), "work");
        var qa = createTeamUser("clarification-qa", "qa", TeamRole.QA, project.getTeamId());
        var member = createTeamUser("clarification-member", "member", TeamRole.TEAM_MEMBER, project.getTeamId());
        var outsider = createTeamUser("clarification-outsider", "outsider", TeamRole.QA, createTeam("other").getId());
        UUID runId = start(flow.getCanonicalName(), RunStatus.WAITING_GATE);
        UUID claimedRunId = start(exactFlow.getCanonicalName(), RunStatus.WAITING_GATE);
        when(acpProcesses.hasCapacity(eq(runId))).thenReturn(false);
        var attempt = executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "work").getFirst();
        assertNotNull(attempt.getCheckpointRef());
        assertNull(attempt.getStepSummaryJson());
        var first = openGate(runId);
        assertEquals(1, first.getClarificationTurn());
        var firstQuestion = clarifications.read(first.getId(), qa);
        assertTrue(firstQuestion.canAnswer());
        assertEquals(firstQuestion.originalForm(), firstQuestion.summary().at("/clarification/form"));
        assertFalse(Files.exists(attemptPath(runId, 1).resolve("clarification")));
        assertFalse(Files.exists(attemptPath(runId, 1).resolve("result.txt")));
        assertThrows(NotFoundException.class, () -> clarifications.read(first.getId(), outsider));
        var answers = objectMapper.readTree("{\"answer\":\"keep\"}");
        UUID key = UUID.randomUUID();
        assertThrows(ValidationException.class, () -> clarifications.answer(first.getId(), first.getResourceVersion(),
                key, objectMapper.createObjectNode(), actor));
        var decision = clarifications.answer(first.getId(), first.getResourceVersion(), key, answers, actor);
        assertEquals(decision, clarifications.answer(first.getId(), first.getResourceVersion(), key, answers, actor));
        assertThrows(ConflictException.class, () -> clarifications.answer(first.getId(), first.getResourceVersion(),
                key, objectMapper.readTree("{\"answer\":\"replace\"}"), actor));

        assertEquals(Outcome.CAPACITY_UNAVAILABLE, steps.processOwnedTickStep(work(runId), starter, continuation));
        assertEquals(List.of(1), originalProbe.turns(runId));
        verify(originalProbe.acp, times(2)).prepareNodeTurn(any());
        verify(originalProbe.acp, times(2)).prompt(any());
        assertQueued(runRepository, runId, first.getId());
        assertEquals(GateStatus.SUBMITTED, gateInstanceRepository.findById(first.getId()).orElseThrow().getStatus());
        assertEquals("keep", clarifications.read(first.getId(), actor).filledForm().at("/fields/0/value").asText());
        Files.delete(attemptPath(runId, 1).resolve("step-summary.json"));

        var claimedGate = openGate(claimedRunId);
        assertTrue(clarifications.read(claimedGate.getId(), member).canAnswer());
        assertFalse(clarifications.read(claimedGate.getId(), qa).canAnswer());
        assertThrows(ForbiddenException.class, () -> clarifications.answer(claimedGate.getId(),
                claimedGate.getResourceVersion(), UUID.randomUUID(), answers, qa));
        var claimed = clarifications.answer(claimedGate.getId(), claimedGate.getResourceVersion(), UUID.randomUUID(), answers, actor);
        claim(claimedRunId, claimed.gateId());
        RunWork interrupted = work(claimedRunId);
        assertEquals(RunStatus.RUNNING, runRepository.findById(claimedRunId).orElseThrow().getStatus());

        restartOwner();
        assertQueued(runRepository, runId, first.getId());
        assertEquals(RunStatus.CRASHED, runRepository.findById(claimedRunId).orElseThrow().getStatus());
        assertFalse(steps.processOwnedExecutionStep(interrupted, starter, continuation));
        assertEquals(List.of(1), originalProbe.turns(claimedRunId));
        assertEquals(List.of(1), originalProbe.turns(runId));
        when(acpProcesses.hasCapacity(eq(runId))).thenReturn(true);
        drive(runId, RunStatus.WAITING_GATE);
        assertEquals(List.of(1, 2), originalProbe.turns(runId));
        var secondGate = openGate(runId);
        UUID secondGateId = secondGate.getId();
        assertNotEquals(first.getId(), secondGateId);
        assertEquals(attempt.getId(), secondGate.getNodeExecutionId());
        assertEquals(2, secondGate.getClarificationTurn());
        assertEquals(decision.decisionId(), clarifications.answer(first.getId(), first.getResourceVersion(), key, answers, actor).decisionId());
        assertEquals(GateStatus.AWAITING_INPUT, openGate(runId).getStatus());
        Files.delete(attemptPath(runId, 1).resolve("step-summary.json"));

        restartOwner();
        var second = clarifications.read(secondGateId, actor);
        assertTrue(second.canAnswer());
        assertEquals("Who receives notification?", second.originalForm().at("/fields/0/label").asText());
        clarifications.answer(secondGateId, second.gate().resourceVersion(), UUID.randomUUID(),
                objectMapper.readTree("{\"answer\":\"owner\"}"), actor);
        assertQueued(runRepository, runId, secondGateId);
        drive(runId, RunStatus.COMPLETED);
        var terminal = runRepository.findById(runId).orElseThrow();
        var attempts = executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "work");
        assertEquals(1, attempts.size());
        var completed = attempts.getFirst();
        assertEquals(attempt.getId(), completed.getId());
        assertEquals(attempt.getCheckpointRef(), completed.getCheckpointRef());
        assertEquals(SESSION_ID, completed.getAgentSessionId());
        assertEquals(NodeExecutionStatus.SUCCEEDED, completed.getStatus());
        var summary = objectMapper.readTree(completed.getStepSummaryJson());
        assertEquals("done", summary.path("status").asText());
        assertEquals("on_done", summary.path("route").asText());
        assertFalse(summary.has("clarification"));
        assertEquals(List.of(1, 2, 3), originalProbe.turns(runId));
        assertEquals(1, executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "done").size());
        assertNull(terminal.getQueuedGateId());
        assertNull(terminal.getQueuedAt());
        assertNull(terminal.getQueuedReason());
        assertEquals("keep owner", Files.readString(attemptPath(runId, 1).resolve("result.txt")));
        assertEquals("keep", clarifications.read(first.getId(), actor).filledForm().at("/fields/0/value").asText());
        assertEquals("owner", clarifications.read(secondGateId, actor).filledForm().at("/fields/0/value").asText());
        assertTrue(clarifications.read(first.getId(), actor).originalForm().at("/fields/0/value").isNull());
    }

    @Test
    void committedClarificationGateSurvivesUnconfirmedProcessStopAndOwnerRestart() throws Exception {
        var flow = createPublishedFlow("clarification-stop-unconfirmed",
                flowYaml("clarification-stop-unconfirmed", "result.txt", "done"), "work");
        originalProbe.script = (turn, summary) -> {
            if (turn.turnNo() == 1) {
                Files.writeString(summary, clarificationSummary(1, "Who receives notification?"));
            } else {
                assertEquals(2, turn.turnNo());
                assertEquals(AcpSessionOperation.LOAD_SESSION, turn.sessionOperation());
                assertEquals(SESSION_ID, turn.sessionId());
                assertEquals("keep", turn.reply());
                Files.writeString(summary.resolveSibling("result.txt"), turn.reply());
                Files.writeString(summary, doneSummary(1));
            }
            return "work recorded";
        };
        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Restart clarification",
                "isolated_attempt_sessions", "require_all_gates");
        assertTrue(preparation.prepare(work(runId)));
        var queued = work(runId);
        doAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertEquals(RunStatus.WAITING_GATE, runRepository.findById(runId).orElseThrow().getStatus());
            var gate = openGate(runId);
            assertEquals(GateKind.AI_CLARIFICATION, gate.getGateKind());
            assertEquals(NodeExecutionStatus.WAITING_GATE,
                    executions.findById(gate.getNodeExecutionId()).orElseThrow().getStatus());
            throw new AcpRuntimeException("ACP_COMPLETION_STOP_UNCONFIRMED", "The former ACP process is still stopping");
        }).when(acpProcesses).stop(runId, "wait for AI clarification answer");

        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(queued, starter, continuation));

        var gate = openGate(runId);
        var attempt = executions.findById(gate.getNodeExecutionId()).orElseThrow();
        assertNotNull(attempt.getCheckpointRef());
        assertEquals(SESSION_ID, attempt.getAgentSessionId());
        assertEquals(1, gate.getClarificationTurn());
        assertTrue(work(runId).resourceVersion() > queued.resourceVersion());
        verify(acpProcesses).stop(runId, "wait for AI clarification answer");
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(queued, starter, continuation));
        assertEquals(List.of(1), originalProbe.turns(runId));
        assertEquals(1, gateInstanceRepository.findByRunIdOrderByOpenedAtDesc(runId).size());
        assertEquals(1, executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "work").size());

        // The replacement owner can resume the durable Gate once the previous writer has exited.
        doNothing().when(acpProcesses).stop(runId, "wait for AI clarification answer");
        restartOwner();
        assertEquals(gate.getId(), openGate(runId).getId());
        answer(runId, gate);
        drive(runId, RunStatus.COMPLETED);

        assertEquals(List.of(1, 2), originalProbe.turns(runId));
        assertSubmittedAnswer(gate);
        var completed = executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "work");
        assertEquals(1, completed.size());
        assertEquals(attempt.getId(), completed.getFirst().getId());
        assertEquals(attempt.getCheckpointRef(), completed.getFirst().getCheckpointRef());
        assertEquals(SESSION_ID, completed.getFirst().getAgentSessionId());
        assertEquals(NodeExecutionStatus.SUCCEEDED, completed.getFirst().getStatus());
        var events = auditEventRepository.findByRunIdOrderBySequenceNoAsc(runId).stream()
                .map(ru.hgd.sdlc.domain.execution.AuditEventEntity::getEventType).toList();
        assertEquals(1, events.stream().filter("gate_opened"::equals).count());
        assertEquals(1, events.stream().filter(AuditEvent.GATE_INPUT_SUBMITTED::equals).count());
        assertFalse(events.contains(AuditEvent.RUN_FAILED));
    }

    @Test
    void reworkCarriesForwardTheFlowArtifactAndStartsWithACleanSummary() throws Exception {
        var flow = createPublishedFlow("clarification-rework", flowYaml("clarification-rework", "clarification/spec.md", "review") + """
                  - id: review
                    title: Review
                    type: human_approval
                    execution_context: []
                    assignee: TEAM_MEMBER
                    on_approve: {transition: done}
                    on_rework: {transition: work}
                """, "work");
        List<ProbeTurn> requests = new ArrayList<>();
        originalProbe.script = (request, summary) -> {
            requests.add(request);
            if ("retry_continuation".equals(request.sessionLookup())) {
                // The agent cannot restore the deleted artifact and leaves the workspace as is
                return "cannot restore the deleted file";
            }
            int attemptNo = request.attemptNo();
            int turnNo = request.turnNo();
            Path spec = summary.resolveSibling("clarification/spec.md");
            if (turnNo == 1) {
                if (attemptNo == 2) {
                    assertEquals("First spec", Files.readString(spec));
                }
                Files.writeString(summary, clarificationSummary(attemptNo, "Question for attempt " + attemptNo));
            } else {
                if (attemptNo == 1) {
                    Files.createDirectories(spec.getParent());
                    Files.writeString(spec, "First spec");
                } else {
                    Files.delete(spec);
                }
                Files.writeString(summary, doneSummary(attemptNo));
            }
            return "work recorded";
        };

        UUID runId = start(flow.getCanonicalName(), RunStatus.WAITING_GATE);
        var first = openGate(runId);
        answer(runId, first);
        drive(runId, RunStatus.WAITING_GATE);
        var review = waitForGateStatus(runId, Duration.ofSeconds(15), GateStatus.AWAITING_ASSIGNEE_DECISION);
        var reviewExecution = executions.findById(review.getNodeExecutionId()).orElseThrow();
        assertTrue(runScopeSnapshots.listRunScopeChanges(runRepository.findById(runId).orElseThrow(), reviewExecution)
                .stream().map(RunScopeChangeEntry::path).anyMatch("nodes/work/attempt-1/clarification/spec.md"::equals));

        mockMvc.perform(post("/api/gates/{gateId}/request-rework", review.getId())
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "expected_gate_version", review.getResourceVersion(), "instruction", "Revise the spec",
                                "keep_changes", true, "session_policy", "new_session", "reviewed_artifact_version_ids", List.of()))))
                .andExpect(status().isAccepted());
        drive(runId, RunStatus.WAITING_GATE);
        var second = waitForGateStatus(runId, Duration.ofSeconds(15), GateStatus.AWAITING_INPUT);
        assertEquals(GateKind.AI_CLARIFICATION, second.getGateKind());
        assertNotEquals(first.getNodeExecutionId(), second.getNodeExecutionId());
        assertEquals(1, second.getClarificationTurn());
        var secondQuestion = clarifications.read(second.getId(), actor);
        assertEquals(2, secondQuestion.summary().path("attempt").asInt());
        assertEquals("Question for attempt 2", secondQuestion.originalForm().at("/fields/0/label").asText());
        assertEquals("Question for attempt 1", clarifications.read(first.getId(), actor).originalForm().at("/fields/0/label").asText());

        answer(runId, second);
        drive(runId, RunStatus.FAILED);
        var failed = waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.FAILED);
        assertEquals("NODE_VALIDATION_FAILED", failed.getErrorCode());
        assertTrue(failed.getErrorMessage().contains("clarification/spec.md"), failed.getErrorMessage());
        assertNull(executions.findById(second.getNodeExecutionId()).orElseThrow().getStepSummaryJson());
        // The deleted artifact is asked for in the same session (two turns) before the attempt fails
        assertEquals(List.of(1, 2, 1, 2, 3, 4), originalProbe.turns(runId));
        for (var turn : requests.subList(4, 6)) {
            assertEquals("retry_continuation", turn.sessionLookup());
            assertEquals(AcpSessionOperation.LOAD_SESSION, turn.sessionOperation());
            assertTrue(turn.reply().contains("clarification/spec.md"));
        }
        assertEquals(2, executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "work").size());
        verify(originalProbe.acp, times(4)).prepareNodeTurn(any());
        verify(originalProbe.acp, times(6)).prompt(any());
    }

    @Test
    void missingOutputIsRegeneratedInTheSameSessionWithoutANewAttempt() throws Exception {
        var flow = createPublishedFlow("clarification-regenerate",
                flowYaml("clarification-regenerate", "result.txt", "done").replace("enabled: true", "enabled: false"),
                "work");
        List<ProbeTurn> turns = new ArrayList<>();
        originalProbe.script = (request, summary) -> {
            turns.add(request);
            if ("retry_continuation".equals(request.sessionLookup())) {
                // Only the missing output is written: the summary and the task are not repeated
                Files.writeString(summary.resolveSibling("result.txt"), "Finished");
            } else {
                Files.writeString(summary, doneSummary(1));
            }
            return "work recorded";
        };

        UUID runId = start(flow.getCanonicalName(), RunStatus.COMPLETED);

        assertEquals(1, executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "work").size());
        assertEquals(2, turns.size());
        verify(originalProbe.acp, times(1)).prepareNodeTurn(any());
        verify(originalProbe.acp, times(2)).prompt(any());
        assertEquals(AcpSessionOperation.NEW_SESSION, turns.get(0).sessionOperation());
        assertEquals(AcpSessionOperation.LOAD_SESSION, turns.get(1).sessionOperation());
        assertEquals(turns.get(0).executionId(), turns.get(1).executionId());
        assertEquals(2, turns.get(1).turnNo());
        assertTrue(turns.get(1).reply().contains("result.txt"));
        var work = executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "work").getFirst();
        assertEquals(NodeExecutionStatus.SUCCEEDED, work.getStatus());
        // The summary of the first turn is kept: the regeneration turn does not repeat it
        assertEquals("on_done", objectMapper.readTree(work.getStepSummaryJson()).path("route").asText());
    }

    @Test
    void correctionTurnCanOpenClarificationAndContinueTheSameAttempt() throws Exception {
        var flow = createPublishedFlow("clarification-during-repair",
                flowYaml("clarification-during-repair", "result.txt", "done"), "work");
        originalProbe.script = (turn, summary) -> {
            switch (turn.turnNo()) {
                case 1 -> Files.writeString(summary, doneSummary(1));
                case 2 -> {
                    assertEquals("retry_continuation", turn.sessionLookup());
                    assertTrue(turn.reply().contains("result.txt"));
                    Files.writeString(summary, clarificationSummary(1, "Who receives notification?"));
                }
                case 3 -> {
                    assertEquals("ai_clarification", turn.sessionLookup());
                    assertEquals(SESSION_ID, turn.sessionId());
                    assertEquals("keep", turn.reply());
                    Files.writeString(summary.resolveSibling("result.txt"), turn.reply());
                    Files.writeString(summary, doneSummary(1));
                }
                default -> fail("Unexpected turn " + turn.turnNo());
            }
            return "work recorded";
        };

        UUID runId = start(flow.getCanonicalName(), RunStatus.WAITING_GATE);

        var gate = openGate(runId);
        assertEquals(2, gate.getClarificationTurn());
        var attempt = executions.findById(gate.getNodeExecutionId()).orElseThrow();
        assertEquals(NodeExecutionStatus.WAITING_GATE, attempt.getStatus());
        assertEquals(SESSION_ID, attempt.getAgentSessionId());
        assertEquals(List.of(1, 2), originalProbe.turns(runId));
        var events = auditEventRepository.findByRunIdOrderBySequenceNoAsc(runId).stream()
                .map(ru.hgd.sdlc.domain.execution.AuditEventEntity::getEventType).toList();
        int requested = events.indexOf("ai_retry_continuation_requested");
        int opened = events.indexOf("gate_opened");
        int succeeded = events.indexOf("ai_retry_continuation_succeeded");
        assertTrue(requested >= 0 && opened > requested && succeeded > opened, events.toString());

        answer(runId, gate);
        drive(runId, RunStatus.COMPLETED);

        assertEquals(List.of(1, 2, 3), originalProbe.turns(runId));
        var completed = executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "work");
        assertEquals(1, completed.size());
        assertEquals(attempt.getId(), completed.getFirst().getId());
        assertEquals(attempt.getCheckpointRef(), completed.getFirst().getCheckpointRef());
        assertEquals(NodeExecutionStatus.SUCCEEDED, completed.getFirst().getStatus());
        assertSubmittedAnswer(gate);
    }

    @Test
    void invalidStepSummaryIsFixedByContinuationInTheSameSession() throws Exception {
        var flow = createPublishedFlow("summary-continuation",
                flowYaml("summary-continuation", "result.txt", "done").replace("enabled: true", "enabled: false"),
                "work");
        List<ProbeTurn> turns = new ArrayList<>();
        originalProbe.script = (request, summary) -> {
            turns.add(request);
            Files.writeString(summary.resolveSibling("result.txt"), "Finished");
            // the first summary has no `actions`; the continuation turn only rewrites the summary
            Files.writeString(summary, "retry_continuation".equals(request.sessionLookup())
                    ? doneSummary(1)
                    : "{\"step_id\":\"work\",\"attempt\":1,\"status\":\"done\",\"route\":\"on_done\"}");
            return "work recorded";
        };

        UUID runId = start(flow.getCanonicalName(), RunStatus.COMPLETED);

        assertEquals(1, executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "work").size());
        assertEquals(2, turns.size());
        verify(originalProbe.acp, times(1)).prepareNodeTurn(any());
        verify(originalProbe.acp, times(2)).prompt(any());
        assertEquals(AcpSessionOperation.LOAD_SESSION, turns.get(1).sessionOperation());
        assertTrue(turns.get(1).reply().contains("$.actions"));
        var events = auditEventRepository.findByRunIdOrderBySequenceNoAsc(runId).stream()
                .map(ru.hgd.sdlc.domain.execution.AuditEventEntity::getEventType).toList();
        assertTrue(events.contains("ai_retry_continuation_requested"), events.toString());
        assertTrue(events.contains("ai_retry_continuation_succeeded"), events.toString());
        assertEquals(NodeExecutionStatus.SUCCEEDED,
                executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "work").getFirst().getStatus());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidClarifications")
    void invalidRequestsFailBeforeOpeningAGate(String scenario, String summary, boolean stdoutOnly, boolean enabled) throws Exception {
        String yaml = flowYaml("clarification-invalid", "result.txt", "done")
                .replace("enabled: true", "enabled: " + enabled);
        var flow = createPublishedFlow("clarification-invalid", yaml, "work");
        originalProbe.script = (request, path) -> {
            if (stdoutOnly) {
                return "STEP_SUMMARY:\n```json\n" + summary + "\n```";
            }
            Files.writeString(path, summary);
            return "work recorded";
        };

        UUID runId = start(flow.getCanonicalName(), RunStatus.FAILED);
        assertEquals("AI_CLARIFICATION_INVALID", runRepository.findById(runId).orElseThrow().getErrorCode());
        assertTrue(gateInstanceRepository.findByRunIdOrderByOpenedAtDesc(runId).isEmpty());
    }

    private static Stream<Arguments> invalidClarifications() {
        String valid = clarificationSummary(1, "Who receives notification?");
        return Stream.of(
                Arguments.of("Missing form", "{\"step_id\":\"work\",\"attempt\":1,\"status\":\"needs_input\",\"actions\":[]}", false, true),
                Arguments.of("Invalid form", valid.replace("human-form", "unknown"), false, true),
                Arguments.of("Wrong step", valid.replace("\"work\"", "\"other\""), false, true),
                Arguments.of("Wrong attempt", clarificationSummary(2, "Who receives notification?"), false, true),
                Arguments.of("Only stdout", valid, true, true),
                Arguments.of("Clarification disabled", valid, false, false));
    }

    @Test
    void needsInputStatusWithoutAFormStillUsesTheOrdinaryRouteWhenDisabled() throws Exception {
        var flow = createPublishedFlow("clarification-disabled", flowYaml("clarification-disabled", "result.txt", "done")
                .replace("enabled: true", "enabled: false"), "work");
        originalProbe.script = (request, summary) -> {
            Files.writeString(summary.resolveSibling("result.txt"), "Finished");
            Files.writeString(summary, doneSummary(1).replace("\"status\":\"done\"", "\"status\":\"needs_input\""));
            return "work recorded";
        };

        UUID runId = start(flow.getCanonicalName(), RunStatus.COMPLETED);
        assertTrue(gateInstanceRepository.findByRunIdOrderByOpenedAtDesc(runId).isEmpty());
    }

    @Test
    void rolledBackClarificationClaimRetainsTheAnswerAndDoesNotPrompt() throws Exception {
        UUID runId = startWithOptionalClarification("clarification-audit-failure");
        var gate = openGate(runId);
        answer(runId, gate);
        var queued = work(runId);
        var target = AopTestUtils.<AiClarificationGateService>getUltimateTargetObject(clarifications);
        doAnswer(call -> {
            assertTrue(((java.util.Optional<?>) call.callRealMethod()).isPresent());
            throw new DataAccessResourceFailureException("Test clarification claim rollback");
        }).when(target).claimOwned(eq(queued), eq(gate.getId()), any(), eq(SESSION_ID));

        assertThrows(DataAccessResourceFailureException.class,
                () -> steps.processOwnedExecutionStep(queued, starter, continuation));
        assertQueued(runRepository, runId, gate.getId());
        assertEquals(queued, work(runId));
        assertEquals(NodeExecutionStatus.WAITING_GATE, executions.findById(gate.getNodeExecutionId()).orElseThrow().getStatus());
        assertSubmittedAnswer(gate);
        assertEquals(List.of(1), originalProbe.turns(runId));
        verify(originalProbe.acp, times(1)).prompt(any());
        doCallRealMethod().when(target).claimOwned(eq(queued), eq(gate.getId()), any(), eq(SESSION_ID));
        drive(runId, RunStatus.COMPLETED);
        assertEquals(List.of(1, 2), originalProbe.turns(runId));
        assertEquals(1, executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "work").size());
    }

    @Test
    void cancellationTakesPrecedenceOverAnUnexpectedContinuationFailure() throws Exception {
        UUID runId = startWithOptionalClarification("clarification-cancelled");
        var gate = openGate(runId);
        originalProbe.script = (turn, summary) -> {
            assertEquals(2, turn.turnNo());
            assertEquals(RunStatus.RUNNING, runRepository.findById(runId).orElseThrow().getStatus());
            requestStop(runId);
            throw new DataAccessResourceFailureException("Test continuation failure after Stop");
        };
        answer(runId, gate);
        assertThrows(DataAccessResourceFailureException.class,
                () -> steps.processOwnedExecutionStep(work(runId), starter, continuation));
        assertTrue(stopFinalizer.finishStop(work(runId)));
        assertEquals(RunStatus.CANCELLED, runRepository.findById(runId).orElseThrow().getStatus());
        assertEquals(NodeExecutionStatus.CANCELLED, executions.findById(gate.getNodeExecutionId()).orElseThrow().getStatus());
        assertFalse(auditEventRepository.existsByRunIdAndEventType(runId, AuditEvent.RUN_FAILED));
        assertSubmittedAnswer(gate);
    }

    @Test
    void rolledBackTransitionPreservesTheRunningAttemptForOwnerRecovery() throws Exception {
        UUID runId = startWithOptionalClarification("clarification-transition-failure");
        var gate = openGate(runId);
        var target = AopTestUtils.<RunNodeTransitionTxService>getUltimateTargetObject(transitions);
        doAnswer(call -> {
            assertTrue((boolean) call.callRealMethod());
            throw new DataAccessResourceFailureException("Test completion transaction rollback");
        }).when(target).completeOwnedNode(any(), eq("on_done"), any());
        answer(runId, gate);
        assertThrows(DataAccessResourceFailureException.class,
                () -> steps.processOwnedExecutionStep(work(runId), starter, continuation));
        assertEquals(RunStatus.RUNNING, runRepository.findById(runId).orElseThrow().getStatus());
        assertEquals("work", runRepository.findById(runId).orElseThrow().getCurrentNodeId());
        assertEquals(NodeExecutionStatus.RUNNING, executions.findById(gate.getNodeExecutionId()).orElseThrow().getStatus());
        assertTrue(executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "done").isEmpty());
        assertFalse(auditEventRepository.existsByRunIdAndEventType(runId, "transition_applied"));
        assertSubmittedAnswer(gate);
        assertEquals(List.of(1, 2), originalProbe.turns(runId));
        restartOwner();
        assertEquals(RunStatus.CRASHED, runRepository.findById(runId).orElseThrow().getStatus());
        assertSubmittedAnswer(gate);
    }

    @Test
    void nextNodeStartRollbackPreservesTheSuccessfulAttemptAndAnswerForRetry() throws Exception {
        UUID runId = startWithOptionalClarification("clarification-next-node-failure");
        var gate = openGate(runId);
        answer(runId, gate);
        assertTrue(steps.processOwnedExecutionStep(work(runId), starter, continuation));
        var terminal = work(runId);
        assertEquals("done", terminal.nodeId());
        var target = AopTestUtils.<NodeExecutionTxService>getUltimateTargetObject(nodeWrites);
        doAnswer(call -> {
            assertTrue((boolean) call.callRealMethod());
            throw new DataAccessResourceFailureException("Test next-node creation rollback");
        }).when(target).recordOwnedTerminalStart(eq(terminal), any());
        assertThrows(DataAccessResourceFailureException.class,
                () -> steps.processOwnedExecutionStep(terminal, starter, continuation));

        var queued = runRepository.findById(runId).orElseThrow();
        assertEquals(RunStatus.QUEUED, queued.getStatus());
        assertEquals("done", queued.getCurrentNodeId());
        assertNull(queued.getQueuedGateId());
        assertEquals(terminal, work(runId));
        assertEquals(NodeExecutionStatus.SUCCEEDED, executions.findById(gate.getNodeExecutionId()).orElseThrow().getStatus());
        assertTrue(executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "done").isEmpty());
        assertFalse(auditEventRepository.existsByRunIdAndEventType(runId, AuditEvent.RUN_FAILED));
        assertSubmittedAnswer(gate);
        assertEquals(List.of(1, 2), originalProbe.turns(runId));
        doCallRealMethod().when(target).recordOwnedTerminalStart(eq(terminal), any());
        drive(runId, RunStatus.COMPLETED);
        assertEquals(1, executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "done").size());
    }

    @Test
    void cancellationAfterTransitionPreventsStaleNextNodeStart() throws Exception {
        UUID runId = startWithOptionalClarification("clarification-next-node-cancelled");
        var gate = openGate(runId);
        answer(runId, gate);
        assertTrue(steps.processOwnedExecutionStep(work(runId), starter, continuation));
        var terminal = work(runId);
        assertEquals("done", terminal.nodeId());
        requestStop(runId);
        assertFalse(steps.processOwnedExecutionStep(terminal, starter, continuation));
        assertTrue(stopFinalizer.finishStop(work(runId)));
        assertEquals(RunStatus.CANCELLED, runRepository.findById(runId).orElseThrow().getStatus());
        assertEquals(NodeExecutionStatus.SUCCEEDED, executions.findById(gate.getNodeExecutionId()).orElseThrow().getStatus());
        assertTrue(executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "done").isEmpty());
        assertFalse(auditEventRepository.existsByRunIdAndEventType(runId, AuditEvent.RUN_FAILED));
        assertSubmittedAnswer(gate);
    }

    @Test
    void activeClarificationCannotBeDispatchedAgainByResume() throws Exception {
        UUID runId = startWithOptionalClarification("clarification-active-worker");
        var gate = openGate(runId);
        var script = originalProbe.script;
        originalProbe.script = (turn, summary) -> {
            var active = work(runId);
            assertEquals(RunStatus.RUNNING, runRepository.findById(runId).orElseThrow().getStatus());
            resumePolicy.validateOwnedResume(active, actor);
            assertTrue(queue.findDispatchable(owner, runId).isEmpty());
            assertFalse(steps.processOwnedExecutionStep(active, starter, continuation));
            return script.execute(turn, summary);
        };
        answer(runId, gate);
        drive(runId, RunStatus.COMPLETED);
        assertEquals(1, executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "work").size());
        assertEquals(List.of(1, 2), originalProbe.turns(runId));
    }

    @Test
    void staleContinuationFailureCannotFinishTheRun() throws Exception {
        UUID runId = startWithOptionalClarification("clarification-stale-failure");
        var gate = openGate(runId);
        answer(runId, gate);
        var queued = work(runId);
        claim(runId, gate.getId());
        var active = work(runId);
        var staleFences = List.of(queued,
                new RunWork(runId, owner.workerId(), owner.incarnationId(), active.resourceVersion() + 1, active.nodeId(), active.attemptId()),
                new RunWork(runId, owner.workerId(), owner.incarnationId(), active.resourceVersion(), active.nodeId(), UUID.randomUUID()),
                new RunWork(runId, owner.workerId(), owner.incarnationId(), active.resourceVersion(), "done", active.attemptId()),
                new RunWork(runId, owner.workerId(), UUID.randomUUID(), active.resourceVersion(), active.nodeId(), active.attemptId()));
        for (var stale : staleFences) {
            assertFalse(transitions.recordOwnedNodeFailure(stale, "TEST_FAILURE", "Stale clarification failure",
                    "node_execution_failed", Map.of()));
        }
        assertEquals(active, work(runId));
        assertEquals(RunStatus.RUNNING, runRepository.findById(runId).orElseThrow().getStatus());
        assertEquals(NodeExecutionStatus.RUNNING, executions.findById(gate.getNodeExecutionId()).orElseThrow().getStatus());
        assertFalse(auditEventRepository.existsByRunIdAndEventType(runId, AuditEvent.RUN_FAILED));
        assertSubmittedAnswer(gate);
    }

    @Test
    void blankAnswerReturnsBadRequestAndTheSameVersionAcceptsACorrection() throws Exception {
        UUID runId = startWithOptionalClarification("clarification-blank-answer");
        var gate = openGate(runId);
        var respondent = createTeamUser("clarification-answerer-" + UUID.randomUUID(), "answerer",
                TeamRole.TEAM_MEMBER, project.getTeamId());
        var token = login(respondent.getUsername(), "answerer");
        var body = objectMapper.createObjectNode().put("expected_gate_version", gate.getResourceVersion())
                .put("request_id", UUID.randomUUID().toString());
        var answers = body.putObject("answers").put("answer", "\u00a0");

        mockMvc.perform(post("/api/gates/{gateId}/answer-clarification", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(body.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("validation_error"));

        var waiting = runRepository.findById(runId).orElseThrow();
        assertEquals(RunStatus.WAITING_GATE, waiting.getStatus());
        assertNull(waiting.getQueuedGateId());
        var question = clarifications.read(gate.getId(), respondent);
        assertEquals(GateStatus.AWAITING_INPUT, question.gate().status());
        assertEquals(gate.getResourceVersion(), question.gate().resourceVersion());
        assertTrue(question.canAnswer());
        assertFalse(auditEventRepository.existsByRunIdAndEventType(runId, AuditEvent.GATE_INPUT_SUBMITTED));

        answers.put("answer", "keep");
        mockMvc.perform(post("/api/gates/{gateId}/answer-clarification", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(body.toString()))
                .andExpect(status().isOk());
        assertQueued(runRepository, runId, gate.getId());
        drive(runId, RunStatus.COMPLETED);
        assertEquals(List.of(1, 2), originalProbe.turns(runId));
    }

    private UUID startWithOptionalClarification(String flowId) throws Exception {
        var flow = createPublishedFlow(flowId, flowYaml(flowId, "result.txt", "done"), "work");
        originalProbe.script = (request, summary) -> {
            var turn = request;
            if (turn.turnNo() == 1) {
                Files.writeString(summary, clarificationSummary(1, "Who receives notification?")
                        .replace("\"required\":true", "\"required\":false"));
            } else {
                Files.writeString(summary.resolveSibling("result.txt"), turn.reply());
                Files.writeString(summary, doneSummary(1));
            }
            return "work recorded";
        };
        return start(flow.getCanonicalName(), RunStatus.WAITING_GATE);
    }

    private UUID start(String flow, RunStatus expectedStatus) throws Exception {
        UUID runId = createRunViaApi(token, project.getId(), flow, "Restart clarification",
                "isolated_attempt_sessions", "require_all_gates");
        assertTrue(preparation.prepare(work(runId)));
        drive(runId, expectedStatus);
        return runId;
    }

    private RunWork work(UUID runId) {
        return queue.findOwnedRun(owner, runId).orElseThrow().fence();
    }

    private void drive(UUID runId, RunStatus expectedStatus) {
        for (int tick = 0; tick < 10; tick++) {
            var run = runRepository.findById(runId).orElseThrow();
            if (run.getStatus() == expectedStatus) return;
            if (run.getStatus() == RunStatus.QUEUED) {
                assertTrue(steps.processOwnedExecutionStep(work(runId), starter, continuation));
            } else if (run.getStatus() == RunStatus.WAITING_PUBLISH) {
                publish.publishOwned(work(runId));
            } else {
                fail("Expected " + expectedStatus + " but observed " + run.getStatus() + ": " + run.getErrorMessage());
            }
        }
        assertEquals(expectedStatus, runRepository.findById(runId).orElseThrow().getStatus());
    }

    private void answer(UUID runId, GateInstanceEntity gate) throws Exception {
        clarifications.answer(gate.getId(), gate.getResourceVersion(), UUID.randomUUID(),
                objectMapper.readTree("{\"answer\":\"keep\"}"), actor);
        assertQueued(runRepository, runId, gate.getId());
    }

    private void claim(UUID runId, UUID gateId) {
        var pending = work(runId);
        var reply = clarifications.readOwnedReply(pending, gateId).orElseThrow();
        assertTrue(clarifications.claimOwned(pending, gateId, reply, SESSION_ID).isPresent());
    }

    private void restartOwner() {
        var previous = registry.findByWorkerId(owner.workerId()).orElseThrow().registration();
        var replacement = new Identity(owner.workerId(), UUID.randomUUID());
        assertTrue(registry.replaceStarting(new Registration(replacement, previous.endpoint(), previous.workspaceRoot(),
                previous.executionProfileKey(), previous.capacity()), owner.incarnationId()));
        long revision = placementRequirements.current().settingsRevision();
        jdbcTemplate.update("UPDATE run_workers SET settings_applied_revision = ? WHERE worker_id = ?",
                revision, replacement.workerId());
        assertTrue(startupRecovery.reconcileBeforeReady(replacement));
        assertTrue(registry.markReady(replacement, revision));
        owner = replacement;
    }

    private void requestStop(UUID runId) {
        try {
            mockMvc.perform(post("/api/runs/{runId}/cancel", runId).header("Authorization", "Bearer " + token))
                    .andExpect(status().isAccepted());
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
        assertEquals(RunStatus.STOPPING, runRepository.findById(runId).orElseThrow().getStatus());
    }

    private void assertSubmittedAnswer(GateInstanceEntity gate) {
        var answer = clarifications.read(gate.getId(), actor);
        assertEquals(GateStatus.SUBMITTED, answer.gate().status());
        assertEquals("keep", answer.filledForm().at("/fields/0/value").asText());
    }

    private Path attemptPath(UUID runId, int attemptNo) {
        return Path.of(runRepository.findById(runId).orElseThrow().getWorkspaceRoot(),
                ".hgsdlc", "nodes", "work", "attempt-" + attemptNo);
    }

    private GateInstanceEntity openGate(UUID runId) {
        return gateInstanceRepository.findFirstByRunIdAndStatusInOrderByOpenedAtDesc(runId, List.of(GateStatus.AWAITING_INPUT))
                .orElseThrow();
    }

    private static void assertQueued(ExecutionRunRepository runs, UUID runId, UUID gateId) {
        var run = runs.findById(runId).orElseThrow();
        assertEquals(RunStatus.QUEUED, run.getStatus(), run.getErrorMessage());
        assertEquals(gateId, run.getQueuedGateId());
    }

    @TestConfiguration
    static class ClarificationTestConfig {
        @Bean
        @Primary
        AcpProcessLifecyclePort controlledAcpCapacity() {
            return mock(AcpProcessLifecyclePort.class);
        }
    }

    private record ProbeTurn(UUID runId, UUID executionId, int attemptNo, int turnNo,
                             AcpSessionOperation sessionOperation, String sessionId, String sessionLookup,
                             String reply, Path summary) {}

    private static class ClarificationProbe {
        private final AcpRuntimePort acp = mock(AcpRuntimePort.class);
        private final List<ProbeTurn> turns = new ArrayList<>();
        private TurnScript script = ClarificationProbe::restartTurn;

        private ClarificationProbe() {
            doCallRealMethod().when(acp).prompt(any());
            when(acp.prepareNodeTurn(any())).thenAnswer(call -> {
                AcpRuntimePort.NodeTurnRequest request = call.getArgument(0);
                var summary = request.runWorkspaceRoot().resolve(".hgsdlc/nodes/work/attempt-" + request.execution().attemptNo())
                        .resolve("step-summary.json");
                var clarificationTurn = request.clarificationTurn();
                return prepare(new ProbeTurn(request.run().id(), request.execution().id(), request.execution().attemptNo(),
                        clarificationTurn == null ? 1 : clarificationTurn.turnNo(), request.sessionOperation(), request.sessionId(),
                        request.sessionLookup(), clarificationTurn == null ? null : clarificationTurn.reply(), summary));
            });
        }

        List<Integer> turns(UUID runId) {
            return turns.stream().filter(turn -> turn.runId().equals(runId)).map(ProbeTurn::turnNo).toList();
        }

        private AcpPreparedTurn prepare(ProbeTurn turn) {
            return new AcpPreparedTurn(SESSION_ID, null, () -> {
                try {
                    if (!"retry_continuation".equals(turn.sessionLookup())) {
                        assertFalse(Files.exists(turn.summary()), "Every ACP turn must start with a clean step summary");
                    }
                    String text = script.execute(turn, turn.summary());
                    turns.add(turn);
                    return new AcpTurnResult(SESSION_ID, null, "end_turn", text);
                } catch (IOException ex) {
                    throw new UncheckedIOException(ex);
                }
            }, () -> {}, () -> {}, followup -> prepare(new ProbeTurn(turn.runId(), turn.executionId(), turn.attemptNo(),
                    followup.turnNo(), AcpSessionOperation.LOAD_SESSION, SESSION_ID, "retry_continuation", followup.reply(), turn.summary())));
        }

        private static String restartTurn(ProbeTurn turn, Path summary) throws IOException {
            if (turn.turnNo() > 1) {
                assertEquals(AcpSessionOperation.LOAD_SESSION, turn.sessionOperation());
                assertEquals(SESSION_ID, turn.sessionId());
                assertEquals(turn.turnNo() == 2 ? "keep" : "owner", turn.reply());
            }
            Path result = summary.resolveSibling("result.txt");
            switch (turn.turnNo()) {
                case 1 -> Files.writeString(summary, clarificationSummary(1, "What to do with the duplicate?"));
                case 2 -> {
                    Files.writeString(summary, clarificationSummary(1, "Who receives notification?"));
                    Files.writeString(result, turn.reply());
                }
                case 3 -> {
                    Files.writeString(result, " " + turn.reply(), StandardOpenOption.APPEND);
                    Files.writeString(summary, doneSummary(1));
                }
                default -> fail("Unexpected clarification turn " + turn.turnNo());
            }
            return "work recorded";
        }
    }

    private interface TurnScript {
        String execute(ProbeTurn turn, Path summary) throws IOException;
    }

    private static String clarificationSummary(int attemptNo, String question) {
        return """
                {"step_id":"work","attempt":%d,"status":"needs_input","actions":["Checked the request"],"clarification":{
                  "form":{"kind":"human-form","version":"1","title":"Question","fields":[
                    {"id":"answer","type":"text","label":"%s","required":true,"value":null}
                  ]}
                }}
                """.formatted(attemptNo, question);
    }

    private static String doneSummary(int attemptNo) {
        return """
                {"step_id":"work","attempt":%d,"status":"done","route":"on_done","actions":["Recorded the answers"]}
                """.formatted(attemptNo);
    }

    private static String flowYaml(String id, String artifactPath, String successNode) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Clarification restart
                start_node_id: work
                failure_node_id: failed
                nodes:
                  - id: work
                    title: Work
                    type: ai
                    routing_type: dynamic
                    clarification: {enabled: true}
                    execution_context: []
                    instruction: Record the answers
                    skill_refs: []
                    produced_artifacts:
                      - {scope: run, path: "**/%s", required: true}
                    expected_mutations: []
                    on_done: {transition: %s}
                  - id: done
                    title: Done
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                  - id: failed
                    title: Failed
                    type: terminal
                    terminal_status: failed
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(id, id, artifactPath, successNode);
    }
}
