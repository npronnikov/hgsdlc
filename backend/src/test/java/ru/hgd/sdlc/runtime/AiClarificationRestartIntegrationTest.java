package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.support.ScheduledMethodRunnable;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpCapacityScheduler;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.acp.AcpSessionOperation;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.application.execution.port.in.ExecutionClarificationUseCase;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.RunScopeChangeEntry;
import ru.hgd.sdlc.application.execution.service.AiClarificationGateService;
import ru.hgd.sdlc.application.execution.service.RuntimeCommandService;
import ru.hgd.sdlc.application.execution.support.RunScopeSnapshotService;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.application.execution.acp.AcpSessionOperation;
import ru.hgd.sdlc.domain.execution.ActorType;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({RuntimeIntegrationTestConfig.class, AiClarificationRestartIntegrationTest.ClarificationTestConfig.class})
class AiClarificationRestartIntegrationTest extends RuntimeIntegrationTestBase {
    private static final String DATABASE =
            "jdbc:h2:mem:clarification_restart_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;MODE=PostgreSQL";
    private static final String SESSION_ID = "original-clarification-session";

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> DATABASE);
    }

    @Autowired RuntimeCommandService runtime;
    @Autowired ExecutionNodeExecutionRepository executions;
    @Autowired AiClarificationGateService clarifications;
    @Autowired AcpProcessLifecyclePort acpProcesses;
    @Autowired ClarificationProbe originalProbe;
    @Autowired RunScopeSnapshotService runScopeSnapshots;
    @SpyBean AuditTxService auditWrites;
    @SpyBean NodeExecutionTxService nodeWrites;
    @SpyBean RunStateTxService runState;

    private Project project;
    private User actor;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        String remote = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), remote);
        project = createProject(remote);
        actor = userRepository.findByUsername("admin").orElseThrow();
        originalProbe.capacity = true;
        originalProbe.script = ClarificationProbe::restartTurn;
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
        originalProbe.capacity = false;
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

        assertTrue(runtime.tryDispatchQueuedRunStep(runId));
        assertEquals(List.of(1), originalProbe.turns(runId));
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
        assertTrue(clarifications.claim(claimedRunId, claimed.gateId(), 0).isPresent());
        assertEquals(RunStatus.RUNNING, runRepository.findById(claimedRunId).orElseThrow().getStatus());

        UUID secondGateId;
        try (var restarted = restart()) {
            var probe = restarted.getBean(ClarificationProbe.class);
            var freshRuns = restarted.getBean(ExecutionRunRepository.class);
            assertQueued(freshRuns, runId, first.getId());
            assertEquals(RunStatus.CRASHED, freshRuns.findById(claimedRunId).orElseThrow().getStatus());
            assertTrue(probe.turns(claimedRunId).isEmpty());
            assertTrue(probe.turns(runId).isEmpty());
            probe.capacity = true;
            retryQueuedRuns(restarted);
            var waiting = freshRuns.findById(runId).orElseThrow();
            assertEquals(RunStatus.WAITING_GATE, waiting.getStatus(), waiting.getErrorMessage());
            assertEquals(List.of(2), probe.turns(runId));
            var second = openGate(runId);
            secondGateId = second.getId();
            assertNotEquals(first.getId(), secondGateId);
            assertEquals(attempt.getId(), second.getNodeExecutionId());
            assertEquals(2, second.getClarificationTurn());
            assertEquals(decision.decisionId(),
                    clarifications.answer(first.getId(), first.getResourceVersion(), key, answers, actor).decisionId());
            assertEquals(GateStatus.AWAITING_INPUT, openGate(runId).getStatus());
        }
        Files.delete(attemptPath(runId, 1).resolve("step-summary.json"));

        try (var restarted = restart()) {
            var probe = restarted.getBean(ClarificationProbe.class);
            var freshRuns = restarted.getBean(ExecutionRunRepository.class);
            var freshGates = restarted.getBean(ExecutionClarificationUseCase.class);
            var second = freshGates.read(secondGateId, actor);
            assertTrue(second.canAnswer());
            assertEquals("Who receives notification?", second.originalForm().at("/fields/0/label").asText());
            freshGates.answer(secondGateId, second.gate().getResourceVersion(), UUID.randomUUID(),
                    objectMapper.readTree("{\"answer\":\"owner\"}"), actor);
            assertQueued(freshRuns, runId, secondGateId);
            probe.capacity = true;
            retryQueuedRuns(restarted);
            var terminal = freshRuns.findById(runId).orElseThrow();
            assertEquals(RunStatus.COMPLETED, terminal.getStatus(), terminal.getErrorMessage());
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
            assertEquals(List.of(3), probe.turns(runId));
            assertEquals(1, executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "done").size());
            assertNull(terminal.getQueuedGateId());
            assertNull(terminal.getQueuedAt());
            assertNull(terminal.getQueuedReason());
            assertEquals("keep owner", Files.readString(attemptPath(runId, 1).resolve("result.txt")));
            assertEquals("keep", freshGates.read(first.getId(), actor).filledForm().at("/fields/0/value").asText());
            assertEquals("owner", freshGates.read(secondGateId, actor).filledForm().at("/fields/0/value").asText());
            assertTrue(freshGates.read(first.getId(), actor).originalForm().at("/fields/0/value").isNull());
        }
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
        List<AcpRuntimePort.NodeTurnRequest> requests = new CopyOnWriteArrayList<>();
        originalProbe.script = (request, summary) -> {
            requests.add(request);
            if ("retry_continuation".equals(request.sessionLookup())) {
                // The agent cannot restore the deleted artifact and leaves the workspace as is
                return "cannot restore the deleted file";
            }
            int attemptNo = request.execution().getAttemptNo();
            int turnNo = request.clarificationTurn().turnNo();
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
        answerAndDispatch(runId, first);
        var review = waitForGateStatus(runId, Duration.ofSeconds(15), GateStatus.AWAITING_ASSIGNEE_DECISION);
        var reviewExecution = executions.findById(review.getNodeExecutionId()).orElseThrow();
        assertTrue(runScopeSnapshots.listRunScopeChanges(runRepository.findById(runId).orElseThrow(), reviewExecution)
                .stream().map(RunScopeChangeEntry::path).anyMatch("nodes/work/attempt-1/clarification/spec.md"::equals));

        runtime.requestRework(review.getId(), new ReworkGateCommand(review.getResourceVersion(), null,
                "Revise the spec", true, "new_session", List.of()), UUID.randomUUID(), actor);

        var second = waitForGateStatus(runId, Duration.ofSeconds(15), GateStatus.AWAITING_INPUT);
        assertEquals(GateKind.AI_CLARIFICATION, second.getGateKind());
        assertNotEquals(first.getNodeExecutionId(), second.getNodeExecutionId());
        assertEquals(1, second.getClarificationTurn());
        var secondQuestion = clarifications.read(second.getId(), actor);
        assertEquals(2, secondQuestion.summary().path("attempt").asInt());
        assertEquals("Question for attempt 2", secondQuestion.originalForm().at("/fields/0/label").asText());
        assertEquals("Question for attempt 1", clarifications.read(first.getId(), actor).originalForm().at("/fields/0/label").asText());

        answerAndDispatch(runId, second);
        var failed = waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.FAILED);
        assertEquals("NODE_VALIDATION_FAILED", failed.getErrorCode());
        assertTrue(failed.getErrorMessage().contains("clarification/spec.md"), failed.getErrorMessage());
        assertNull(executions.findById(second.getNodeExecutionId()).orElseThrow().getStepSummaryJson());
        // The deleted artifact is asked for in the same session (two turns) before the attempt fails
        assertEquals(List.of(1, 2, 1, 2, 3, 4), originalProbe.turns(runId));
        for (var turn : requests.subList(4, 6)) {
            assertEquals("retry_continuation", turn.sessionLookup());
            assertEquals(AcpSessionOperation.LOAD_SESSION, turn.sessionOperation());
            assertTrue(turn.clarificationTurn().reply().contains("clarification/spec.md"));
        }
        assertEquals(2, executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "work").size());
    }

    @Test
    void missingOutputIsRegeneratedInTheSameSessionWithoutANewAttempt() throws Exception {
        var flow = createPublishedFlow("clarification-regenerate",
                flowYaml("clarification-regenerate", "result.txt", "done").replace("enabled: true", "enabled: false"),
                "work");
        List<AcpRuntimePort.NodeTurnRequest> turns = new CopyOnWriteArrayList<>();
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
        assertEquals(AcpSessionOperation.NEW_SESSION, turns.get(0).sessionOperation());
        assertEquals(AcpSessionOperation.LOAD_SESSION, turns.get(1).sessionOperation());
        assertEquals(turns.get(0).execution().getId(), turns.get(1).execution().getId());
        assertEquals(2, turns.get(1).clarificationTurn().turnNo());
        assertTrue(turns.get(1).clarificationTurn().reply().contains("result.txt"));
        var work = executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "work").getFirst();
        assertEquals(NodeExecutionStatus.SUCCEEDED, work.getStatus());
        // The summary of the first turn is kept: the regeneration turn does not repeat it
        assertEquals("on_done", objectMapper.readTree(work.getStepSummaryJson()).path("route").asText());
    }

    @Test
    void invalidStepSummaryIsFixedByContinuationInTheSameSession() throws Exception {
        var flow = createPublishedFlow("summary-continuation",
                flowYaml("summary-continuation", "result.txt", "done").replace("enabled: true", "enabled: false"),
                "work");
        List<AcpRuntimePort.NodeTurnRequest> turns = new CopyOnWriteArrayList<>();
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
        assertEquals(AcpSessionOperation.LOAD_SESSION, turns.get(1).sessionOperation());
        assertTrue(turns.get(1).clarificationTurn().reply().contains("$.actions"));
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
    void unexpectedAuditFailureAfterClaimFailsTheRunAndKeepsTheAnswer() throws Exception {
        UUID runId = startWithOptionalClarification("clarification-audit-failure");
        var gate = openGate(runId);
        UUID executionId = gate.getNodeExecutionId();
        doThrow(new DataAccessResourceFailureException("Test audit write failure"))
                .when(auditWrites).appendAudit(eq(runId), eq(executionId), isNull(), eq("agent_invocation_started"),
                        eq(ActorType.SYSTEM), eq("runtime"), any());

        answerAndDispatch(runId, gate);

        var failed = runRepository.findById(runId).orElseThrow();
        assertEquals(RunStatus.FAILED, failed.getStatus());
        assertEquals("CLARIFICATION_CONTINUATION_FAILED", failed.getErrorCode());
        assertNull(failed.getQueuedGateId());
        var attempt = executions.findById(executionId).orElseThrow();
        assertEquals(NodeExecutionStatus.FAILED, attempt.getStatus());
        assertEquals(failed.getErrorCode(), attempt.getErrorCode());
        var events = auditEventRepository.findByRunIdOrderBySequenceNoAsc(runId).stream()
                .filter(event -> event.getEventType().equals(AuditEvent.RUN_FAILED)).toList();
        assertEquals(1, events.size());
        assertEquals(executionId, events.getFirst().getNodeExecutionId());
        assertEquals(gate.getId(), events.getFirst().getGateId());
        assertEquals(GateStatus.SUBMITTED, clarifications.read(gate.getId(), actor).gate().getStatus());
        assertEquals("keep", clarifications.read(gate.getId(), actor).filledForm().at("/fields/0/value").asText());
        assertEquals(List.of(1), originalProbe.turns(runId));
        verify(acpProcesses).stop(runId, "clarification continuation failed");
        verify(acpProcesses).releaseRunSlot(runId);
    }

    @Test
    void cancellationTakesPrecedenceOverAnUnexpectedContinuationFailure() throws Exception {
        UUID runId = startWithOptionalClarification("clarification-cancelled");
        var gate = openGate(runId);
        doAnswer(invocation -> {
            runtime.cancelRun(runId, actor);
            throw new DataAccessResourceFailureException("Test audit write failure");
        }).when(auditWrites).appendAudit(eq(runId), eq(gate.getNodeExecutionId()), isNull(), eq("agent_invocation_started"),
                eq(ActorType.SYSTEM), eq("runtime"), any());

        answerAndDispatch(runId, gate);

        assertEquals(RunStatus.CANCELLED, runRepository.findById(runId).orElseThrow().getStatus());
        assertEquals(NodeExecutionStatus.CANCELLED, executions.findById(gate.getNodeExecutionId()).orElseThrow().getStatus());
        assertFalse(auditEventRepository.existsByRunIdAndEventType(runId, AuditEvent.RUN_FAILED));
        verify(acpProcesses).stop(runId, "run cancelled");
        verify(acpProcesses, never()).stop(runId, "clarification continuation failed");
        verify(acpProcesses).releaseRunSlot(runId);
    }

    @Test
    void unexpectedTransitionFailurePreservesTheSuccessfulAttempt() throws Exception {
        UUID runId = startWithOptionalClarification("clarification-transition-failure");
        var gate = openGate(runId);
        doThrow(new DataAccessResourceFailureException("Test transition failure"))
                .when(runState).applyTransition(eq(runId), eq(gate.getNodeExecutionId()), isNull(),
                        eq("done"), eq("on_done"), isNull());

        answerAndDispatch(runId, gate);

        var failed = runRepository.findById(runId).orElseThrow();
        assertEquals(RunStatus.FAILED, failed.getStatus());
        assertEquals("CLARIFICATION_CONTINUATION_FAILED", failed.getErrorCode());
        assertEquals(NodeExecutionStatus.SUCCEEDED, executions.findById(gate.getNodeExecutionId()).orElseThrow().getStatus());
        assertEquals(List.of(1, 2), originalProbe.turns(runId));
        verify(acpProcesses).releaseRunSlot(runId);
    }

    @Test
    void nextNodeStartFailureAfterClarificationFailsTheRunAndPreservesTheAnswer() throws Exception {
        UUID runId = startWithOptionalClarification("clarification-next-node-failure");
        var gate = openGate(runId);
        doThrow(new DataAccessResourceFailureException("Test next-node creation failure"))
                .when(nodeWrites).createNodeExecution(runId, "done", "terminal", 1);

        answerAndDispatch(runId, gate);

        var failed = runRepository.findById(runId).orElseThrow();
        assertEquals(RunStatus.FAILED, failed.getStatus());
        assertEquals("NODE_EXECUTION_START_FAILED", failed.getErrorCode());
        assertEquals("done", failed.getCurrentNodeId());
        assertNull(failed.getQueuedGateId());
        assertEquals(NodeExecutionStatus.SUCCEEDED, executions.findById(gate.getNodeExecutionId()).orElseThrow().getStatus());
        assertTrue(executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "done").isEmpty());
        var events = auditEventRepository.findByRunIdOrderBySequenceNoAsc(runId).stream()
                .filter(event -> event.getEventType().equals(AuditEvent.RUN_FAILED)).toList();
        assertEquals(1, events.size());
        assertEquals("done", objectMapper.readTree(events.getFirst().getPayloadJson()).path("node_id").asText());
        assertNull(events.getFirst().getNodeExecutionId());
        var answer = clarifications.read(gate.getId(), actor);
        assertEquals(GateStatus.SUBMITTED, answer.gate().getStatus());
        assertEquals("keep", answer.filledForm().at("/fields/0/value").asText());
        assertEquals(List.of(1, 2), originalProbe.turns(runId));
        verify(acpProcesses).stop(runId, "node execution start failed");
        verify(acpProcesses).releaseRunSlot(runId);
    }

    @Test
    void cancellationAfterTransitionTakesPrecedenceOverNextNodeStartFailure() throws Exception {
        UUID runId = startWithOptionalClarification("clarification-next-node-cancelled");
        var gate = openGate(runId);
        doAnswer(invocation -> {
            runtime.cancelRun(runId, actor);
            throw new DataAccessResourceFailureException("Test next-node creation failure");
        }).when(nodeWrites).createNodeExecution(runId, "done", "terminal", 1);

        answerAndDispatch(runId, gate);

        assertEquals(RunStatus.CANCELLED, runRepository.findById(runId).orElseThrow().getStatus());
        assertEquals(NodeExecutionStatus.SUCCEEDED, executions.findById(gate.getNodeExecutionId()).orElseThrow().getStatus());
        assertFalse(auditEventRepository.existsByRunIdAndEventType(runId, AuditEvent.RUN_FAILED));
        verify(acpProcesses, never()).stop(runId, "node execution start failed");
        verify(acpProcesses).releaseRunSlot(runId);
    }

    @Test
    void manualResumeDoesNotStartASecondWorkerDuringClarification() throws Exception {
        UUID runId = startWithOptionalClarification("clarification-active-worker");
        var gate = openGate(runId);
        doAnswer(invocation -> {
            assertEquals(RunStatus.RUNNING, runtime.resumeRun(runId).getStatus());
            return invocation.callRealMethod();
        }).when(auditWrites).appendAudit(eq(runId), eq(gate.getNodeExecutionId()), isNull(), eq("agent_invocation_started"),
                eq(ActorType.SYSTEM), eq("runtime"), any());

        answerAndDispatch(runId, gate);

        assertEquals(RunStatus.COMPLETED, runRepository.findById(runId).orElseThrow().getStatus());
        assertEquals(1, executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "work").size());
        assertEquals(List.of(1, 2), originalProbe.turns(runId));
    }

    @Test
    void staleContinuationFailureCannotFinishTheRun() throws Exception {
        UUID runId = startWithOptionalClarification("clarification-stale-failure");
        var gate = openGate(runId);
        clarifications.answer(gate.getId(), gate.getResourceVersion(), UUID.randomUUID(),
                objectMapper.readTree("{\"answer\":\"keep\"}"), actor);
        long epoch = runRepository.findById(runId).orElseThrow().getDebugContinuationEpoch();
        assertTrue(clarifications.claim(runId, gate.getId(), epoch).isPresent());

        assertFalse(runState.failClaimedClarification(runId, gate.getNodeExecutionId(), gate.getId(), epoch + 1));
        assertFalse(runState.failClaimedClarification(runId, UUID.randomUUID(), gate.getId(), epoch));
        assertFalse(runState.failNodeStart(runId, "work", epoch + 1));
        assertFalse(runState.failNodeStart(runId, "done", epoch));
        assertEquals(RunStatus.RUNNING, runRepository.findById(runId).orElseThrow().getStatus());
        assertEquals(NodeExecutionStatus.RUNNING, executions.findById(gate.getNodeExecutionId()).orElseThrow().getStatus());
        assertFalse(auditEventRepository.existsByRunIdAndEventType(runId, AuditEvent.RUN_FAILED));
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
        assertEquals(GateStatus.AWAITING_INPUT, question.gate().getStatus());
        assertEquals(gate.getResourceVersion(), question.gate().getResourceVersion());
        assertTrue(question.canAnswer());
        assertFalse(auditEventRepository.existsByRunIdAndEventType(runId, AuditEvent.GATE_INPUT_SUBMITTED));

        answers.put("answer", "keep");
        mockMvc.perform(post("/api/gates/{gateId}/answer-clarification", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(body.toString()))
                .andExpect(status().isOk());
        assertQueued(runRepository, runId, gate.getId());
        assertTrue(runtime.tryDispatchQueuedRunStep(runId));
        assertEquals(RunStatus.COMPLETED, runRepository.findById(runId).orElseThrow().getStatus());
        assertEquals(List.of(1, 2), originalProbe.turns(runId));
    }

    @Test
    void previouslyAcceptedBlankAnswerLeavesTheQueueWithoutCallingAcp() throws Exception {
        UUID runId = startWithOptionalClarification("clarification-legacy-blank");
        var gate = openGate(runId);
        UUID requestId = UUID.randomUUID();
        var decision = clarifications.answer(gate.getId(), gate.getResourceVersion(), requestId,
                objectMapper.readTree("{\"answer\":\"keep\"}"), actor);
        var submitted = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        var payload = (ObjectNode) objectMapper.readTree(submitted.getPayloadJson());
        var legacyAnswers = payload.putObject("answers").putNull("answer");
        ((ObjectNode) payload.at("/filled_form/fields/0")).putNull("value");
        submitted.setPayloadJson(payload.toString());
        gateInstanceRepository.save(submitted);

        assertEquals(decision, clarifications.answer(gate.getId(), gate.getResourceVersion(), requestId, legacyAnswers, actor));
        assertTrue(runtime.tryDispatchQueuedRunStep(runId));

        var failed = runRepository.findById(runId).orElseThrow();
        assertEquals(RunStatus.FAILED, failed.getStatus());
        assertNull(failed.getQueuedGateId());
        var attempt = executions.findById(gate.getNodeExecutionId()).orElseThrow();
        assertEquals(NodeExecutionStatus.FAILED, attempt.getStatus());
        assertEquals("AI_CLARIFICATION_INVALID", attempt.getErrorCode());
        assertEquals(List.of(1), originalProbe.turns(runId));
        assertTrue(Files.exists(attemptPath(runId, 1).resolve("step-summary.json")));
        assertEquals(GateStatus.SUBMITTED, clarifications.read(gate.getId(), actor).gate().getStatus());
    }

    private UUID startWithOptionalClarification(String flowId) throws Exception {
        var flow = createPublishedFlow(flowId, flowYaml(flowId, "result.txt", "done"), "work");
        originalProbe.script = (request, summary) -> {
            var turn = request.clarificationTurn();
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

    private UUID start(String flow, RunStatus expectedStatus) {
        var run = runtime.createRun(new CreateRunCommand(project.getId(), "main", flow,
                "Restart clarification", "run_console", "isolated_attempt_sessions", "local", "require_all_gates",
                null, Map.of(), List.of(), true, null, null, List.of("main"), Map.of(), "main", Map.of(),
                null, false, List.of(), List.of(), Map.of(), null), actor);
        runtime.startRun(run.getId());
        var started = runRepository.findById(run.getId()).orElseThrow();
        assertEquals(expectedStatus, started.getStatus(), () -> executions
                .findByRunIdOrderByStartedAtAsc(run.getId()).stream()
                .map(execution -> execution.getErrorCode() + ": " + execution.getErrorMessage()).toList().toString());
        return run.getId();
    }

    private void answerAndDispatch(UUID runId, GateInstanceEntity gate) throws Exception {
        clarifications.answer(gate.getId(), gate.getResourceVersion(), UUID.randomUUID(),
                objectMapper.readTree("{\"answer\":\"keep\"}"), actor);
        assertTrue(runtime.tryDispatchQueuedRunStep(runId));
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

    private static void retryQueuedRuns(ApplicationContext context) {
        // Drive the registered retry after releasing capacity. The test executor runs the worker inline.
        var scheduler = context.getBean(AcpCapacityScheduler.class);
        var tasks = context.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks();
        var retries = tasks.stream().map(task -> task.getTask().getRunnable())
                .filter(task -> task instanceof ScheduledMethodRunnable method
                        && method.getTarget() == scheduler && method.getMethod().getName().equals("promoteOnTick"))
                .toList();
        assertEquals(1, retries.size(), "Expected exactly one scheduled AcpCapacityScheduler.promoteOnTick task");
        retries.getFirst().run();
    }

    private static org.springframework.context.ConfigurableApplicationContext restart() {
        return new SpringApplicationBuilder(HgdSdlcApplication.class, RuntimeIntegrationTestConfig.class,
                ClarificationTestConfig.class).profiles("test").run("--spring.datasource.url=" + DATABASE,
                "--server.port=0", "--spring.main.banner-mode=off");
    }

    @TestConfiguration
    static class ClarificationTestConfig {
        @Bean
        static ClarificationProbe clarificationProbe() {
            return new ClarificationProbe();
        }

        @Bean
        @Primary
        AcpProcessLifecyclePort controlledAcpCapacity(ClarificationProbe probe) {
            var capacity = mock(AcpProcessLifecyclePort.class);
            when(capacity.hasCapacity(any())).thenAnswer(call -> probe.capacity);
            when(capacity.reserveRunSlot(any())).thenAnswer(call -> probe.capacity);
            return capacity;
        }
    }

    static class ClarificationProbe implements BeanPostProcessor {
        volatile boolean capacity;
        volatile TurnScript script = ClarificationProbe::restartTurn;
        private final List<AcpRuntimePort.NodeTurnRequest> turns = new CopyOnWriteArrayList<>();

        List<Integer> turns(UUID runId) {
            return turns.stream().filter(turn -> turn.run().getId().equals(runId))
                    .map(turn -> turn.clarificationTurn().turnNo()).toList();
        }

        @Override
        public Object postProcessAfterInitialization(Object bean, String name) {
            if (!name.equals("stubAcpRuntimePort")) {
                return bean;
            }
            var acp = spy((AcpRuntimePort) bean);
            doAnswer(call -> {
                AcpRuntimePort.NodeTurnRequest request = call.getArgument(0);
                var attempt = request.runWorkspaceRoot().resolve(".hgsdlc/nodes/work/attempt-" + request.execution().getAttemptNo());
                var summary = attempt.resolve("step-summary.json");
                if (!"retry_continuation".equals(request.sessionLookup())) {
                    assertFalse(Files.exists(summary), "Every ACP turn must start with a clean step summary");
                }
                var turn = request.clarificationTurn();
                if (turn != null) {
                    turn.onSessionReady().accept(SESSION_ID);
                }
                String text = script.execute(request, summary);
                turns.add(request);
                return new AcpTurnResult(SESSION_ID, null, "end_turn", text);
            }).when(acp).executeNodeTurn(any());
            return acp;
        }

        private static String restartTurn(AcpRuntimePort.NodeTurnRequest request, Path summary) throws IOException {
            var turn = request.clarificationTurn();
            assertNotNull(turn);
            if (turn.turnNo() > 1) {
                assertEquals(AcpSessionOperation.LOAD_SESSION, request.sessionOperation());
                assertEquals(SESSION_ID, request.sessionId());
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
        String execute(AcpRuntimePort.NodeTurnRequest request, Path summary) throws IOException;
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
