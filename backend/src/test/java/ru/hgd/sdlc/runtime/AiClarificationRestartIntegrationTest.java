package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import ru.hgd.sdlc.application.execution.acp.AcpSessionOperation;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.port.in.ExecutionClarificationUseCase;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.AiClarificationGateService;
import ru.hgd.sdlc.application.execution.service.RuntimeCommandService;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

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
    @Autowired ClarificationProbe originalProbe;

    @Test
    void queuedAnswerRestartsInSameAttemptAndClaimedRunCrashes() throws Exception {
        resetRuntimeData();
        String remote = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), remote);
        var project = createProject(remote);
        var flow = createPublishedFlow("clarification-restart", flowYaml(), "work");
        var exactFlow = createPublishedFlow("clarification-exact",
                flowYaml().replace("clarification-restart", "clarification-exact")
                        .replace("enabled: true", "enabled: true, assignee: TEAM_MEMBER"), "work");
        var actor = userRepository.findByUsername("admin").orElseThrow();
        var qa = createTeamUser("clarification-qa", "qa", TeamRole.QA, project.getTeamId());
        var member = createTeamUser("clarification-member", "member", TeamRole.TEAM_MEMBER, project.getTeamId());
        var outsider = createTeamUser("clarification-outsider", "outsider", TeamRole.QA, createTeam("other").getId());
        originalProbe.capacity = true;
        UUID runId = start(project.getId(), flow.getCanonicalName(), actor);
        UUID claimedRunId = start(project.getId(), exactFlow.getCanonicalName(), actor);
        originalProbe.capacity = false;
        var attempt = executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "work").getFirst();
        assertNotNull(attempt.getCheckpointRef());
        var first = openGate(runId);
        assertTrue(clarifications.read(first.getId(), qa).canAnswer());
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
            awaitStatus(freshRuns, runId, RunStatus.WAITING_GATE);
            assertEquals(List.of(2), probe.turns(runId));
            var second = openGate(runId);
            secondGateId = second.getId();
            assertNotEquals(first.getId(), secondGateId);
            assertEquals(attempt.getId(), second.getNodeExecutionId());
            assertEquals(decision.decisionId(),
                    clarifications.answer(first.getId(), first.getResourceVersion(), key, answers, actor).decisionId());
            assertEquals(GateStatus.AWAITING_INPUT, openGate(runId).getStatus());
        }

        try (var restarted = restart()) {
            var probe = restarted.getBean(ClarificationProbe.class);
            var freshRuns = restarted.getBean(ExecutionRunRepository.class);
            var freshGates = restarted.getBean(ExecutionClarificationUseCase.class);
            var second = freshGates.read(secondGateId, actor);
            assertTrue(second.canAnswer());
            freshGates.answer(secondGateId, second.gate().getResourceVersion(), UUID.randomUUID(),
                    objectMapper.readTree("{\"answer\":\"owner\"}"), actor);
            assertQueued(freshRuns, runId, secondGateId);
            probe.capacity = true;
            awaitStatus(freshRuns, runId, RunStatus.COMPLETED);
            var terminal = freshRuns.findById(runId).orElseThrow();
            var attempts = executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "work");
            assertEquals(1, attempts.size());
            var completed = attempts.getFirst();
            assertEquals(attempt.getId(), completed.getId());
            assertEquals(attempt.getCheckpointRef(), completed.getCheckpointRef());
            assertEquals(SESSION_ID, completed.getAgentSessionId());
            assertEquals(NodeExecutionStatus.SUCCEEDED, completed.getStatus());
            assertEquals(List.of(3), probe.turns(runId));
            assertEquals(1, executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "done").size());
            assertNull(terminal.getQueuedGateId());
            assertNull(terminal.getQueuedAt());
            assertNull(terminal.getQueuedReason());
            assertEquals("keep owner", Files.readString(java.nio.file.Path.of(terminal.getWorkspaceRoot(),
                    ".hgsdlc", "nodes", "work", "attempt-1", "result.txt")));
            assertEquals("keep", freshGates.read(first.getId(), actor).filledForm().at("/fields/0/value").asText());
            assertEquals("owner", freshGates.read(secondGateId, actor).filledForm().at("/fields/0/value").asText());
            assertTrue(freshGates.read(first.getId(), actor).originalForm().at("/fields/0/value").isNull());
        }
    }

    private UUID start(UUID projectId, String flow, User actor) {
        var run = runtime.createRun(new CreateRunCommand(projectId, "main", flow,
                "Restart clarification", "run_console", "isolated_attempt_sessions", "local", "require_all_gates",
                null, Map.of(), List.of(), true, null, null, List.of("main"), Map.of(), "main", Map.of(),
                null, false, List.of(), List.of(), Map.of(), null), actor);
        runtime.startRun(run.getId());
        var started = runRepository.findById(run.getId()).orElseThrow();
        assertEquals(RunStatus.WAITING_GATE, started.getStatus(), () -> executions
                .findByRunIdOrderByStartedAtAsc(run.getId()).stream()
                .map(execution -> execution.getErrorCode() + ": " + execution.getErrorMessage()).toList().toString());
        return run.getId();
    }

    private ru.hgd.sdlc.domain.execution.GateInstanceEntity openGate(UUID runId) {
        return gateInstanceRepository.findFirstByRunIdAndStatusInOrderByOpenedAtDesc(runId, List.of(GateStatus.AWAITING_INPUT))
                .orElseThrow();
    }

    private static void assertQueued(ExecutionRunRepository runs, UUID runId, UUID gateId) {
        var run = runs.findById(runId).orElseThrow();
        assertEquals(RunStatus.QUEUED, run.getStatus(), run.getErrorMessage());
        assertEquals(gateId, run.getQueuedGateId());
    }

    private static void awaitStatus(ExecutionRunRepository runs, UUID runId, RunStatus status) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (System.nanoTime() < deadline && runs.findById(runId).orElseThrow().getStatus() != status) {
            Thread.sleep(50);
        }
        var run = runs.findById(runId).orElseThrow();
        assertEquals(status, run.getStatus(), run.getErrorMessage());
    }

    private static org.springframework.context.ConfigurableApplicationContext restart() {
        return new SpringApplicationBuilder(HgdSdlcApplication.class, RuntimeIntegrationTestConfig.class,
                ClarificationTestConfig.class).profiles("test").run("--spring.datasource.url=" + DATABASE,
                "--server.port=0", "--spring.main.banner-mode=off",
                "--runtime.queued-run-initial-delay-ms=100", "--runtime.queued-run-retry-ms=100");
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
                var turn = request.clarificationTurn();
                assertNotNull(turn);
                var attempt = request.runWorkspaceRoot().resolve(".hgsdlc/nodes/work/attempt-1");
                var summary = attempt.resolve("step-summary.json");
                var form = attempt.resolve("clarification/questions.form.json");
                assertFalse(Files.exists(summary));
                assertFalse(Files.exists(form));
                if (turn.turnNo() > 1) {
                    assertEquals(AcpSessionOperation.LOAD_SESSION, request.sessionOperation());
                    assertEquals(SESSION_ID, request.sessionId());
                    assertEquals(turn.turnNo() == 2 ? "keep" : "owner", turn.reply());
                }
                turn.onSessionReady().accept(SESSION_ID);
                if (turn.turnNo() < 3) {
                    String question = turn.turnNo() == 1 ? "What to do with the duplicate?" : "Who receives notification?";
                    Files.writeString(form, """
                            {"kind":"human-form","version":"1","title":"Question","fields":[
                              {"id":"answer","type":"text","label":"%s","required":true,"value":null}
                            ]}
                            """.formatted(question));
                    Files.writeString(summary, """
                            {"step_id":"work","attempt":1,"status":"needs_input",
                             "actions":["Checked the request"],"clarification":{"form_path":"clarification/questions.form.json"}}
                            """);
                    if (turn.turnNo() == 2) {
                        Files.writeString(attempt.resolve("result.txt"), turn.reply());
                    }
                } else {
                    Files.writeString(attempt.resolve("result.txt"), " " + turn.reply(), java.nio.file.StandardOpenOption.APPEND);
                    Files.writeString(summary, """
                            {"step_id":"work","attempt":1,"status":"done","actions":["Recorded both answers"]}
                            """);
                }
                turns.add(request);
                return new AcpTurnResult(SESSION_ID, null, "end_turn", "work recorded");
            }).when(acp).executeNodeTurn(any());
            return acp;
        }
    }

    private static String flowYaml() {
        return """
                id: clarification-restart
                version: "1.0"
                canonical_name: clarification-restart@1.0
                title: Clarification restart
                start_node_id: work
                failure_node_id: failed
                nodes:
                  - id: work
                    title: Work
                    type: ai
                    routing_type: static
                    clarification: {enabled: true}
                    execution_context: []
                    instruction: Record the answers
                    skill_refs: []
                    produced_artifacts:
                      - {scope: run, path: result.txt, required: true}
                    expected_mutations: []
                    on_success: {transition: done}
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
                """;
    }
}
