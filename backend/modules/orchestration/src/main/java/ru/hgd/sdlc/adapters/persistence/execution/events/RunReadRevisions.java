package ru.hgd.sdlc.adapters.persistence.execution.events;

import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import ru.hgd.sdlc.adapters.persistence.RuntimePersistenceDialect;
import ru.hgd.sdlc.application.execution.event.RunReadSection;
import ru.hgd.sdlc.application.execution.result.RunPrStateView;
import ru.hgd.sdlc.application.execution.support.RunPrObservationIdentity;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** The feed revision has its own row and never changes the Run's execution fence. */
public final class RunReadRevisions {
    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final RuntimePersistenceDialect dialect;

    public RunReadRevisions(JdbcTemplate jdbc, RuntimePersistenceDialect dialect) {
        this.jdbc = jdbc;
        this.named = new NamedParameterJdbcTemplate(jdbc);
        this.dialect = dialect;
    }

    public Optional<UUID> projectId(UUID runId) {
        return jdbc.queryForList("SELECT project_id FROM runs WHERE id = ?", UUID.class, runId)
                .stream().findFirst();
    }

    public List<UUID> runsForGates(Collection<UUID> gates) {
        return gates.isEmpty() ? List.of() : named.queryForList("""
                SELECT DISTINCT run_id FROM gate_instances WHERE id IN (:ids)
                """, Map.of("ids", gates), UUID.class);
    }

    public List<UUID> runsForCycles(Collection<UUID> cycles) {
        return cycles.isEmpty() ? List.of() : named.queryForList("""
                SELECT DISTINCT g.run_id FROM gate_review_cycles c
                JOIN gate_instances g ON g.id = c.gate_id WHERE c.id IN (:ids)
                """, Map.of("ids", cycles), UUID.class);
    }

    public List<UUID> runsForExternalGateExecutions(Collection<UUID> executions) {
        return executions.isEmpty() ? List.of() : named.queryForList("""
                SELECT DISTINCT run_id FROM external_gate_execution WHERE id IN (:ids)
                """, Map.of("ids", executions), UUID.class);
    }

    public Optional<Advance> advance(UUID runId, UUID projectId, Set<RunReadSection> sections,
                                     boolean businessChange, boolean observationRecorded,
                                     List<RunPrStateView> observations) {
        Optional<Row> locked = lock(runId);
        if (locked.isEmpty()) {
            if (!businessChange && observations == null) return Optional.empty();
            // Metadata-only writers have no Run business lock. An initialization racing with
            // purge must not recreate its revision row (Workers cannot delete revision rows).
            locked = jdbc.execute((ConnectionCallback<Optional<Row>>) connection -> {
                var savepoint = connection.setSavepoint();
                initialize(runId, projectId);
                Optional<Row> row = lock(runId);
                if (projectId(runId).isEmpty()) {
                    connection.rollback(savepoint);
                    row = Optional.empty();
                }
                connection.releaseSavepoint(savepoint);
                return row;
            });
        }
        if (locked.isEmpty() || projectId(runId).isEmpty()) return Optional.empty();
        Row row = locked.orElseThrow();
        Optional<RunReadState> state = RunReadState.parse(runId, row.revision(), row.json());
        // After the business writes and Hibernate flush, check the final publication identity.
        // A terminal merge can update repository rows while supplying its new observation in this batch.
        boolean replaceObservation = observationRecorded;
        List<RunPrStateView> finalObservation = observations;
        if (sections.contains(RunReadSection.PULL_REQUESTS)) {
            var candidate = observationRecorded ? observations : state.flatMap(RunReadState::pullRequests).orElse(null);
            if (candidate != null && !RunPrObservationIdentity.matchesIdentities(prIdentities(runId), candidate)) {
                replaceObservation = true;
                finalObservation = null;
            }
        }
        List<RunPrStateView> selected = finalObservation;
        boolean observationChanged = replaceObservation && state
                .map(value -> value.observationChanged(row.revision(), selected)).orElse(false);
        if (!businessChange && !observationChanged) return Optional.empty();

        long revision = Math.addExact(row.revision(), 1L);
        String json = state.map(value -> value.advance(row.revision(), revision, sections, observationChanged, selected))
                .orElse(row.json());
        jdbc.update("""
                UPDATE run_read_revisions SET project_id = ?, revision = ?, read_state_json = ? WHERE run_id = ?
                """, projectId, revision, json, runId);
        return Optional.of(new Advance(revision, observationChanged));
    }

    private List<RunPrObservationIdentity> prIdentities(UUID runId) {
        return jdbc.query("""
                SELECT alias, pr_url, pr_number FROM run_repositories WHERE run_id = ? AND pr_status <> 'SKIPPED'
                """, (rs, i) -> new RunPrObservationIdentity(rs.getString("alias"), rs.getString("pr_url"),
                rs.getObject("pr_number", Integer.class)), runId);
    }

    private Optional<Row> lock(UUID runId) {
        return jdbc.query("SELECT revision, read_state_json FROM run_read_revisions WHERE run_id = ? FOR UPDATE",
                (rs, i) -> new Row(rs.getLong("revision"), rs.getString("read_state_json")), runId).stream().findFirst();
    }

    private void initialize(UUID runId, UUID projectId) {
        String conflict = dialect == RuntimePersistenceDialect.POSTGRESQL
                ? "ON CONFLICT (run_id) DO NOTHING" : "ON CONFLICT DO NOTHING";
        jdbc.update("INSERT INTO run_read_revisions(run_id, project_id, revision) VALUES (?, ?, 0) "
                + conflict, runId, projectId);
    }

    private record Row(long revision, String json) { }

    public record Advance(long revision, boolean observationChanged) { }

    public long remove(UUID runId, UUID projectId) {
        Optional<Row> locked = lock(runId);
        if (locked.isEmpty()) {
            initialize(runId, projectId);
            locked = lock(runId);
        }
        long previous = locked.orElseThrow().revision();
        jdbc.update("DELETE FROM run_read_revisions WHERE run_id = ?", runId);
        return Math.addExact(previous, 1L);
    }
}
