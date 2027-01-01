package ru.hgd.sdlc.runtime;

import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import liquibase.resource.CompositeResourceAccessor;
import liquibase.resource.DirectoryResourceAccessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

abstract class AssistantPersonalChatMigrationContracts {
    private static final String MASTER = "db/changelog/db.changelog-master.yaml";
    private static final String PERSONAL_INCLUDE = "  - include:\n      file: db/changelog/168-assistant-personal-chat.sql";

    @TempDir Path temp;

    abstract DriverManagerDataSource datasource();

    @Test
    void keepsOnePrivateTranscriptPerPageAndOwnerAndQuarantinesSharedOrAmbiguousHistory() throws Exception {
        String master;
        try (var input = getClass().getClassLoader().getResourceAsStream(MASTER)) {
            assertThat(input).isNotNull();
            master = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertThat(master).contains(PERSONAL_INCLUDE);
        Files.writeString(temp.resolve("before-personal.yaml"), master.substring(0, master.indexOf(PERSONAL_INCLUDE)));
        var ds = datasource();
        migrate(ds, "before-personal.yaml");
        var jdbc = new JdbcTemplate(ds);
        UUID first = user(jdbc);
        UUID other = user(jdbc);
        UUID gate = UUID.randomUUID();
        String page = "screen:OVERVIEW";
        UUID latest = chat(jdbc, first, 3, 2, "ASSISTANT", page);
        chat(jdbc, first, 2, 2, "ASSISTANT", "overview");
        chat(jdbc, first, 4, 1, "ASSISTANT", page);
        UUID independent = chat(jdbc, other, 5, 1, "ASSISTANT", page);
        UUID shared = chat(jdbc, first, 6, 3, "GATE", null);
        chat(jdbc, first, 7, 3, "ASSISTANT", "gate:" + gate);
        chat(jdbc, first, 8, 3, "ASSISTANT", null);
        chat(jdbc, first, 9, 3, "ASSISTANT", "benchmark:new");
        chat(jdbc, first, 10, 3, "ASSISTANT", "screen:FLOW_EDITOR");
        UUID deleted = chat(jdbc, first, 11, 4, "ASSISTANT", page);
        jdbc.update("UPDATE assistant_conversations SET deleted_at = CURRENT_TIMESTAMP WHERE id = ?", deleted);
        jdbc.update("""
                INSERT INTO assistant_chat_messages(id, conversation_id, role, content, created_at)
                SELECT id, id, 'user', 'preserve this history', created_at FROM assistant_conversations
                """);
        jdbc.update("""
                INSERT INTO gate_conversation_link(gate_id, conversation_id, created_at)
                VALUES (?, ?, CURRENT_TIMESTAMP), (?, ?, CURRENT_TIMESTAMP)
                """, gate, shared, UUID.randomUUID(), shared);

        migrate(ds, MASTER);
        assertThat(jdbc.queryForList("""
                SELECT id FROM assistant_conversations
                WHERE deleted_at IS NULL AND active_context_key = ? AND new_session_at IS NOT NULL
                """, UUID.class, page)).containsExactlyInAnyOrder(latest, independent);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM assistant_conversations
                WHERE deleted_at IS NOT NULL AND active_context_key IS NULL AND new_session_at IS NULL
                """, Integer.class)).isEqualTo(8);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assistant_chat_messages", Integer.class)).isEqualTo(10);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assistant_conversations WHERE auth_session_id IS NOT NULL",
                Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assistant_agent_sessions", Integer.class)).isZero();
        assertThatThrownBy(() -> chat(jdbc, first, 12, 5, "ASSISTANT", page))
                .isInstanceOf(DataIntegrityViolationException.class);
        jdbc.update("UPDATE assistant_conversations SET deleted_at = CURRENT_TIMESTAMP WHERE id = ?", latest);
        chat(jdbc, first, 12, 5, "ASSISTANT", page);
        UUID firstGate = chat(jdbc, first, 13, 6, "GATE", "gate:" + gate);
        UUID otherGate = chat(jdbc, other, 14, 6, "GATE", "gate:" + gate);
        jdbc.update("""
                INSERT INTO gate_conversation_link(gate_id, conversation_id, created_at)
                VALUES (?, ?, CURRENT_TIMESTAMP), (?, ?, CURRENT_TIMESTAMP)
                """, gate, firstGate, gate, otherGate);
        assertThat(jdbc.queryForList("""
                SELECT c.id FROM assistant_conversations c JOIN gate_conversation_link l ON l.conversation_id = c.id
                WHERE l.gate_id = ? AND c.deleted_at IS NULL
                """, UUID.class, gate)).containsExactlyInAnyOrder(firstGate, otherGate);
    }

    private UUID user(JdbcTemplate jdbc) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO users(id, username, display_name, created_at) VALUES (?, ?, 'Reviewer', CURRENT_TIMESTAMP)",
                id, "migration-" + id);
        return id;
    }

    private UUID chat(JdbcTemplate jdbc, UUID owner, int index, int second, String kind, String page) {
        UUID id = new UUID(0, index);
        jdbc.update("""
                INSERT INTO assistant_conversations
                  (id, owner_user_id, conversation_kind, context_key, auth_session_id, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP, ?)
                """, id, owner, kind, page, UUID.randomUUID(), Timestamp.valueOf("2026-01-01 10:00:0" + second));
        return id;
    }

    private void migrate(DriverManagerDataSource ds, String changelog) throws Exception {
        try (var connection = ds.getConnection(); var resources = new CompositeResourceAccessor(
                new DirectoryResourceAccessor(temp), new ClassLoaderResourceAccessor())) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            new Liquibase(changelog, resources, database).update(new Contexts());
        }
    }
}
