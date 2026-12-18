package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.time.Duration;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
@DirtiesContext
class PerAttemptCheckpointIntegrationTest extends RuntimeIntegrationTestBase {
    @Autowired ExecutionNodeExecutionRepository executions;

    @Test
    void newOwnedRunsAndAttemptsUsePerAttemptCheckpoints() throws Exception {
        resetRuntimeData();
        String remote = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), remote);
        var project = createProject(remote);
        var flow = createPublishedFlow("current-checkpoint", """
                id: current-checkpoint
                version: "1.0"
                canonical_name: current-checkpoint@1.0
                title: Current checkpoint
                status: published
                start_node_id: step
                failure_node_id: done
                nodes:
                  - id: step
                    title: AI attempt
                    type: ai
                    routing_type: static
                    instruction: Prepare result.
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success: {transition: done}
                  - id: done
                    title: Done
                    type: terminal
                    execution_context: []
                """, "step");
        UUID runId = createRunViaApi(loginAsAdmin(), project.getId(), flow.getCanonicalName(), "Create a checkpoint");
        wakeOwnedRun(runId);
        var completed = waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.COMPLETED);
        assertTrue(completed.usesPerAttemptCheckpoints());
        assertEquals("PER_ATTEMPT", jdbcTemplate.queryForObject(
                "SELECT checkpoint_mode FROM runs WHERE id = ?", String.class, runId));
        var attempt = executions.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "step").orElseThrow();
        assertEquals(1, attempt.getAttemptNo());
        assertEquals(NodeExecutionStatus.SUCCEEDED, attempt.getStatus());
        assertTrue(attempt.getCurrentLine());
        assertNotNull(attempt.getPreAttemptSha());
        assertTrue(attempt.getCheckpointRef().endsWith("/attempt-" + attempt.getId()), attempt.getCheckpointRef());
        assertTrue(jdbcTemplate.queryForObject("SELECT current_line FROM node_executions WHERE id = ?",
                Boolean.class, attempt.getId()));
    }
}
