package ru.hgd.sdlc.adapters.persistence.execution;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Nested;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.execution.event.RunProjectionFilter;
import ru.hgd.sdlc.application.execution.event.RunProjection;
import ru.hgd.sdlc.domain.execution.RunStatus;

import javax.sql.DataSource;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class RunEventProjectionQueryTest {
    @Test
    void compactProjectionOnH2() {
        verify(new DriverManagerDataSource("jdbc:h2:mem:run-events-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", ""));
    }

    @Testcontainers(disabledWithoutDocker = true)
    @Nested

    class PostgreSql {
        @Test
        void compactProjectionOnPostgres() {
            try (var postgres = new PostgreSQLContainer<>("postgres:16-alpine")) {
                postgres.start();
                verify(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
            }
        }
    }

    private static void verify(DataSource dataSource) {
        var jdbc = new JdbcTemplate(dataSource);
        createSchema(jdbc);
        UUID team = UUID.randomUUID();
        UUID otherTeam = UUID.randomUUID();
        UUID project = UUID.randomUUID();
        UUID otherProject = UUID.randomUUID();
        UUID first = UUID.randomUUID();
        UUID newer = UUID.randomUUID();
        UUID hidden = UUID.randomUUID();
        jdbc.update("INSERT INTO projects VALUES (?, ?, ?), (?, ?, ?)", project, team, "Project 100%", otherProject, otherTeam, "Other");
        insertRun(jdbc, first, project, "WAITING_GATE", "2026-01-01 09:00:00");
        insertRun(jdbc, newer, project, "RUNNING", "2026-01-01 10:00:00");
        insertRun(jdbc, hidden, otherProject, "RUNNING", "2026-01-01 11:00:00");
        jdbc.update("INSERT INTO run_read_revisions(run_id, project_id, revision, read_state_json) VALUES (?, ?, ?, ?)",
                first, project, 17, """
                        {"schemaVersion":1,"trackedRevision":17,
                        "revisions":{"gate":15,"audit":17,"externalGate":5,"outboundHooks":6,"pullRequests":3}}
                        """);
        jdbc.update("INSERT INTO run_read_revisions(run_id, project_id, revision) VALUES (?, ?, ?)", hidden, otherProject, 8);
        UUID gate = UUID.randomUUID();
        UUID attempt = UUID.randomUUID();
        jdbc.update("INSERT INTO gate_instances VALUES (?, ?, ?, 'gate', 'HUMAN_APPROVAL', 'APPROVED', 'DEV', TIMESTAMP '2026-01-01 08:00:00', NULL, 1)",
                UUID.randomUUID(), first, attempt);
        jdbc.update("INSERT INTO gate_instances VALUES (?, ?, ?, 'gate', 'HUMAN_APPROVAL', 'AWAITING_ASSIGNEE_DECISION', 'DEV', TIMESTAMP '2026-01-01 09:00:00', NULL, 3)",
                gate, first, attempt);
        jdbc.update("INSERT INTO node_executions VALUES (?, ?, 'gate', 'human_approval', 1, TRUE, 'WAITING_GATE', TIMESTAMP '2026-01-01 08:55:00', NULL, NULL, NULL, NULL, 4)", attempt, first);
        jdbc.update("UPDATE runs SET error_code=? WHERE id=?", "password='fake detail'", first);
        jdbc.update("UPDATE node_executions SET error_code=? WHERE id=?", "token=fake", attempt);
        jdbc.update("INSERT INTO audit_events VALUES (?, ?)", UUID.randomUUID(), first);
        jdbc.update("INSERT INTO run_repositories VALUES (?, 'main', 'PENDING', 'PENDING', 'PENDING', NULL, NULL, 1, 0)", first);
        var query = new RunEventProjectionQueryImpl(new NamedParameterJdbcTemplate(dataSource));
        var detail = new RunProjectionFilter(Set.of(first, hidden), Set.of(), null, Set.of(), null, null, null, 0, 20);
        var snapshot = query.snapshot(detail, team);
        assertEquals(1, snapshot.runs().size());
        var run = snapshot.runs().getFirst().projection();
        assertEquals(first, run.runId());
        assertEquals(17, run.revision());
        assertEquals(new RunProjection.SectionRevisions(1, 15, 17, 5, 6, 3), run.sectionRevisions());
        assertEquals(1L, run.auditCount());
        assertEquals(gate, run.currentGate().gateId());
        assertEquals(3, run.currentGate().resourceVersion());
        assertEquals(attempt, run.attempts().getFirst().nodeExecutionId());
        assertEquals("[REDACTED:password]", run.errorCode());
        assertEquals("[REDACTED:password]", run.attempts().getFirst().errorCode());
        assertEquals("main", run.repositories().getFirst().alias());
        assertNull(snapshot.counts());
        assertEquals(200, run.featureRequestPreview().length());

        var list = new RunProjectionFilter(Set.of(), Set.of(project, otherProject), null, Set.of(), "100%", false, null, 0, 1);
        var page = query.snapshot(list, team);
        assertEquals(2, page.counts().total());
        assertEquals(1L, page.counts().byStatus().get("RUNNING"));
        assertEquals(newer, page.runs().getFirst().projection().runId());
        assertNull(page.runs().getFirst().projection().attempts());
        assertEquals(0, page.runs().getFirst().projection().revision());
        assertNull(page.runs().getFirst().projection().sectionRevisions());
        var changed = query.changedRuns(List.of(first, newer, hidden), true);
        assertEquals(3, changed.size());
        assertEquals(new RunProjection.SectionRevisions(1, 8, 8, 8, 8, 8), changed.stream()
                .filter(row -> row.projection().runId().equals(hidden)).findFirst().orElseThrow().projection().sectionRevisions());
        jdbc.update("UPDATE run_read_revisions SET revision=18 WHERE run_id=?", first);
        var gap = query.changedRuns(List.of(first), true).getFirst().projection();
        assertEquals(18L, gap.revision());
        assertNull(gap.sectionRevisions());
        jdbc.update("UPDATE run_read_revisions SET read_state_json='broken' WHERE run_id=?", first);
        assertNull(query.changedRuns(List.of(first), true).getFirst().projection().sectionRevisions());
        assertEquals(3, query.snapshot(new RunProjectionFilter(Set.of(), Set.of(), null, Set.of(), null, null, null, 0, 20), null).counts().total());
        assertEquals(1, query.snapshot(new RunProjectionFilter(Set.of(), Set.of(), "alice", Set.of(RunStatus.WAITING_GATE),
                first.toString(), false, "flow@1", 0, 20), team).runs().size());
    }

    private static void insertRun(JdbcTemplate jdbc, UUID id, UUID project, String status, String timestamp) {
        jdbc.update("""
                INSERT INTO runs (id, project_id, status, current_node_id, created_at, created_by, flow_canonical_name,
                    launch_source, debug_mode, target_branch, work_branch, publish_mode, publish_status, worker_id,
                    resource_version, feature_request)
                VALUES (?, ?, ?, 'gate', CAST(? AS TIMESTAMP), 'alice', 'flow@1', 'RUN_CONSOLE', FALSE,
                    'main', 'work', 'LOCAL', 'PENDING', 'worker-1', 42, ?)
                """, id, project, status, timestamp, "x".repeat(500));
    }

    private static void createSchema(JdbcTemplate jdbc) {
        jdbc.execute("CREATE TABLE projects(id UUID PRIMARY KEY, team_id UUID, name VARCHAR(255))");
        jdbc.execute("""
                CREATE TABLE runs(id UUID PRIMARY KEY, project_id UUID, status VARCHAR(32), current_node_id VARCHAR(255),
                    queued_reason VARCHAR(64), queued_gate_id UUID, created_at TIMESTAMP, started_at TIMESTAMP,
                    finished_at TIMESTAMP, cleared_at TIMESTAMP, created_by VARCHAR(128), flow_canonical_name VARCHAR(255),
                    launch_source VARCHAR(32), debug_mode BOOLEAN, target_branch VARCHAR(255), work_branch VARCHAR(255),
                    publish_mode VARCHAR(32), publish_status VARCHAR(32), publish_error_step VARCHAR(64),
                    error_code VARCHAR(128), worker_id VARCHAR(160), resource_version BIGINT, feature_request TEXT)
                """);
        jdbc.execute("CREATE TABLE audit_events(id UUID PRIMARY KEY, run_id UUID)");
        jdbc.execute("CREATE TABLE run_read_revisions(run_id UUID PRIMARY KEY, project_id UUID, revision BIGINT, "
                + "read_state_json TEXT DEFAULT '{}' NOT NULL)");
        jdbc.execute("""
                CREATE TABLE gate_instances(id UUID PRIMARY KEY, run_id UUID, node_execution_id UUID, node_id VARCHAR(255),
                    gate_kind VARCHAR(64), status VARCHAR(64), assignee_role VARCHAR(64), opened_at TIMESTAMP,
                    closed_at TIMESTAMP, resource_version BIGINT)
                """);
        jdbc.execute("""
                CREATE TABLE node_executions(id UUID PRIMARY KEY, run_id UUID, node_id VARCHAR(255), node_kind VARCHAR(64),
                     attempt_no INT, current_line BOOLEAN, status VARCHAR(32), started_at TIMESTAMP, finished_at TIMESTAMP,
                     error_code VARCHAR(128), requested_model VARCHAR(255), effective_model VARCHAR(255), resource_version BIGINT)
                """);
        jdbc.execute("""
                CREATE TABLE run_repositories(run_id UUID, alias VARCHAR(64), publish_status VARCHAR(32), push_status VARCHAR(32),
                    pr_status VARCHAR(32), publish_commit_sha VARCHAR(64), pr_number INT, resource_version BIGINT, selection_order INT)
                """);
    }
}
