package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.assistant.service.AssistantChatService;
import ru.hgd.sdlc.application.execution.port.out.GateChatStore;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.testing.postgres.TestPostgres;

import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
@ActiveProfiles("test")
@SpringBootTest(classes = ApiApplication.class, properties = {
        "hgsdlc.application.role=api", "hgsdlc.scheduler.enabled=false",
        "hgsdlc.worker.execution-profile-key=cleanup-test"
})
class AssistantCleanupProducerPostgresTest {
    @Container
    static final PostgreSQLContainer<?> DATABASE = TestPostgres.migratedDatabase();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        WorkerSchemaTestDatabase.migrate(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", DATABASE::getUsername);
        registry.add("spring.datasource.password", DATABASE::getPassword);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired AssistantChatService chats;
    @Autowired GateChatStore gates;
    @Autowired SystemSettingStore settings;
    @Autowired PlatformTransactionManager transactions;

    private UUID user;
    private String owner;

    @BeforeEach
    void seedOwner() {
        settings.updateAssistantChatRetentionDays(1, "test");
        user = UUID.randomUUID();
        owner = "chat-owner-" + user;
        jdbc.update("INSERT INTO users (id, username, display_name, created_at) VALUES (?, ?, 'Cleanup test', now())",
                user, owner);
        jdbc.update("""
                INSERT INTO run_workers (worker_id, incarnation_id, endpoint_uri, state, last_heartbeat_at,
                    capacity, workspace_root, execution_profile_key)
                VALUES (?, ?, 'http://127.0.0.1:9', 'UNREACHABLE', now(), 0, ?, 'cleanup-test')
                """, owner, UUID.randomUUID(), root());
    }

    @Test
    void manualDeleteEnqueuesOnAnOfflineOwnerAndRollsBackTogether() {
        UUID id = conversation(owner, "ASSISTANT", null, Instant.now());
        var transaction = new TransactionTemplate(transactions);
        transaction.executeWithoutResult(status -> {
            chats.deleteConversation(id, user);
            assertThat(deleted(id)).isTrue();
            assertThat(pending(id)).containsExactly(expectedPath(id));
            status.setRollbackOnly();
        });

        assertThat(deleted(id)).isFalse();
        assertThat(pending(id)).isEmpty();
        chats.deleteConversation(id, user);
        assertThat(deleted(id)).isTrue();
        assertThat(pending(id)).containsExactly(expectedPath(id));
    }

    @Test
    void retentionPurgesBothKindsAndKeepsRecentChatsAfterLogout() {
        var now = Instant.now();
        var auth = conversation(owner, "ASSISTANT", UUID.randomUUID(), now);
        var retention = conversation(owner, "ASSISTANT", null, now.minus(2, ChronoUnit.DAYS));
        var oldGate = conversation(owner, "GATE", null, now.minus(2, ChronoUnit.DAYS));
        var unplaced = conversation(null, "ASSISTANT", null, now.minus(2, ChronoUnit.DAYS));

        chats.sweepExpiredConversations();
        chats.sweepExpiredConversations();

        assertThat(exists(auth)).isTrue();
        assertThat(deleted(auth)).isFalse();
        assertThat(pending(auth)).isEmpty();
        assertThat(exists(retention)).isFalse();
        assertThat(pending(retention)).containsExactly(expectedPath(retention));
        assertThat(exists(oldGate)).isFalse();
        assertThat(pending(oldGate)).containsExactly(expectedPath(oldGate));
        assertThat(exists(unplaced)).isFalse();
        assertThat(pending(unplaced)).isEmpty();
    }

    @Test
    void updatedRetentionIsReadOnNextSweepIndependentlyOfLogin() {
        assertThat(settings.getAssistantChatRetentionDays()).isEqualTo(1);
        var now = Instant.now();
        var auth = conversation(owner, "ASSISTANT", UUID.randomUUID(), now);
        var retention = conversation(owner, "ASSISTANT", null, now.minus(2, ChronoUnit.DAYS));
        try {
            settings.updateAssistantChatRetentionDays(0, "test");
            chats.sweepExpiredConversations();
            assertThat(exists(auth)).isTrue();
            assertThat(deleted(auth)).isFalse();
            assertThat(deleted(retention)).isFalse();

            settings.updateAssistantChatRetentionDays(1, "test");
            chats.sweepExpiredConversations();
            assertThat(exists(retention)).isFalse();
        } finally {
            settings.updateAssistantChatRetentionDays(1, "test");
        }
    }

    @Test
    void gateCleanupRetainsTheConversationAndItsMessagesAlongsideTheJob() {
        UUID id = conversation(owner, "GATE", null, Instant.now());
        UUID gate = UUID.randomUUID();
        jdbc.update("INSERT INTO gate_conversation_link (gate_id, conversation_id, created_at) VALUES (?, ?, now())", gate, id);
        jdbc.update("""
                INSERT INTO assistant_chat_messages (id, conversation_id, role, content, created_at)
                VALUES (?, ?, 'agent', 'historical text', now())
                """, UUID.randomUUID(), id);

        gates.deleteByGateIds(List.of(gate));

        assertThat(deleted(id)).isTrue();
        assertThat(pending(id)).containsExactly(expectedPath(id));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM gate_conversation_link WHERE gate_id = ?", Integer.class, gate))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT content FROM assistant_chat_messages WHERE conversation_id = ?", String.class, id))
                .isEqualTo("historical text");
    }

    private UUID conversation(String workerId, String kind, UUID session, Instant updated) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO assistant_conversations (id, owner_user_id, conversation_kind, auth_session_id,
                    created_at, updated_at, worker_id, context_key)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, id, user, kind, session, Timestamp.from(updated), Timestamp.from(updated), workerId,
                (kind.equals("ASSISTANT") ? "flow-editor:" : "gate:") + id);
        return id;
    }

    private boolean exists(UUID id) {
        return !jdbc.queryForList("SELECT id FROM assistant_conversations WHERE id = ?", UUID.class, id).isEmpty();
    }

    private boolean deleted(UUID id) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT deleted_at IS NOT NULL FROM assistant_conversations WHERE id = ?", Boolean.class, id));
    }

    private List<String> pending(UUID id) {
        return jdbc.queryForList("""
                SELECT path FROM workspace_cleanup_jobs
                WHERE worker_id = ? AND target_kind = 'ASSISTANT_CONVERSATION' AND target_key = ?
                """, String.class, owner, id.toString());
    }

    private String root() {
        return "/disposable/f9/" + owner;
    }

    private String expectedPath(UUID id) {
        return Path.of(root(), "assistant", id.toString()).toString();
    }
}
