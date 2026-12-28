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
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

abstract class GateVisualReviewMigrationContracts {
    private static final String MASTER = "db/changelog/db.changelog-master.yaml";
    private static final String VISUAL_INCLUDE = "  - include:\n      file: db/changelog/165-visual-gate-review-comments.sql\n";

    @TempDir
    Path temp;

    abstract DriverManagerDataSource datasource();

    @Test
    void upgradesExistingCommentsWithOneNullableVisualColumnAndPreservesLegacyContexts() throws Exception {
        String master;
        try (var input = getClass().getClassLoader().getResourceAsStream(MASTER)) {
            assertThat(input).isNotNull();
            master = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertThat(master).contains(VISUAL_INCLUDE);
        Files.writeString(temp.resolve("before-visual.yaml"), master.substring(0, master.indexOf(VISUAL_INCLUDE)));
        var ds = datasource();
        migrate(ds, "before-visual.yaml");
        var jdbc = new JdbcTemplate(ds);
        var columnsBefore = columns(jdbc);
        UUID gate = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO gate_instances(id, run_id, node_execution_id, node_id, gate_kind, status, opened_at)
                VALUES (?, ?, ?, 'review', 'HUMAN_APPROVAL', 'APPROVED', CURRENT_TIMESTAMP)
                """, gate, UUID.randomUUID(), UUID.randomUUID());
        UUID general = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO gate_review_comments(id, gate_id, author_user_id, author_username, author_role,
                    context_type, body, created_at, client_request_id)
                VALUES (?, ?, ?, 'legacy', 'QA', 'GENERAL', 'general', CURRENT_TIMESTAMP, ?)
                """, general, gate, UUID.randomUUID(), UUID.randomUUID());
        UUID code = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO gate_review_comments(id, gate_id, author_user_id, author_username, author_role,
                    context_type, repository_alias, file_path, diff_side, base_sha, head_sha,
                    start_line, start_column, end_line, end_column, selected_text, body, created_at, client_request_id)
                VALUES (?, ?, ?, 'legacy', 'QA', 'CODE', 'main', 'code.java', 'HEAD', ?, ?, 1, 1, 1, 2, 'X', 'code', CURRENT_TIMESTAMP, ?)
                """, code, gate, UUID.randomUUID(), "a".repeat(40), "b".repeat(40), UUID.randomUUID());
        UUID artifact = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO gate_review_comments(id, gate_id, author_user_id, author_username, author_role,
                    context_type, artifact_path, artifact_content_sha256,
                    start_line, start_column, end_line, end_column, selected_text, body, created_at, client_request_id)
                VALUES (?, ?, ?, 'legacy', 'QA', 'RUN_ARTIFACT', 'prd.md', ?, 1, 1, 1, 2, 'X', 'artifact', CURRENT_TIMESTAMP, ?)
                """, artifact, gate, UUID.randomUUID(), "c".repeat(64), UUID.randomUUID());

        Files.writeString(temp.resolve("visual-v1.yaml"), master.substring(0, master.indexOf("  - include:\n      file: db/changelog/166-visual-gate-review-sources.sql")));
        migrate(ds, "visual-v1.yaml");
        var expectedColumns = new ArrayList<>(columnsBefore);
        expectedColumns.add("visual_context_json");
        assertThat(columns(jdbc)).containsExactlyInAnyOrderElementsOf(expectedColumns);
        assertThat(jdbc.queryForObject("""
                SELECT is_nullable FROM information_schema.columns WHERE LOWER(table_schema)='public'
                    AND LOWER(table_name)='gate_review_comments' AND LOWER(column_name)='visual_context_json'
                """, String.class)).isEqualTo("YES");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM gate_review_comments WHERE visual_context_json IS NULL", Integer.class))
                .isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT selected_text FROM gate_review_comments WHERE id = ?", String.class, code)).isEqualTo("X");
        assertThat(jdbc.queryForObject("SELECT artifact_content_sha256 FROM gate_review_comments WHERE id = ?", String.class, artifact))
                .isEqualTo("c".repeat(64));
        for (UUID id : List.of(general, code, artifact)) {
            assertThatThrownBy(() -> jdbc.update("UPDATE gate_review_comments SET visual_context_json = ? WHERE id = ?", "{}", id))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }

        UUID visual = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO gate_review_comments(id, gate_id, author_user_id, author_username, author_role,
                    context_type, artifact_path, artifact_content_sha256, producer_node_id, producer_node_execution_id,
                    producer_attempt_no, body, created_at, client_request_id, visual_context_json)
                VALUES (?, ?, ?, 'reviewer', 'PRODUCT_OWNER', 'VISUAL', 'review/main.html', ?, 'producer', ?, 1,
                    'visual', CURRENT_TIMESTAMP, ?, ?)
                """, visual, gate, UUID.randomUUID(), "d".repeat(64), UUID.randomUUID(), UUID.randomUUID(),
                "{\"element_id\":\"heading\"}");
        assertThat(jdbc.queryForObject("SELECT visual_context_json FROM gate_review_comments WHERE id = ?", String.class, visual))
                .isEqualTo("{\"element_id\":\"heading\"}");
        assertThatThrownBy(() -> jdbc.update("UPDATE gate_review_comments SET visual_context_json = NULL WHERE id = ?", visual))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE gate_review_comments SET producer_node_execution_id = NULL WHERE id = ?", visual))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE gate_review_comments SET start_line = 1 WHERE id = ?", visual))
                .isInstanceOf(DataIntegrityViolationException.class);
        // Preserve the applied v1 changeset checksum and rows, then widen the source constraint.
        migrate(ds, MASTER);
        assertThat(jdbc.queryForObject("SELECT visual_context_json FROM gate_review_comments WHERE id = ?", String.class, visual))
                .isEqualTo("{\"element_id\":\"heading\"}");
        UUID gitVisual = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO gate_review_comments(id, gate_id, author_user_id, author_username, author_role,
                    context_type, repository_alias, file_path, diff_side, base_sha, head_sha,
                    body, created_at, client_request_id, visual_context_json)
                VALUES (?, ?, ?, 'reviewer', 'PRODUCT_OWNER', 'VISUAL', 'main', 'index.html', 'HEAD', ?, ?,
                    'visual', CURRENT_TIMESTAMP, ?, ?)
                """, gitVisual, gate, UUID.randomUUID(), "a".repeat(40), "b".repeat(40), UUID.randomUUID(),
                "{\"element_path\":\"0\"}");
        assertThatThrownBy(() -> jdbc.update("UPDATE gate_review_comments SET artifact_path = 'other.html' WHERE id = ?", gitVisual))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE gate_review_comments SET diff_side = NULL WHERE id = ?", gitVisual))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE gate_review_comments SET start_line = 1 WHERE id = ?", gitVisual))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.queryForObject("SELECT context_type FROM gate_review_comments WHERE id = ?", String.class, gitVisual)).isEqualTo("VISUAL");
        jdbc.update("DELETE FROM gate_instances WHERE id = ?", gate);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM gate_review_comments", Integer.class)).isZero();
    }

    private void migrate(DriverManagerDataSource ds, String changelog) throws Exception {
        try (var connection = ds.getConnection(); var resources = new CompositeResourceAccessor(
                new DirectoryResourceAccessor(temp), new ClassLoaderResourceAccessor())) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            new Liquibase(changelog, resources, database).update(new Contexts());
        }
    }

    private List<String> columns(JdbcTemplate jdbc) {
        return jdbc.queryForList("""
                SELECT LOWER(column_name) FROM information_schema.columns
                WHERE LOWER(table_schema)='public' AND LOWER(table_name)='gate_review_comments'
                """, String.class);
    }
}
