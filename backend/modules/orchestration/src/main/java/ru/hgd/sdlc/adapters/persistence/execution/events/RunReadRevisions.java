package ru.hgd.sdlc.adapters.persistence.execution.events;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import ru.hgd.sdlc.adapters.persistence.RuntimePersistenceDialect;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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

    public long advance(UUID runId, UUID projectId) {
        if (dialect == RuntimePersistenceDialect.POSTGRESQL) {
            return jdbc.queryForObject("""
                    INSERT INTO run_read_revisions(run_id, project_id, revision) VALUES (?, ?, 1)
                    ON CONFLICT (run_id) DO UPDATE SET revision = run_read_revisions.revision + 1,
                        project_id = excluded.project_id
                    RETURNING revision
                    """, Long.class, runId, projectId);
        }
        jdbc.update("""
                MERGE INTO run_read_revisions r
                USING (VALUES (CAST(? AS UUID), CAST(? AS UUID))) v(id, project_id)
                ON r.run_id = v.id
                WHEN MATCHED THEN UPDATE SET revision = r.revision + 1, project_id = v.project_id
                WHEN NOT MATCHED THEN INSERT (run_id, project_id, revision) VALUES (v.id, v.project_id, 1)
                """, runId, projectId);
        return jdbc.queryForObject("SELECT revision FROM run_read_revisions WHERE run_id = ?", Long.class, runId);
    }

    public long remove(UUID runId) {
        long previous = jdbc.queryForList("SELECT revision FROM run_read_revisions WHERE run_id = ? FOR UPDATE",
                Long.class, runId).stream().findFirst().orElse(0L);
        jdbc.update("DELETE FROM run_read_revisions WHERE run_id = ?", runId);
        return Math.addExact(previous, 1L);
    }
}
