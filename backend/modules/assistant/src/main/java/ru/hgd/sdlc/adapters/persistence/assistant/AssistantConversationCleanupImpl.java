package ru.hgd.sdlc.adapters.persistence.assistant;

import org.springframework.context.annotation.Conditional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.hgd.sdlc.adapters.persistence.RuntimePersistenceDialect;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationCleanup;
import ru.hgd.sdlc.application.assistant.port.out.AssistantCleanupQueue;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;

@Repository
@Conditional(WorkerExecutionMode.V2Schema.class)
public class AssistantConversationCleanupImpl implements AssistantConversationCleanup {
    private static final String DEAD_SESSION = """
            (c.auth_session_id IS NOT NULL AND NOT EXISTS (
                SELECT 1 FROM sessions s WHERE s.id = c.auth_session_id AND s.expires_at > :now))
            """;
    private static final String RETENTION = "(c.conversation_kind = 'ASSISTANT' AND c.updated_at < :cutoff)";

    private final NamedParameterJdbcTemplate jdbc;
    private final AssistantCleanupQueue queue;
    private final RuntimePersistenceDialect dialect;

    AssistantConversationCleanupImpl(NamedParameterJdbcTemplate jdbc, AssistantCleanupQueue queue) {
        this.jdbc = jdbc;
        this.queue = queue;
        this.dialect = RuntimePersistenceDialect.from(jdbc.getJdbcTemplate());
    }

    @Override
    public void delete(Collection<UUID> conversations, Instant now) {
        if (conversations.isEmpty()) {
            return;
        }
        var parameters = parameters(now).addValue("requested", conversations);
        remove("c.id IN (:requested)", "FALSE", parameters, true);
    }

    @Override
    public Expired expire(Instant now, Instant retentionCutoff) {
        var parameters = parameters(now);
        String eligibility = DEAD_SESSION;
        if (retentionCutoff != null) {
            parameters.addValue("cutoff", Timestamp.from(retentionCutoff));
            eligibility = DEAD_SESSION + " OR " + RETENTION;
        }
        var removed = remove(eligibility, DEAD_SESSION, parameters, false);
        int bySession = (int) removed.stream().filter(Removed::sessionExpired).count();
        return new Expired(bySession, removed.size() - bySession);
    }

    private List<Removed> remove(String eligibility, String sessionExpired, MapSqlParameterSource parameters,
                                 boolean explicit) {
        // Discover the owner set before locking source rows. Recheck both the owner and
        // eligibility under the source-row lock so a concurrent bind or turn can win safely.
        var roots = new HashMap<String, String>();
        int expected = explicit ? activeCount(eligibility, parameters) : 0;
        jdbc.query("""
                SELECT DISTINCT c.worker_id, w.workspace_root
                FROM assistant_conversations c JOIN run_workers w ON w.worker_id = c.worker_id
                WHERE c.deleted_at IS NULL AND (%s)
                """.formatted(eligibility), parameters,
                rows -> {
                    roots.put(rows.getString("worker_id"), rows.getString("workspace_root"));
                });
        if (!queue.lockOwners(roots.keySet())) {
            throw new ConflictException("A conversation owner changed during deletion");
        }

        String ownerAllowed = "c.worker_id IS NULL";
        if (!roots.isEmpty()) {
            ownerAllowed += " OR c.worker_id IN (:owners)";
            parameters.addValue("owners", roots.keySet());
        }
        var removed = dialect == RuntimePersistenceDialect.H2
                ? removeOnH2(eligibility, sessionExpired, ownerAllowed, parameters)
                : jdbc.query("""
                        WITH targets AS (
                            SELECT c.id, %s AS session_expired
                            FROM assistant_conversations c
                            WHERE c.deleted_at IS NULL AND (%s) AND (%s)
                            ORDER BY c.id FOR UPDATE
                        )
                        UPDATE assistant_conversations conversation SET deleted_at = :now
                        FROM targets WHERE conversation.id = targets.id
                        RETURNING conversation.id, conversation.worker_id, targets.session_expired
                        """.formatted(sessionExpired, eligibility, ownerAllowed), parameters,
                        (row, index) -> new Removed(row.getObject("id", UUID.class), row.getString("worker_id"),
                                row.getBoolean("session_expired")));

        if (explicit && removed.size() != expected) {
            throw new ConflictException("A conversation changed during deletion");
        }
        for (var item : removed) {
            if (item.workerId() != null) {
                Path path = Path.of(roots.get(item.workerId()), "assistant", item.id().toString()).normalize();
                queue.enqueueConversation(item.workerId(), item.id(), path);
            }
        }
        return removed;
    }

    private List<Removed> removeOnH2(String eligibility, String sessionExpired, String ownerAllowed,
            MapSqlParameterSource parameters) {
        // H2 has no UPDATE FROM ... RETURNING. Keep row locks until the enclosing transaction commits.
        var removed = jdbc.query("""
                SELECT c.id, c.worker_id, %s AS session_expired
                FROM assistant_conversations c
                WHERE c.deleted_at IS NULL AND (%s) AND (%s)
                ORDER BY c.id FOR UPDATE
                """.formatted(sessionExpired, eligibility, ownerAllowed), parameters,
                (row, index) -> new Removed(row.getObject("id", UUID.class), row.getString("worker_id"),
                        row.getBoolean("session_expired")));
        if (!removed.isEmpty()) {
            parameters.addValue("removed", removed.stream().map(Removed::id).toList());
            if (jdbc.update("UPDATE assistant_conversations SET deleted_at = :now WHERE id IN (:removed)",
                    parameters) != removed.size()) {
                throw new ConflictException("A conversation changed during deletion");
            }
        }
        return removed;
    }

    private int activeCount(String eligibility, MapSqlParameterSource parameters) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM assistant_conversations c
                WHERE c.deleted_at IS NULL AND (%s)
                """.formatted(eligibility), parameters, Integer.class);
    }

    private MapSqlParameterSource parameters(Instant now) {
        return new MapSqlParameterSource("now", Timestamp.from(now));
    }

    private record Removed(UUID id, String workerId, boolean sessionExpired) {}
}
