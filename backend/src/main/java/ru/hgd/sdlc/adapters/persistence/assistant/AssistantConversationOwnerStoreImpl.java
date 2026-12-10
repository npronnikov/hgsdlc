package ru.hgd.sdlc.adapters.persistence.assistant;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationOwnerStore;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
@ConditionalOnProperty(name = "hgsdlc.worker.schema-v2.enabled", havingValue = "true")
class AssistantConversationOwnerStoreImpl implements AssistantConversationOwnerStore {
    private static final String FIND = """
            SELECT worker_id, bound_run_id FROM assistant_conversations
            WHERE id = :id AND owner_user_id = :user AND deleted_at IS NULL
            """;

    private final NamedParameterJdbcTemplate jdbc;

    AssistantConversationOwnerStoreImpl(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Binding> find(UUID conversationId, UUID userId) {
        return read(FIND, conversationId, userId);
    }

    @Override
    public Optional<Binding> lock(UUID conversationId, UUID userId) {
        return read(FIND + " FOR UPDATE", conversationId, userId);
    }

    @Override
    public Optional<Binding> findDeleted(UUID conversationId, UUID userId) {
        return read("""
                SELECT worker_id, bound_run_id FROM assistant_conversations
                WHERE id = :id AND owner_user_id = :user AND deleted_at IS NOT NULL
                """, conversationId, userId);
    }

    @Override
    public void bind(UUID conversationId, UUID userId, Binding owner) {
        int changed = jdbc.update("""
                UPDATE assistant_conversations SET worker_id = :worker, bound_run_id = :run
                WHERE id = :id AND owner_user_id = :user AND deleted_at IS NULL AND worker_id IS NULL
                """, new MapSqlParameterSource("id", conversationId).addValue("user", userId)
                .addValue("worker", owner.workerId()).addValue("run", owner.runId()));
        if (changed != 1) {
            throw new ConflictException("Conversation owner changed");
        }
    }

    @Override
    public Instant now() {
        return jdbc.queryForObject("SELECT clock_timestamp()", Map.of(), OffsetDateTime.class).toInstant();
    }

    private Optional<Binding> read(String sql, UUID conversationId, UUID userId) {
        return jdbc.query(sql, Map.of("id", conversationId, "user", userId),
                (row, index) -> new Binding(row.getString("worker_id"), row.getObject("bound_run_id", UUID.class)))
                .stream().findFirst();
    }
}
