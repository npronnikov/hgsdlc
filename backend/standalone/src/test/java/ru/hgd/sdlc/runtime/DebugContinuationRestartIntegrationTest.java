package ru.hgd.sdlc.runtime;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import ru.hgd.sdlc.application.execution.acp.AcpSessionOperation;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.port.out.DebugContinuationRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.DebugContinuationService;
import ru.hgd.sdlc.application.execution.service.RuntimeCommandService;
import ru.hgd.sdlc.application.execution.support.DebugWorkerEpochService;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
class DebugContinuationRestartIntegrationTest extends RuntimeIntegrationTestBase {
    private static final String DATABASE = "jdbc:h2:mem:debug_restart_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;MODE=PostgreSQL";

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> DATABASE);
    }

    @Autowired RuntimeCommandService runtime;
    @Autowired DebugContinuationService continuations;
    @Autowired DebugContinuationRepository operations;
    @Autowired ExecutionNodeExecutionRepository executions;
    @Autowired DebugWorkerEpochService workers;
    @Autowired RunWorkspacePaths paths;
    @SpyBean RevisitWorkspaceService workspace;
    @MockBean RuntimeIntegrationTestConfig.ControllableTaskExecutor taskExecutor;

    @ParameterizedTest
    @ValueSource(strings = {"shared_run_session", "isolated_attempt_sessions"})
    void freshRuntimeRecoversAcceptedButUnstartedContinuationAndRunsExactlyOneNewSession(String sessionMode) throws Exception {
        resetRuntimeData();
        var remote = initGitRemoteRepoOnce();
        configureRuntime(tempDir.resolve("workspace"), remote.toUri().toString());
        var project = createProject(remote.toUri().toString());
        var draft = createDraftFlow("restart-debug", flowYaml(), "work");
        draft.setPublicationStatus(PublicationStatus.DRAFT);
        draft = flowVersionRepository.save(draft);
        var admin = userRepository.findByUsername("admin").orElseThrow();
        doAnswer(call -> { ((Runnable) call.getArgument(0)).run(); return null; }).when(taskExecutor).execute(any());
        var created = runtime.createRun(new CreateRunCommand(project.getId(), "main", draft.getCanonicalName(),
                "Restart continuation", "flow_debugger", sessionMode, "local", "require_all_gates", null,
                Map.of(), List.of(), true, null, null, List.of("main"), Map.of(), "main", Map.of(),
                null, false, List.of(), List.of(), Map.of(), draft.getResourceVersion()), admin);
        UUID runId = created.getId();
        runtime.startRun(runId);
        var failed = runRepository.findById(runId).orElseThrow();
        assertEquals(RunStatus.FAILED, failed.getStatus(), failed.getErrorMessage());
        var anchor = executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "work").getFirst();
        assertNotNull(anchor.getPreAttemptSha());
        var repository = paths.resolveProjectRoot(failed);
        var readme = repository.resolve("README.md");
        String original = Files.readString(readme);
        Files.writeString(readme, "uncommitted change after checkpoint");
        failed.setRunSessionId("old-session-must-not-be-resumed");
        runRepository.save(failed);
        anchor.setAgentSessionId("old-session-must-not-be-resumed");
        executions.save(anchor);
        draft.setFlowYaml(draft.getFlowYaml().replace("[[FAIL]]", "continue successfully"));
        draft = flowVersionRepository.save(draft);

        List<Runnable> lostQueue = new ArrayList<>();
        doAnswer(call -> { lostQueue.add(call.getArgument(0)); return null; }).when(taskExecutor).execute(any());
        var operation = continuations.continueRun(runId, "restart-key", anchor.getId(), draft.getResourceVersion(),
                runRepository.findById(runId).orElseThrow().getResourceVersion(), admin);
        assertEquals(DebugContinuationStatus.COMMITTED, operation.getStatus());
        assertEquals(1, lostQueue.size());
        assertFalse(workers.isQuiescent(runId));
        assertEquals(original, Files.readString(readme));
        verify(workspace).restoreCheckpoint(any(), any());

        // Start a genuinely fresh application against the persisted DB/workspaces. The old executor
        // remains inert: its accepted queue is lost, just as when the first process terminates.
        lostQueue.clear();
        try (var restarted = new SpringApplicationBuilder(HgdSdlcApplication.class,
                RuntimeIntegrationTestConfig.class, RestartProbeConfig.class).profiles("test")
                .run("--spring.datasource.url=" + DATABASE, "--server.port=0", "--spring.main.banner-mode=off")) {
            var newWorkers = restarted.getBean(DebugWorkerEpochService.class);
            assertNotSame(workers, newWorkers);
            assertTrue(newWorkers.isQuiescent(runId));
            var newOperations = restarted.getBean(DebugContinuationRepository.class);
            var recovered = newOperations.findByIdAndRunId(operation.getId(), runId).orElseThrow();
            assertEquals(DebugContinuationStatus.NEEDS_DISPATCH, recovered.getStatus());
            assertEquals("DISPATCH_RETRY_REQUIRED", recovered.getFailureCode());
            var newRuns = restarted.getBean(ExecutionRunRepository.class);
            assertEquals(RunStatus.RUNNING, newRuns.findById(runId).orElseThrow().getStatus());

            var resumed = restarted.getBean(DebugContinuationService.class);
            assertEquals(DebugContinuationStatus.COMMITTED, resumed.retryRestore(runId, operation.getId(), admin).getStatus());
            assertEquals(DebugContinuationStatus.COMMITTED, resumed.retryRestore(runId, operation.getId(), admin).getStatus());
            var nodeAttempts = restarted.getBean(ExecutionNodeExecutionRepository.class)
                    .findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "work");
            assertEquals(2, nodeAttempts.size());
            assertEquals(NodeExecutionStatus.SUCCEEDED, nodeAttempts.getFirst().getStatus());
            assertFalse(nodeAttempts.getLast().getCurrentLine());
            assertEquals(RunStatus.COMPLETED, newRuns.findById(runId).orElseThrow().getStatus());
            var probe = restarted.getBean(RestartProbe.class);
            var turn = ArgumentCaptor.forClass(AcpRuntimePort.NodeTurnRequest.class);
            verify(probe.acp).executeNodeTurn(turn.capture());
            assertEquals(AcpSessionOperation.NEW_SESSION, turn.getValue().sessionOperation());
            assertNull(turn.getValue().sessionId());
            assertTrue(turn.getValue().node().getInstruction().contains("continue successfully"));
            verify(probe.workspace, never()).restoreCheckpoint(any(), any());
        } finally {
            workers.complete(runId);
        }
    }

    @TestConfiguration
    static class RestartProbeConfig {
        @Bean
        static RestartProbe restartProbe() { return new RestartProbe(); }
    }

    static class RestartProbe implements BeanPostProcessor {
        AcpRuntimePort acp;
        RevisitWorkspaceService workspace;

        @Override
        public Object postProcessAfterInitialization(Object bean, String name) {
            if (name.equals("stubAcpRuntimePort")) {
                acp = spy((AcpRuntimePort) bean);
                return acp;
            }
            if (bean instanceof RevisitWorkspaceService service) {
                workspace = spy(service);
                return workspace;
            }
            return bean;
        }
    }

    private String flowYaml() {
        return """
                id: restart-debug
                version: "1.0"
                canonical_name: restart-debug@1.0
                title: Debug restart
                start_node_id: work
                failure_node_id: failed
                nodes:
                  - id: work
                    title: Work
                    type: ai
                    routing_type: static
                    execution_context: []
                    instruction: '[[FAIL]]'
                    skill_refs: []
                    produced_artifacts: []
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
