package ru.hgd.sdlc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.RunCreationTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;

@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles("test")
class PerAttemptCheckpointIntegrationTest {
    @Autowired ru.hgd.sdlc.application.project.port.out.ProjectRepository projects;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private RunCreationTxService creation;

    @Autowired
    private NodeExecutionTxService nodeExecutionTxService;

    @Autowired
    private ExecutionRunRepository runRepository;

    @Test
    void newRunsAndAttemptsUsePerAttemptModeWhileSqlInsertedLegacyRowsStayNull() {
        UUID legacyRunId = UUID.randomUUID();
        UUID legacyExecutionId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO runs (id, project_id, target_branch, flow_canonical_name,
                    flow_snapshot_json, status, current_node_id, feature_request,
                    created_by, created_at, work_branch, gate_mode, launch_source)
                VALUES (?, ?, 'main', 'legacy-flow', '{}', 'CREATED', 'step',
                    'legacy request', 'test', ?, 'main', 'REQUIRE_ALL_GATES', 'RUN_CONSOLE')
                """, legacyRunId, UUID.randomUUID(), Instant.now());
        jdbcTemplate.update("""
                INSERT INTO node_executions (id, run_id, node_id, node_kind,
                    attempt_no, status, started_at, pre_attempt_sha, checkpoint_ref)
                VALUES (?, ?, 'step', 'ai', 1, 'SUCCEEDED', ?, 'legacy-sha',
                    'refs/hgdlc/checkpoints/legacy/step/main/base')
                """, legacyExecutionId, legacyRunId, Instant.now());

        UUID newRunId = UUID.randomUUID();
        creation.createRun(
                newRunId, ru.hgd.sdlc.runtime.support.RunTestProjects.activeProject(projects), "main", "new-flow", "{}", null,
                RunLaunchSource.RUN_CONSOLE, AiSessionMode.ISOLATED_ATTEMPT_SESSIONS,
                null, RunPublishMode.LOCAL, "main", RunPublishStatus.PENDING,
                RunPublishStatus.PENDING, RunPublishStatus.PENDING, "step", "new request",
                null, null, "[]", null, "test", Instant.now(),
                RunGateMode.REQUIRE_ALL_GATES, false, null, null,
                null, null, null, Map.of(), null, null, null, null);
        UUID newExecutionId = nodeExecutionTxService.createNodeExecution(newRunId, "step", "ai", 1).getId();
        UUID legacyNewExecutionId = nodeExecutionTxService.createNodeExecution(legacyRunId, "step", "ai", 2).getId();

        assertNull(checkpointMode(legacyRunId));
        assertTrue(!runRepository.findById(legacyRunId).orElseThrow().usesPerAttemptCheckpoints());
        assertEquals("PER_ATTEMPT", checkpointMode(newRunId));
        assertNull(currentLine(legacyExecutionId));
        assertNull(currentLine(legacyNewExecutionId));
        assertEquals("refs/hgdlc/checkpoints/legacy/step/main/base", jdbcTemplate.queryForObject(
                "SELECT checkpoint_ref FROM node_executions WHERE id = ?", String.class, legacyExecutionId));
        assertTrue(currentLine(newExecutionId));
    }

    private String checkpointMode(UUID runId) {
        return jdbcTemplate.queryForObject("SELECT checkpoint_mode FROM runs WHERE id = ?", String.class, runId);
    }

    private Boolean currentLine(UUID executionId) {
        return jdbcTemplate.queryForObject("SELECT current_line FROM node_executions WHERE id = ?", Boolean.class, executionId);
    }
}
