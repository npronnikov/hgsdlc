package ru.hgd.sdlc.adapters.persistence.assistant;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.application.execution.port.out.GateChatStore;
import ru.hgd.sdlc.application.execution.result.GateChatInfoView;
import ru.hgd.sdlc.application.execution.result.GateChatMessageView;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles("test")
class GateChatStoreImplTest {

    @Autowired
    private GateChatStore gateChatStore;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private UUID ownerUserId;

    @BeforeEach
    void setUp() {
        jdbcTemplate.execute("DELETE FROM gate_conversation_link");
        jdbcTemplate.execute("DELETE FROM assistant_chat_messages");
        jdbcTemplate.execute("DELETE FROM assistant_proposals");
        jdbcTemplate.execute("DELETE FROM assistant_conversations");
        ownerUserId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO users (id, username, display_name, role, password_hash, enabled, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                ownerUserId,
                "gate-chat-owner-" + ownerUserId,
                "Gate chat owner",
                "FLOW_CONFIGURATOR",
                "noreply",
                true,
                Timestamp.from(Instant.now())
        );
    }

    @Test
    void firstAskCreatesConversationAndGateLink() {
        UUID gateId = UUID.randomUUID();

        UUID conversationId = gateChatStore.resolveOrCreateConversation(gateId, ownerUserId, null, "review");

        Assertions.assertNotNull(conversationId);
        Integer linkCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM gate_conversation_link WHERE gate_id = ?",
                Integer.class, gateId);
        Assertions.assertEquals(1, linkCount);
        Integer conversationCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM assistant_conversations WHERE id = ?",
                Integer.class, conversationId);
        Assertions.assertEquals(1, conversationCount);
    }

    @Test
    void conversationTitleComesFromFlowSnapshotNodeTitle() {
        UUID gateId = UUID.randomUUID();
        String snapshot = """
                {"nodes":[{"id":"draft","title":"Draft implementation"},{"id":"review","title":"  Review the change  "}]}
                """;

        UUID conversationId = gateChatStore.resolveOrCreateConversation(gateId, ownerUserId, snapshot, "review");

        Assertions.assertEquals("Review the change", titleOf(conversationId));
    }

    @Test
    void conversationTitleFallsBackToNodeIdOnBrokenOrEmptySnapshot() {
        Assertions.assertEquals(
                "review",
                titleOf(gateChatStore.resolveOrCreateConversation(
                        UUID.randomUUID(), ownerUserId, "not-json{", "review")));
        Assertions.assertEquals(
                "review",
                titleOf(gateChatStore.resolveOrCreateConversation(
                        UUID.randomUUID(), ownerUserId, null, "review")));
        Assertions.assertEquals(
                "review",
                titleOf(gateChatStore.resolveOrCreateConversation(
                        UUID.randomUUID(), ownerUserId, "{}", "review")));
        Assertions.assertEquals(
                "review",
                titleOf(gateChatStore.resolveOrCreateConversation(
                        UUID.randomUUID(), ownerUserId,
                        "{\"nodes\":[{\"id\":\"draft\",\"title\":\"Draft\"}]}", "review")));
    }

    @Test
    void conversationTitleIsTruncatedTo120Chars() {
        String longTitle = "t".repeat(200);

        UUID conversationId = gateChatStore.resolveOrCreateConversation(
                UUID.randomUUID(), ownerUserId,
                "{\"nodes\":[{\"id\":\"review\",\"title\":\"" + longTitle + "\"}]}", "review");

        Assertions.assertEquals(120, titleOf(conversationId).length());
    }

    @Test
    void conversationTitleTruncationDoesNotSplitSurrogatePairs() {
        String emoji = "🚀";
        String longTitle = "x" + emoji.repeat(60);

        UUID conversationId = gateChatStore.resolveOrCreateConversation(
                UUID.randomUUID(), ownerUserId,
                "{\"nodes\":[{\"id\":\"review\",\"title\":\"" + longTitle + "\"}]}", "review");

        String stored = titleOf(conversationId);
        Assertions.assertTrue(stored.length() <= 120);
        Assertions.assertEquals("x" + emoji.repeat(59), stored);
    }

    @Test
    void existingConversationTitleIsNotOverwrittenOnReuse() {
        UUID gateId = UUID.randomUUID();
        UUID conversationId = gateChatStore.resolveOrCreateConversation(
                gateId, ownerUserId, "{\"nodes\":[{\"id\":\"review\",\"title\":\"Renamed by user\"}]}", "review");

        UUID reused = gateChatStore.resolveOrCreateConversation(
                gateId, ownerUserId, "{\"nodes\":[{\"id\":\"review\",\"title\":\"Other\"}]}", "review");

        Assertions.assertEquals(conversationId, reused);
        Assertions.assertEquals("Renamed by user", titleOf(conversationId));
    }

    @Test
    void secondAskForSameGateReusesConversation() {
        UUID gateId = UUID.randomUUID();

        UUID first = gateChatStore.resolveOrCreateConversation(gateId, ownerUserId, null, "review");
        UUID second = gateChatStore.resolveOrCreateConversation(gateId, ownerUserId, null, "review");

        Assertions.assertEquals(first, second);
        Integer linkCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM gate_conversation_link WHERE gate_id = ?",
                Integer.class, gateId);
        Assertions.assertEquals(1, linkCount);
        Integer conversationCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM assistant_conversations",
                Integer.class);
        Assertions.assertEquals(1, conversationCount);
    }

    @Test
    void findMessagesByGateIdReturnsHistoryOldestFirst() {
        UUID gateId = UUID.randomUUID();
        UUID conversationId = gateChatStore.resolveOrCreateConversation(gateId, ownerUserId, null, "review");
        // Deterministic timestamps so oldest-first ordering is asserted, not
        // Instant.now()-resolution dependent.
        Instant older = Instant.parse("2026-08-11T08:00:00Z");
        Instant newer = Instant.parse("2026-08-11T08:05:00Z");
        jdbcTemplate.update(
                "INSERT INTO assistant_chat_messages (id, conversation_id, role, content, created_at) "
                        + "VALUES (?, ?, 'user', 'first', ?)",
                UUID.randomUUID(), conversationId, Timestamp.from(older));
        jdbcTemplate.update(
                "INSERT INTO assistant_chat_messages (id, conversation_id, role, content, created_at) "
                        + "VALUES (?, ?, 'agent', 'second', ?)",
                UUID.randomUUID(), conversationId, Timestamp.from(newer));

        List<GateChatMessageView> history = gateChatStore.findMessagesByGateId(gateId);

        Assertions.assertEquals(2, history.size());
        Assertions.assertEquals("first", history.get(0).content());
        Assertions.assertEquals("second", history.get(1).content());
    }

    @Test
    void deleteByGateIdsSoftDeletesConversationAndKeepsMessages() {
        UUID gateId = UUID.randomUUID();
        UUID conversationId = gateChatStore.resolveOrCreateConversation(gateId, ownerUserId, null, "review");
        gateChatStore.writeMessage(conversationId, "user", "hello");
        gateChatStore.writeMessage(conversationId, "agent", "hi");

        gateChatStore.deleteByGateIds(List.of(gateId));

        Assertions.assertEquals(0, count("gate_conversation_link"));
        Assertions.assertEquals(1, count("assistant_conversations"),
                "LC-1: the conversation row stays, soft-deleted");
        Assertions.assertEquals(2, count("assistant_chat_messages"),
                "LC-1: messages stay for audit");
        Integer marked = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM assistant_conversations WHERE deleted_at IS NOT NULL",
                Integer.class);
        Assertions.assertEquals(1, marked);
    }

    @Test
    void softDeletedGateConversationIsNotResurrectedOnNextAsk() {
        UUID gateId = UUID.randomUUID();
        UUID first = gateChatStore.resolveOrCreateConversation(gateId, ownerUserId, null, "review");

        jdbcTemplate.update("UPDATE assistant_conversations SET deleted_at = ? WHERE id = ?",
                Timestamp.from(Instant.now()), first);

        UUID second = gateChatStore.resolveOrCreateConversation(gateId, ownerUserId, null, "review");

        Assertions.assertNotEquals(first, second, "a soft-deleted gate chat must not be reused");
        Assertions.assertEquals(1, count("gate_conversation_link"));
        Integer linkToSecond = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM gate_conversation_link WHERE conversation_id = ?",
                Integer.class, second);
        Assertions.assertEquals(1, linkToSecond);
    }

    @Test
    void deleteByGateIdsIsNoOpForEmptyAndUnknownGateSet() {
        UUID gateId = UUID.randomUUID();
        UUID conversationId = gateChatStore.resolveOrCreateConversation(gateId, ownerUserId, null, "review");
        gateChatStore.writeMessage(conversationId, "user", "persisted");

        // Empty set: no-op.
        gateChatStore.deleteByGateIds(List.of());
        Assertions.assertEquals(1, count("gate_conversation_link"));
        Assertions.assertEquals(1, count("assistant_conversations"));

        // Unknown gate id: existing data untouched.
        gateChatStore.deleteByGateIds(List.of(UUID.randomUUID()));
        Assertions.assertEquals(1, count("gate_conversation_link"));
        Assertions.assertEquals(1, count("assistant_conversations"));
        Assertions.assertEquals(1, count("assistant_chat_messages"));
    }

    @Test
    void findChatInfoByGateIdsReturnsActiveConversationsAndOmitsSoftDeleted() {
        UUID gateWithChat = UUID.randomUUID();
        UUID gateWithDeletedChat = UUID.randomUUID();
        UUID gateWithoutChat = UUID.randomUUID();
        UUID activeId = gateChatStore.resolveOrCreateConversation(
                gateWithChat, ownerUserId, "{\"nodes\":[{\"id\":\"review\",\"title\":\"Review the change\"}]}", "review");
        UUID deletedId = gateChatStore.resolveOrCreateConversation(
                gateWithDeletedChat, ownerUserId, null, "input");
        jdbcTemplate.update("UPDATE assistant_conversations SET deleted_at = ? WHERE id = ?",
                Timestamp.from(Instant.now()), deletedId);

        Map<UUID, GateChatInfoView> chatInfo = gateChatStore.findChatInfoByGateIds(
                List.of(gateWithChat, gateWithDeletedChat, gateWithoutChat));

        Assertions.assertEquals(1, chatInfo.size());
        GateChatInfoView active = chatInfo.get(gateWithChat);
        Assertions.assertNotNull(active);
        Assertions.assertEquals(activeId, active.conversationId());
        Assertions.assertEquals("Review the change", active.title());
        Assertions.assertNull(chatInfo.get(gateWithDeletedChat));
        Assertions.assertNull(chatInfo.get(gateWithoutChat));
        Assertions.assertEquals(Map.of(), gateChatStore.findChatInfoByGateIds(List.of()));
    }

    private String titleOf(UUID conversationId) {
        return jdbcTemplate.queryForObject(
                "SELECT title FROM assistant_conversations WHERE id = ?",
                String.class, conversationId);
    }

    private int count(String table) {
        Integer c = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return c == null ? 0 : c;
    }
}
