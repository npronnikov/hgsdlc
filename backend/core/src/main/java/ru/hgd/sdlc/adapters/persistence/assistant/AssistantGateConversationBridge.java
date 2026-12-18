package ru.hgd.sdlc.adapters.persistence.assistant;

import jakarta.persistence.EntityManager;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.application.assistant.port.in.GateConversationRecords;
import ru.hgd.sdlc.application.execution.port.out.GateConversationAccess;
import ru.hgd.sdlc.application.execution.result.GateChatInfoView;
import ru.hgd.sdlc.application.execution.result.GateChatMessageView;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/** Same-transaction composition of Gate links and Assistant-owned conversation records. */
public class AssistantGateConversationBridge implements GateConversationAccess {
    private final GateConversationRecords conversations;
    private final JdbcTemplate jdbc;
    private final EntityManager entityManager;

    public AssistantGateConversationBridge(GateConversationRecords conversations, JdbcTemplate jdbc,
            EntityManager entityManager) {
        this.conversations = conversations;
        this.jdbc = jdbc;
        this.entityManager = entityManager;
    }

    @Override
    public boolean active(UUID conversationId) {
        return conversations.active(conversationId);
    }

    @Override
    public UUID create(UUID ownerUserId, String title, Instant now) {
        return conversations.create(ownerUserId, title, now);
    }

    @Override
    public void bind(UUID conversationId, String workerId, UUID runId) {
        conversations.bind(conversationId, workerId, runId);
    }

    @Override
    public void append(UUID conversationId, String role, String content) {
        conversations.append(conversationId, role, content);
    }

    @Override
    public List<GateChatMessageView> messages(UUID conversationId) {
        return conversations.messages(conversationId).stream()
                .map(message -> new GateChatMessageView(message.getId(), message.getRole(),
                        message.getContent(), message.getCreatedAt()))
                .toList();
    }

    @Override
    public void delete(Collection<UUID> conversations) {
        this.conversations.delete(conversations);
    }

    @Override
    public Optional<UUID> findBoundConversationId(UUID gateId, UUID runId, String workerId) {
        return jdbc.queryForList("""
                SELECT c.id FROM assistant_conversations c JOIN gate_conversation_link l ON l.conversation_id=c.id
                WHERE l.gate_id=? AND c.bound_run_id=? AND c.worker_id=?
                    AND c.conversation_kind='GATE' AND c.deleted_at IS NULL
                """, UUID.class, gateId, runId, workerId).stream().findFirst();
    }

    @Override
    public Map<UUID, GateChatInfoView> findChatInfoByGateIds(Collection<UUID> gateIds) {
        if (gateIds == null || gateIds.isEmpty()) {
            return Map.of();
        }
        return entityManager.createQuery("""
                select l.gateId, c.id, c.title
                from GateConversationLink l
                join AssistantConversationEntity c on c.id = l.conversationId
                where l.gateId in :gateIds and c.deletedAt is null
                """, Object[].class)
                .setParameter("gateIds", gateIds)
                .getResultList().stream()
                .collect(Collectors.toMap(row -> (UUID) row[0], row -> new GateChatInfoView((UUID) row[1], (String) row[2])));
    }
}
