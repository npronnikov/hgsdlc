package ru.hgd.sdlc.adapters.persistence.execution;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.persistence.execution.events.RunPrObservationReaderImpl;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.result.RunPrStateView;
import ru.hgd.sdlc.application.settings.RunEventsSetting;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import javax.sql.DataSource;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class RunPrObservationReaderTest {
    @Test
    void readsValidObservationsAndFallsBackOnH2() {
        verify(new DriverManagerDataSource("jdbc:h2:mem:pr-state-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", ""));
    }

    @Nested
    @Testcontainers(disabledWithoutDocker = true)
    class PostgreSql {
        @Test
        void readsValidObservationsAndFallsBackOnPostgres() {
            try (var postgres = new PostgreSQLContainer<>("postgres:16-alpine")) {
                postgres.start();
                verify(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
            }
        }
    }

    private static void verify(DataSource source) {
        var jdbc = new JdbcTemplate(source);
        jdbc.execute("CREATE TABLE runs(id UUID PRIMARY KEY, status VARCHAR(32))");
        jdbc.execute("CREATE TABLE run_read_revisions(run_id UUID PRIMARY KEY, revision BIGINT, read_state_json TEXT)");
        UUID runId = UUID.randomUUID();
        jdbc.update("INSERT INTO runs(id,status) VALUES (?, 'AWAITING_MERGE')", runId);
        jdbc.update("INSERT INTO run_read_revisions(run_id,revision,read_state_json) VALUES (?, 9, '{}')", runId);

        var repositories = mock(RunRepositoryRepository.class);
        var settings = mock(WorkerSettingQueries.class);
        var flag = SystemSetting.builder().settingKey(RunEventsSetting.KEY).settingValue("true").build();
        var first = RunRepositoryEntity.builder().alias("main").prUrl("https://scm.invalid/1").prNumber(1).build();
        var second = RunRepositoryEntity.builder().alias("docs").prUrl("https://scm.invalid/2").prNumber(2).build();
        var skipped = RunRepositoryEntity.builder().alias("local").prStatus(RunPublishStatus.SKIPPED).build();
        when(repositories.findByRunIdOrderBySelectionOrderAscAliasAsc(runId)).thenReturn(List.of(first, second, skipped));
        var reader = new RunPrObservationReaderImpl(jdbc, repositories, settings);

        assertThat(reader.find(runId)).isEmpty();
        when(settings.findById(RunEventsSetting.KEY)).thenReturn(Optional.of(flag));
        assertThat(reader.find(runId)).contains(List.of(
                new RunPrStateView("main", first.getPrUrl(), 1, null, null, null, true),
                new RunPrStateView("docs", second.getPrUrl(), 2, null, null, null, true)));

        var observed = List.of(
                new RunPrStateView("main", first.getPrUrl(), 1, true, false, "merge-1", false),
                new RunPrStateView("docs", second.getPrUrl(), 2, null, null, null, true));
        String state = """
                {"schemaVersion":1,"trackedRevision":9,
                "revisions":{"gate":0,"audit":0,"externalGate":0,"outboundHooks":0,"pullRequests":9},
                "pullRequests":[
                  {"alias":"main","prUrl":"https://scm.invalid/1","prNumber":1,"merged":true,"closed":false,"mergeCommitSha":"merge-1","unavailable":false},
                  {"alias":"docs","prUrl":"https://scm.invalid/2","prNumber":2,"merged":null,"closed":null,"mergeCommitSha":null,"unavailable":true}
                ]}
                """;
        jdbc.update("UPDATE run_read_revisions SET read_state_json=? WHERE run_id=?", state, runId);
        assertThat(reader.find(runId)).contains(observed);
        flag.setSettingValue("false");
        assertThat(reader.find(runId)).contains(observed);
        second.setPrUrl("https://scm.invalid/3");
        second.setPrNumber(3);
        assertThat(reader.find(runId)).isEmpty();
        flag.setSettingValue("true");
        assertThat(reader.find(runId)).contains(List.of(
                new RunPrStateView("main", first.getPrUrl(), 1, null, null, null, true),
                new RunPrStateView("docs", second.getPrUrl(), 3, null, null, null, true)));
        second.setPrUrl("https://scm.invalid/2");
        second.setPrNumber(2);
        jdbc.update("UPDATE runs SET status='COMPLETED' WHERE id=?", runId);
        assertThat(reader.find(runId)).contains(observed);

        jdbc.update("UPDATE run_read_revisions SET revision=10 WHERE run_id=?", runId);
        assertThat(reader.find(runId)).isEmpty();
        jdbc.update("UPDATE run_read_revisions SET read_state_json='broken' WHERE run_id=?", runId);
        assertThat(reader.find(runId)).isEmpty();
        jdbc.update("UPDATE run_read_revisions SET read_state_json='{}' WHERE run_id=?", runId);
        assertThat(reader.find(runId)).isEmpty();
        when(repositories.findByRunIdOrderBySelectionOrderAscAliasAsc(runId)).thenReturn(List.of(skipped));
        jdbc.update("UPDATE run_read_revisions SET read_state_json=? WHERE run_id=?", """
                {"schemaVersion":1,"trackedRevision":10,
                "revisions":{"gate":0,"audit":0,"externalGate":0,"outboundHooks":0,"pullRequests":10},
                "pullRequests":[]}
                """, runId);
        assertThat(reader.find(runId)).contains(List.of());
        jdbc.update("DELETE FROM run_read_revisions WHERE run_id=?", runId);
        assertThat(reader.find(runId)).isEmpty();
    }
}
