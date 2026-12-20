package ru.hgd.sdlc.adapters.persistence.execution.events;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.RunPrObservationReader;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.result.RunPrStateView;
import ru.hgd.sdlc.application.execution.support.RunPrObservationIdentity;
import ru.hgd.sdlc.application.settings.RunEventsSetting;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Reads the latest committed observation against the current publication identities. */
public class RunPrObservationReaderImpl implements RunPrObservationReader {
    private final JdbcTemplate jdbc;
    private final RunRepositoryRepository repositories;
    private final WorkerSettingQueries settings;

    public RunPrObservationReaderImpl(JdbcTemplate jdbc, RunRepositoryRepository repositories, WorkerSettingQueries settings) {
        this.jdbc = jdbc;
        this.repositories = repositories;
        this.settings = settings;
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Optional<List<RunPrStateView>> find(UUID runId) {
        Optional<Row> row = jdbc.query("""
                SELECT r.status, rr.revision, rr.read_state_json
                FROM runs r LEFT JOIN run_read_revisions rr ON r.id=rr.run_id WHERE r.id=?
                """, (rs, i) -> new Row(RunStatus.valueOf(rs.getString("status")),
                rs.getObject("revision", Long.class), rs.getString("read_state_json")), runId).stream().findFirst();
        if (row.isEmpty()) return Optional.empty();

        Row current = row.orElseThrow();
        var state = RunReadState.read(runId, current.revision(), current.json());
        if (state.isEmpty()) return Optional.empty();

        var identities = repositories.findByRunIdOrderBySelectionOrderAscAliasAsc(runId);
        var observation = state.orElseThrow().pullRequests();
        if (observation.isPresent() && RunPrObservationIdentity.matches(identities, observation.orElseThrow())) {
            return observation;
        }
        if ((current.status() == RunStatus.AWAITING_MERGE || current.status() == RunStatus.WAITING_PUBLISH)
                && RunEventsSetting.isEnabled(settings)) {
            // Until the first owner observation the existing DTO describes an unavailable result.
            return Optional.of(RunPrObservationIdentity.unavailable(identities));
        }
        return Optional.empty();
    }

    private record Row(RunStatus status, Long revision, String json) { }
}
