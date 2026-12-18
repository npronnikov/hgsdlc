package ru.hgd.sdlc.adapters.persistence.analytics;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;

abstract class AnalyticsRunJdbcContracts {
    abstract DataSource database();

    @Test
    void readModelKeepsExistingRunFiltersTimingsInterventionsAndPercentiles() {
        var ds = database();
        var jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE projects(id UUID PRIMARY KEY,team_id UUID)");
        jdbc.execute("""
                CREATE TABLE runs(id UUID PRIMARY KEY,project_id UUID,created_by VARCHAR(128),flow_canonical_name VARCHAR(128),
                    status VARCHAR(32),started_at TIMESTAMP WITH TIME ZONE,finished_at TIMESTAMP WITH TIME ZONE,
                    token_usage_json TEXT,error_code VARCHAR(128),launch_source VARCHAR(32),schedule_id UUID,debug_mode BOOLEAN)
                """);
        jdbc.execute("""
                CREATE TABLE node_executions(run_id UUID,node_kind VARCHAR(32),token_usage_json TEXT,
                    started_at TIMESTAMP WITH TIME ZONE,finished_at TIMESTAMP WITH TIME ZONE,clarification_active_millis BIGINT)
                """);
        jdbc.execute("""
                CREATE TABLE gate_instances(run_id UUID,gate_kind VARCHAR(32),opened_at TIMESTAMP WITH TIME ZONE,
                    closed_at TIMESTAMP WITH TIME ZONE)
                """);
        jdbc.execute("CREATE TABLE audit_events(run_id UUID,event_type VARCHAR(128))");
        var repository = new AnalyticsRunJdbcRepository(new NamedParameterJdbcTemplate(ds));
        var project = UUID.randomUUID();
        var team = UUID.randomUUID();
        jdbc.update("INSERT INTO projects VALUES(?,?)", project, team);
        var now = OffsetDateTime.ofInstant(Instant.parse("2026-12-01T12:00:00Z"), ZoneOffset.UTC);
        UUID manual = insert(jdbc, project, now.minusMinutes(1), "COMPLETED", "RUN_CONSOLE", false, "flow@1");
        UUID automatic = insert(jdbc, project, now.minusMinutes(2), "CANCELLED", "SCHEDULE", false, "flow@1");
        insert(jdbc, project, now.minusMinutes(3), "COMPLETED", "RUN_CONSOLE", true, "flow@1");
        insert(jdbc, project, now.minusMinutes(3), "COMPLETED", "BENCHMARK", false, "flow@1");
        insert(jdbc, project, now.minusMinutes(3), "COMPLETED", "RUN_CONSOLE", false, "benchmark:legacy");
        insert(jdbc, project, now.minusMinutes(3), "RUNNING", "RUN_CONSOLE", false, "flow@1");
        insert(jdbc, project, now.minusHours(8), "FAILED", "RUN_CONSOLE", false, "flow@1");
        var from = now.minusHours(1).toInstant();
        var to = now.toInstant();

        var runs = repository.findFinished(List.of(project), from, to);
        assertThat(runs).extracting(run -> run.id()).containsExactly(manual, automatic);
        assertThat(runs.get(0).automated()).isFalse();
        assertThat(runs.get(1).automated()).isTrue();
        assertThat(repository.findFinishedManualByUsername(List.of(project), from, to, "anna"))
                .extracting(run -> run.id()).containsExactly(manual);

        jdbc.update("INSERT INTO node_executions VALUES (?,'AI','{}',?,?,5)", manual, now.minusMinutes(10), now.minusMinutes(4));
        jdbc.update("INSERT INTO node_executions VALUES (?,'command','{}',?,?,NULL)", manual, now.minusMinutes(5), now.minusMinutes(4));
        jdbc.update("INSERT INTO gate_instances VALUES (?,'HUMAN_INPUT',?,?)", manual, now.minusMinutes(4), now.minusMinutes(2));
        jdbc.update("INSERT INTO gate_instances VALUES (?,'HUMAN_APPROVAL',?,?)", automatic, now.minusMinutes(8), now.minusMinutes(4));
        jdbc.update("INSERT INTO gate_instances VALUES (?,'EXTERNAL_GATE',?,?)", manual, now.minusMinutes(55), now.minusMinutes(1));
        jdbc.update("INSERT INTO audit_events VALUES (?,'gate_rework_requested'),(?,'human_takeover_completed'),(?,'other')",
                manual, manual, automatic);
        var ids = List.of(manual, automatic);
        assertThat(repository.findAiNodeTokenUsage(ids)).hasSize(1);
        assertThat(repository.findAiNodeIntervals(ids)).singleElement().satisfies(interval -> {
            assertThat(interval.activeMillis()).isEqualTo(5L);
            assertThat(interval.startedAt()).isEqualTo(now.minusMinutes(10).toInstant());
        });
        assertThat(repository.findHumanWaitIntervals(ids)).hasSize(2);
        assertThat(repository.findInterventionCounts(ids)).singleElement().satisfies(counts -> {
            assertThat(counts.reworkCount()).isEqualTo(1);
            assertThat(counts.completedTakeoverCount()).isEqualTo(1);
        });
        var percentiles = repository.findHumanWaitPercentiles(ids);
        assertThat(percentiles).anySatisfy(row -> {
            assertThat(row.scopeKind()).isEqualTo("SUMMARY");
            assertThat(row.value()).isEqualTo(4d);
        }).anySatisfy(row -> {
            assertThat(row.scopeKind()).isEqualTo("MEMBER");
            assertThat(row.username()).isEqualTo("anna");
            assertThat(row.teamId()).isEqualTo(team);
            assertThat(row.value()).isEqualTo(2d);
        });
    }

    private UUID insert(JdbcTemplate jdbc, UUID project, OffsetDateTime finished, String state,
            String source, boolean debug, String flow) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO runs VALUES(?,?,'anna',?,?,?,?,'{}',NULL,?,NULL,?)",
                id, project, flow, state, finished.minusMinutes(10), finished, source, debug);
        return id;
    }
}
