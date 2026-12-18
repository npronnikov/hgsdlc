package ru.hgd.sdlc.runtime;

import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import liquibase.resource.CompositeResourceAccessor;
import liquibase.resource.DirectoryResourceAccessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers(disabledWithoutDocker = true)
class AiClarificationMigrationPostgresTest {
    private static final String MASTER = "db/changelog/db.changelog-master.yaml";
    private static final String BEFORE_CLUSTER = "db/changelog/db.changelog-before-cluster.yaml";
    private static final String CLARIFICATION_INCLUDE = "  - include:\n      file: db/changelog/136-ai-clarification.sql\n";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @TempDir
    Path tempDir;

    @Test
    void masterUpgradeMakesClarificationTurnsUniquePerAttempt() throws Exception {
        String before = "before-ai-clarification.yaml";
        try (var input = getClass().getClassLoader().getResourceAsStream(BEFORE_CLUSTER)) {
            assertThat(input).isNotNull();
            String master = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(master).contains(CLARIFICATION_INCLUDE);
            Files.writeString(tempDir.resolve(before), master.replace(CLARIFICATION_INCLUDE, ""));
        }

        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(dataSource);
        UUID runId = UUID.randomUUID();
        UUID gateExecution = UUID.randomUUID();
        UUID firstAiAttempt = UUID.randomUUID();
        UUID secondAiAttempt = UUID.randomUUID();
        try (var resources = new CompositeResourceAccessor(new DirectoryResourceAccessor(tempDir), new ClassLoaderResourceAccessor());
             var connection = dataSource.getConnection()) {
            var db = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            new Liquibase(before, resources, db).update(new Contexts());
            new Liquibase(MASTER, resources, db).update(new Contexts());
        }

        jdbc.update("""
                INSERT INTO run_workers(worker_id, incarnation_id, endpoint_uri, state, last_heartbeat_at,
                    capacity, workspace_root, execution_profile_key)
                VALUES ('clarification-owner', ?, 'http://worker.invalid', 'READY', now(), 1, '/fixture', 'fixture')
                """, UUID.randomUUID());
        jdbc.update("""
                INSERT INTO runs(id, project_id, target_branch, flow_canonical_name, flow_snapshot_json, status,
                    current_node_id, feature_request, created_by, created_at, work_branch, gate_mode,
                    launch_source, worker_id, checkpoint_mode)
                VALUES (?, ?, 'main', 'fixture@1', '{}', 'WAITING_GATE', 'review', 'test', 'test', now(),
                    'work', 'REQUIRE_ALL_GATES', 'RUN_CONSOLE', 'clarification-owner', 'PER_ATTEMPT')
                """, runId, UUID.randomUUID());
        insertExecution(jdbc, runId, gateExecution, "review", "human_input", 1);
        for (int i = 0; i < 2; i++) {
            jdbc.update("""
                    INSERT INTO gate_instances(id, run_id, node_execution_id, node_id, gate_kind, status, opened_at)
                    VALUES (?, ?, ?, 'review', 'HUMAN_INPUT', 'AWAITING_INPUT', now())
                    """, UUID.randomUUID(), runId, gateExecution);
        }
        assertThat(jdbc.queryForObject("SELECT status FROM runs WHERE id=? AND queued_gate_id IS NULL",
                String.class, runId)).isEqualTo("WAITING_GATE");
        assertThat(jdbc.queryForObject("""
                SELECT status FROM node_executions
                WHERE id=? AND clarification_state_json IS NULL AND clarification_active_millis IS NULL
                """, String.class, gateExecution)).isEqualTo("WAITING_GATE");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM gate_instances
                WHERE node_execution_id=? AND status='AWAITING_INPUT' AND clarification_turn IS NULL
                """, Integer.class, gateExecution)).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                SELECT is_nullable FROM information_schema.columns
                WHERE table_name='benchmark_run_cases' AND column_name='assistance_gate_id'
                """, String.class)).isEqualTo("YES");

        insertExecution(jdbc, runId, firstAiAttempt, "implement", "ai", 1);
        insertExecution(jdbc, runId, secondAiAttempt, "implement", "ai", 2);
        insertClarification(jdbc, runId, firstAiAttempt, 1);
        insertClarification(jdbc, runId, firstAiAttempt, 2);
        insertClarification(jdbc, runId, secondAiAttempt, 1);
        assertThatThrownBy(() -> insertClarification(jdbc, runId, firstAiAttempt, 1))
                .isInstanceOf(DuplicateKeyException.class)
                .hasMessageContaining("uq_gate_clarification_turn");
    }

    private void insertExecution(JdbcTemplate jdbc, UUID runId, UUID executionId, String nodeId, String kind, int attempt) {
        jdbc.update("""
                INSERT INTO node_executions(id, run_id, node_id, node_kind, attempt_no, status, started_at)
                VALUES (?, ?, ?, ?, ?, 'WAITING_GATE', now())
                """, executionId, runId, nodeId, kind, attempt);
    }

    private void insertClarification(JdbcTemplate jdbc, UUID runId, UUID executionId, int turn) {
        jdbc.update("""
                INSERT INTO gate_instances(id, run_id, node_execution_id, node_id, gate_kind, status, opened_at, clarification_turn)
                VALUES (?, ?, ?, 'implement', 'AI_CLARIFICATION', 'AWAITING_INPUT', now(), ?)
                """, UUID.randomUUID(), runId, executionId, turn);
    }
}
