package ru.hgd.sdlc.adapters.persistence.assistant;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationCleanup;
import ru.hgd.sdlc.application.assistant.port.out.AssistantCleanupQueue;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.UUID;

@Repository
public class AssistantConversationCleanupImpl implements AssistantConversationCleanup {
    private final NamedParameterJdbcTemplate jdbc;
    private final AssistantCleanupQueue queue;

    AssistantConversationCleanupImpl(NamedParameterJdbcTemplate jdbc, AssistantCleanupQueue queue) {
        this.jdbc = jdbc;
        this.queue = queue;
    }

    @Override
    public void delete(Collection<UUID> conversations, Instant now) {
        if (conversations.isEmpty()) return;
        var params = new MapSqlParameterSource("requested", conversations).addValue("now", Timestamp.from(now));
        remove("c.deleted_at IS NULL AND c.id IN (:requested)", params, false);
    }

    @Override
    public int expire(Instant now, Instant cutoff) {
        if (cutoff == null) return 0;
        var params = new MapSqlParameterSource("cutoff", Timestamp.from(cutoff));
        return remove("COALESCE(c.deleted_at, c.updated_at) < :cutoff", params, true);
    }

    private int remove(String eligibility, MapSqlParameterSource params, boolean purge) {
        // Discover the worker set before locking source rows. Recheck eligibility under the row lock.
        var roots = new HashMap<String, String>();
        jdbc.query("""
                SELECT DISTINCT c.worker_id, w.workspace_root
                FROM assistant_conversations c JOIN run_workers w ON w.worker_id = c.worker_id
                WHERE %s
                """.formatted(eligibility), params, rows -> {
                    roots.put(rows.getString("worker_id"), rows.getString("workspace_root"));
                });
        if (!queue.lockOwners(roots.keySet())) {
            throw new ConflictException("A conversation owner changed during deletion");
        }

        var targets = jdbc.query("""
                SELECT c.id, c.worker_id FROM assistant_conversations c
                WHERE %s ORDER BY c.id FOR UPDATE
                """.formatted(eligibility), params,
                (row, index) -> new Target(row.getObject("id", UUID.class), row.getString("worker_id")));
        if (targets.isEmpty()) return 0;
        params.addValue("targets", targets.stream().map(Target::id).toList());
        // Lock order matches the session store. Read status after acquiring the conversation locks.
        // A superseded worker can no longer finish its turn. A missed heartbeat alone is not proof
        // of a restart, so an unknown or unchanged incarnation still blocks reset and retention.
        var busy = new java.util.HashSet<>(jdbc.queryForList("""
                SELECT s.conversation_id FROM assistant_agent_sessions s
                JOIN assistant_conversations c ON c.id = s.conversation_id
                LEFT JOIN run_workers w ON w.worker_id = c.worker_id
                WHERE s.conversation_id IN (:targets) AND s.status='SENDING'
                AND (s.sending_incarnation_id IS NULL OR w.incarnation_id IS NULL
                     OR s.sending_incarnation_id = w.incarnation_id)
                """, params, UUID.class));
        if (!purge && !busy.isEmpty()) throw new ConflictException("Stop the active turn before clearing the chat");
        var removed = targets.stream().filter(item -> !busy.contains(item.id())).toList();
        if (removed.isEmpty()) return 0;
        params.addValue("removed", removed.stream().map(Target::id).toList());
        for (var item : removed) {
            if (item.workerId() == null) continue;
            var root = roots.get(item.workerId());
            if (root == null) throw new ConflictException("A conversation owner changed during deletion");
            Path path = Path.of(root, "assistant", item.id().toString()).normalize();
            queue.enqueueConversation(item.workerId(), item.id(), path);
        }
        // Reset immediately retires agent memory and context. Retention also purges old messages
        // (ON DELETE CASCADE), including closed chats from before the personal-chat migration.
        jdbc.update("DELETE FROM assistant_context_turns WHERE conversation_id IN (:removed)", params);
        jdbc.update("DELETE FROM assistant_agent_sessions WHERE conversation_id IN (:removed)", params);
        if (purge) {
            jdbc.update("DELETE FROM gate_conversation_link WHERE conversation_id IN (:removed)", params);
            jdbc.update("DELETE FROM assistant_proposals WHERE conversation_id IN (:removed)", params);
            jdbc.update("DELETE FROM assistant_conversations WHERE id IN (:removed)", params);
        } else {
            jdbc.update("UPDATE assistant_conversations SET deleted_at = :now WHERE id IN (:removed)", params);
        }
        return removed.size();
    }

    private record Target(UUID id, String workerId) {}
}
