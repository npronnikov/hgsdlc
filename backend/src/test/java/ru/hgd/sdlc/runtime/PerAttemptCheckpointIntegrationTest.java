package ru.hgd.sdlc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.DriverManager;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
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
    private RunStateTxService runStateTxService;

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
        runStateTxService.createRun(
                newRunId, ru.hgd.sdlc.runtime.support.RunTestProjects.activeProject(projects), "main", "new-flow", "{}", null,
                RunLaunchSource.RUN_CONSOLE, AiSessionMode.ISOLATED_ATTEMPT_SESSIONS,
                null, RunPublishMode.LOCAL, "main", RunPublishStatus.PENDING,
                RunPublishStatus.PENDING, RunPublishStatus.PENDING, "step", "new request",
                null, null, "[]", null, "test", Instant.now(),
                RunGateMode.REQUIRE_ALL_GATES, false, false, null, null,
                null, null, null, Map.of(), null);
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

    @Test
    void migrationLeavesPopulatedRunAndExecutionUnchanged() throws Exception {
        try (var connection = DriverManager.getConnection(
                "jdbc:h2:mem:checkpoint_upgrade_" + UUID.randomUUID() + ";MODE=PostgreSQL", "sa", "")) {
            UUID runId = UUID.randomUUID();
            UUID executionId = UUID.randomUUID();
            UUID artifactId = UUID.randomUUID();
            try (var statement = connection.createStatement()) {
                statement.execute("CREATE TABLE runs (id UUID PRIMARY KEY, status VARCHAR(32) NOT NULL)");
                statement.execute("CREATE TABLE node_executions (id UUID PRIMARY KEY, run_id UUID NOT NULL, node_id VARCHAR(255) NOT NULL, attempt_no INT NOT NULL, status VARCHAR(32) NOT NULL, pre_attempt_sha VARCHAR(255), checkpoint_ref VARCHAR(2048))");
                statement.execute("CREATE TABLE artifact_versions (id UUID PRIMARY KEY, run_id UUID NOT NULL, node_id VARCHAR(255) NOT NULL, artifact_key VARCHAR(255) NOT NULL, path VARCHAR(2048) NOT NULL, version_no INT NOT NULL)");
                statement.execute("ALTER TABLE artifact_versions ADD CONSTRAINT uq_artifact_versions_run_node_key UNIQUE (run_id, node_id, artifact_key)");
            }
            try (var insert = connection.prepareStatement("INSERT INTO runs (id, status) VALUES (?, 'SUCCEEDED')")) {
                insert.setObject(1, runId);
                insert.executeUpdate();
            }
            try (var insert = connection.prepareStatement("INSERT INTO node_executions (id, run_id, node_id, attempt_no, status, pre_attempt_sha, checkpoint_ref) VALUES (?, ?, 'step', 1, 'SUCCEEDED', 'legacy-sha', 'refs/hgdlc/checkpoints/legacy/base')")) {
                insert.setObject(1, executionId);
                insert.setObject(2, runId);
                insert.executeUpdate();
            }
            try (var insert = connection.prepareStatement("INSERT INTO artifact_versions (id, run_id, node_id, artifact_key, path, version_no) VALUES (?, ?, 'step', 'file', 'legacy.md', 7)")) {
                insert.setObject(1, artifactId);
                insert.setObject(2, runId);
                insert.executeUpdate();
            }

            var database = liquibase.database.DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new liquibase.database.jvm.JdbcConnection(connection));
            try (var resources = new liquibase.resource.ClassLoaderResourceAccessor()) {
                new liquibase.Liquibase("db/changelog/123-per-attempt-checkpoints.sql", resources, database)
                        .update(new liquibase.Contexts(), new liquibase.LabelExpression());
            }

            try (var statement = connection.createStatement();
                    var rows = statement.executeQuery("""
                            SELECT r.status, r.checkpoint_mode, n.status, n.current_line,
                                   n.pre_attempt_sha, n.checkpoint_ref
                            FROM runs r JOIN node_executions n ON n.run_id = r.id
                            """)) {
                assertTrue(rows.next());
                assertEquals("SUCCEEDED", rows.getString(1));
                assertNull(rows.getString(2));
                assertEquals("SUCCEEDED", rows.getString(3));
                assertNull(rows.getObject(4));
                assertEquals("legacy-sha", rows.getString(5));
                assertEquals("refs/hgdlc/checkpoints/legacy/base", rows.getString(6));
            }
            try (var statement = connection.createStatement();
                    var rows = statement.executeQuery("SELECT id, path, version_no, node_execution_id, identity_key FROM artifact_versions")) {
                assertTrue(rows.next());
                assertEquals(artifactId, rows.getObject(1));
                assertEquals("legacy.md", rows.getString(2));
                assertEquals(7, rows.getInt(3));
                assertNull(rows.getObject(4));
                assertEquals("legacy", rows.getString(5));
            }
        }
    }

    private String checkpointMode(UUID runId) {
        return jdbcTemplate.queryForObject("SELECT checkpoint_mode FROM runs WHERE id = ?", String.class, runId);
    }

    private Boolean currentLine(UUID executionId) {
        return jdbcTemplate.queryForObject("SELECT current_line FROM node_executions WHERE id = ?", Boolean.class, executionId);
    }
}
