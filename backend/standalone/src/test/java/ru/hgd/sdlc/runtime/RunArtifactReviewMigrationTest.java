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
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class RunArtifactReviewMigrationTest {
    @TempDir Path tempDir;
    private static final String BEFORE_CLUSTER = "db/changelog/db.changelog-before-cluster.yaml";

    @Test void h2UpgradePreservesHistoryAndEnforcesThreeDisjointContexts() throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:h2:mem:artifact_upgrade_" + UUID.randomUUID() + ";MODE=PostgreSQL", "sa", "")) {
            upgrade(connection);
        }
    }

    @Test void postgresUpgradePreservesHistoryAndEnforcesThreeDisjointContexts() throws Exception {
        assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "Docker unavailable");
        try (var postgres = new PostgreSQLContainer<>("postgres:16-alpine")) {
            postgres.start();
            try (var connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())) {
                upgrade(connection);
            }
        }
    }

    private void upgrade(Connection connection) throws Exception {
        String master;
        try (var resource = getClass().getClassLoader().getResourceAsStream(BEFORE_CLUSTER)) {
            master = new String(resource.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        String artifactReview = "  - include:\n      file: db/changelog/136-run-artifact-review-comments.sql\n";
        assertTrue(master.contains(artifactReview));
        Files.writeString(tempDir.resolve("before136.yaml"), master.replace(artifactReview, ""));
        var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
        try (var resources = new CompositeResourceAccessor(new DirectoryResourceAccessor(tempDir), new ClassLoaderResourceAccessor())) {
            new Liquibase("before136.yaml", resources, database).update(new Contexts());
            String gate = UUID.randomUUID().toString();
            String code = UUID.randomUUID().toString();
            String general = UUID.randomUUID().toString();
            try (var statement = connection.createStatement()) {
                statement.executeUpdate("INSERT INTO gate_instances(id,run_id,node_execution_id,node_id,gate_kind,status,opened_at) VALUES ('" + gate + "','" + UUID.randomUUID() + "','" + UUID.randomUUID() + "','review','HUMAN_APPROVAL','AWAITING_ASSIGNEE_DECISION',CURRENT_TIMESTAMP)");
                String prefix = "INSERT INTO gate_review_comments(id,gate_id,author_user_id,author_username,author_role,body,created_at,client_request_id";
                java.util.function.Supplier<String> common = () -> "','" + gate + "','" + UUID.randomUUID() + "','author','QA','feedback',CURRENT_TIMESTAMP,'" + UUID.randomUUID();
                statement.executeUpdate(prefix + ",repository_alias,file_path,diff_side,base_sha,head_sha,start_line,start_column,end_line,end_column,selected_text) VALUES ('" + code + common.get() + "','main','code.txt','HEAD','" + "a".repeat(40) + "','" + "b".repeat(40) + "',1,1,1,5,'code')");
                statement.executeUpdate(prefix + ") VALUES ('" + general + common.get() + "')");
                statement.executeUpdate("INSERT INTO gate_review_replies(id,gate_id,root_comment_id,author_user_id,author_username,author_role,body,created_at,client_request_id) VALUES ('" + UUID.randomUUID() + "','" + gate + "','" + code + "','" + UUID.randomUUID() + "','reply-author','SA','saved reply',CURRENT_TIMESTAMP,'" + UUID.randomUUID() + "')");
                new Liquibase(BEFORE_CLUSTER, resources, database).update(new Contexts());
                connection.setAutoCommit(true);
                try (var rows = statement.executeQuery("SELECT context_type,selected_text FROM gate_review_comments WHERE id='" + code + "'")) {
                    assertTrue(rows.next()); assertEquals("CODE", rows.getString(1)); assertEquals("code", rows.getString(2));
                }
                try (var rows = statement.executeQuery("SELECT context_type FROM gate_review_comments WHERE id='" + general + "'")) {
                    assertTrue(rows.next()); assertEquals("GENERAL", rows.getString(1));
                }
                try (var rows = statement.executeQuery("SELECT body FROM gate_review_replies WHERE root_comment_id='" + code + "'")) {
                    assertTrue(rows.next()); assertEquals("saved reply", rows.getString(1));
                }
                statement.executeUpdate(prefix + ",context_type,artifact_path,artifact_content_sha256,start_line,start_column,end_line,end_column,selected_text) VALUES ('" + UUID.randomUUID() + common.get() + "','RUN_ARTIFACT','.hgsdlc/report.md','" + "c".repeat(64) + "',1,1,1,5,'text')");
                assertThrows(java.sql.SQLException.class, () -> statement.executeUpdate("UPDATE gate_review_comments SET artifact_path='.hgsdlc/mixed' WHERE id='" + code + "'"));
                assertThrows(java.sql.SQLException.class, () -> statement.executeUpdate("UPDATE gate_review_comments SET start_line=1 WHERE id='" + general + "'"));
                assertThrows(java.sql.SQLException.class, () -> statement.executeUpdate("UPDATE gate_review_comments SET artifact_content_sha256=NULL WHERE context_type='RUN_ARTIFACT'"));
            }
        }
    }
}
