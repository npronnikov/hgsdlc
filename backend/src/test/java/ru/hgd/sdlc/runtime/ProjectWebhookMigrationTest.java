package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import java.sql.DriverManager;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ProjectWebhookMigrationTest {

    @Test
    void clearsGlobalHooksAndDeliveryHistoryBeforeAddingProjectScope() throws Exception {
        UUID firstProject = UUID.randomUUID();
        UUID secondProject = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        UUID oldHook = UUID.randomUUID();
        try (var connection = DriverManager.getConnection("jdbc:h2:mem:project_webhook_migration;MODE=PostgreSQL")) {
            try (var statement = connection.createStatement()) {
                statement.execute("CREATE TABLE projects (id UUID PRIMARY KEY)");
                statement.execute("CREATE TABLE runs (id UUID PRIMARY KEY)");
                statement.execute("CREATE TABLE system_settings (setting_key VARCHAR(128) PRIMARY KEY)");
                statement.execute("CREATE TABLE outbound_hook (id UUID PRIMARY KEY, name VARCHAR(128))");
                statement.execute("CREATE TABLE run_outbound_hook (id UUID, run_id UUID, hook_id UUID)");
                statement.execute("CREATE TABLE outbound_hook_record (id UUID, run_id UUID, hook_id UUID)");
                statement.execute("INSERT INTO projects VALUES ('" + firstProject + "'), ('" + secondProject + "')");
                statement.execute("INSERT INTO runs VALUES ('" + runId + "')");
                statement.execute("INSERT INTO system_settings VALUES ('webhooks.outbound.enabled')");
                statement.execute("INSERT INTO system_settings VALUES ('unrelated.setting')");
                statement.execute("INSERT INTO outbound_hook VALUES ('" + oldHook + "', 'old-hook')");
                statement.execute("INSERT INTO run_outbound_hook VALUES ('" + UUID.randomUUID()
                        + "', '" + runId + "', '" + oldHook + "')");
                statement.execute("INSERT INTO outbound_hook_record VALUES ('" + UUID.randomUUID()
                        + "', '" + runId + "', '" + oldHook + "')");
            }

            ScriptUtils.executeSqlScript(connection,
                    new ClassPathResource("db/changelog/121-project-outbound-webhooks.sql"));

            try (var statement = connection.createStatement()) {
                try (var rows = statement.executeQuery("SELECT count(*) FROM outbound_hook")) {
                    rows.next();
                    assertThat(rows.getInt(1)).isZero();
                }
                try (var rows = statement.executeQuery("SELECT count(*) FROM outbound_hook_record")) {
                    rows.next();
                    assertThat(rows.getInt(1)).isZero();
                }
                try (var rows = statement.executeQuery("SELECT count(*) FROM run_outbound_hook")) {
                    rows.next();
                    assertThat(rows.getInt(1)).isZero();
                }
                try (var rows = statement.executeQuery(
                        "SELECT setting_key FROM system_settings ORDER BY setting_key")) {
                    rows.next();
                    assertThat(rows.getString(1)).isEqualTo("unrelated.setting");
                    assertThat(rows.next()).isFalse();
                }
                try (var rows = statement.executeQuery("SELECT count(*) FROM projects WHERE outbound_webhooks_enabled")) {
                    rows.next();
                    assertThat(rows.getInt(1)).isZero();
                }
                for (UUID projectId : new UUID[]{firstProject, secondProject}) {
                    statement.execute("INSERT INTO outbound_hook "
                            + "(id, project_id, name, display_name, url, method, event, header_name, created_at) "
                            + "VALUES ('" + UUID.randomUUID() + "', '" + projectId
                            + "', 'same-name', 'Same name', 'https://example.test/hook', 'POST', "
                            + "'RUN_COMPLETED', 'Authorization', CURRENT_TIMESTAMP)");
                }
                try (var rows = statement.executeQuery("SELECT count(*) FROM outbound_hook WHERE name = 'same-name'")) {
                    rows.next();
                    assertThat(rows.getInt(1)).isEqualTo(2);
                }
            }
        }
    }
}
