package ru.hgd.sdlc.adapters.persistence.execution.events;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import ru.hgd.sdlc.application.execution.event.RunReadSection;
import ru.hgd.sdlc.application.execution.port.in.GateReadMetadataChanges;
import ru.hgd.sdlc.application.execution.port.out.RunChangeRecorder;
import ru.hgd.sdlc.application.execution.service.RunReadQueryService;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.util.Set;
import java.util.UUID;

/** Locate affected Run IDs without accessing Identity or Projects persistence. */
public final class GateReadMetadataChangesImpl implements GateReadMetadataChanges {
    private static final String OPEN_GATES = """
            SELECT DISTINCT g.run_id FROM gate_instances g JOIN runs r ON r.id = g.run_id
            WHERE g.status IN (:gateStatuses) AND r.status IN (:runStatuses)
            """;

    private final NamedParameterJdbcTemplate jdbc;
    private final RunChangeRecorder changes;

    public GateReadMetadataChangesImpl(NamedParameterJdbcTemplate jdbc, RunChangeRecorder changes) {
        this.jdbc = jdbc;
        this.changes = changes;
    }

    @Override
    public void participantChanged(UUID userId) {
        record(OPEN_GATES + """
                AND (
                    EXISTS (SELECT 1 FROM gate_review_comments c WHERE c.gate_id = g.id AND c.author_user_id = :userId)
                    OR EXISTS (SELECT 1 FROM gate_review_replies p WHERE p.gate_id = g.id AND p.author_user_id = :userId)
                    OR EXISTS (SELECT 1 FROM gate_review_cycles c WHERE c.gate_id = g.id AND c.initiated_by_user_id = :userId)
                    OR EXISTS (SELECT 1 FROM gate_review_cycles c JOIN gate_review_slots s ON c.id = s.review_cycle_id
                        WHERE c.gate_id = g.id AND s.reviewer_user_id = :userId)
                )
                """, new MapSqlParameterSource("userId", userId));
    }

    @Override
    public void projectTeamsChanged(Set<UUID> projectIds) {
        if (!projectIds.isEmpty()) {
            record(OPEN_GATES + " AND r.project_id IN (:projectIds)", new MapSqlParameterSource("projectIds", projectIds));
        }
    }

    private void record(String sql, MapSqlParameterSource parameters) {
        parameters.addValue("gateStatuses", RunReadQueryService.OPEN_GATE_STATUSES.stream().map(Enum::name).toList());
        parameters.addValue("runStatuses", RunStatus.activeStatuses().stream().map(Enum::name).toList());
        jdbc.queryForList(sql, parameters, UUID.class).forEach(id -> changes.record(id, RunReadSection.GATE));
    }
}
