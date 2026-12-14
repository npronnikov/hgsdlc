package ru.hgd.sdlc.application.settings;

import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocalGitIdentityMigrationTest {
    private static final String CHANGELOG = "db/changelog/110-rename-local-git-identity-keys.sql";
    private static final Instant OLD_UPDATED_AT = Instant.parse("2024-02-03T04:05:06Z");
    private static final Instant NEW_UPDATED_AT = Instant.parse("2025-06-07T08:09:10Z");

    @Test
    void oldNameAndEmailKeepValuesAndAuditFields() throws Exception {
        try (Connection connection = newDatabase()) {
            insert(connection, "catalog.local_git.username", "Saved Git Name", OLD_UPDATED_AT, "operator-1");
            insert(connection, "catalog.local_git.email", "saved@example.com", OLD_UPDATED_AT, null);

            migrate(connection);

            assertSetting(connection, "git.local_identity.name", "Saved Git Name", OLD_UPDATED_AT, "operator-1");
            assertSetting(connection, "git.local_identity.email", "saved@example.com", OLD_UPDATED_AT, null);
            assertMissing(connection, "catalog.local_git.username");
            assertMissing(connection, "catalog.local_git.email");
        }
    }

    @Test
    void existingNewKeysWinAndOldKeysAreRemoved() throws Exception {
        try (Connection connection = newDatabase()) {
            insert(connection, "catalog.local_git.username", "Old Name", OLD_UPDATED_AT, "old-operator");
            insert(connection, "catalog.local_git.email", "old@example.com", OLD_UPDATED_AT, "old-operator");
            insert(connection, "git.local_identity.name", "New Name", NEW_UPDATED_AT, "new-operator");
            insert(connection, "git.local_identity.email", "new@example.com", NEW_UPDATED_AT, "new-operator");

            migrate(connection);

            assertSetting(connection, "git.local_identity.name", "New Name", NEW_UPDATED_AT, "new-operator");
            assertSetting(connection, "git.local_identity.email", "new@example.com", NEW_UPDATED_AT, "new-operator");
            assertMissing(connection, "catalog.local_git.username");
            assertMissing(connection, "catalog.local_git.email");
        }
    }

    private Connection newDatabase() throws Exception {
        Connection connection = DriverManager.getConnection(
                "jdbc:h2:mem:git_identity_" + UUID.randomUUID() + ";MODE=PostgreSQL", "sa", "");
        try (var statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE system_settings (
                        setting_key VARCHAR(128) PRIMARY KEY,
                        setting_value TEXT NOT NULL,
                        updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
                        updated_by VARCHAR(128)
                    )
                    """);
        }
        return connection;
    }

    private void insert(Connection connection, String key, String value, Instant updatedAt, String updatedBy) throws Exception {
        try (var statement = connection.prepareStatement("""
                INSERT INTO system_settings (setting_key, setting_value, updated_at, updated_by)
                VALUES (?, ?, ?, ?)
                """)) {
            statement.setString(1, key);
            statement.setString(2, value);
            statement.setObject(3, updatedAt);
            statement.setString(4, updatedBy);
            statement.executeUpdate();
        }
    }

    private void migrate(Connection connection) throws Exception {
        var database = DatabaseFactory.getInstance()
                .findCorrectDatabaseImplementation(new JdbcConnection(connection));
        try (var resources = new ClassLoaderResourceAccessor()) {
            new Liquibase(CHANGELOG, resources, database).update(new Contexts(), new LabelExpression());
        }
    }

    private void assertSetting(Connection connection, String key, String value, Instant updatedAt, String updatedBy) throws Exception {
        try (var statement = connection.prepareStatement("""
                SELECT setting_value, updated_at, updated_by FROM system_settings WHERE setting_key = ?
                """)) {
            statement.setString(1, key);
            try (var result = statement.executeQuery()) {
                assertTrue(result.next());
                assertEquals(value, result.getString(1));
                assertEquals(updatedAt, result.getTimestamp(2).toInstant());
                assertEquals(updatedBy, result.getString(3));
                assertFalse(result.next());
            }
        }
    }

    private void assertMissing(Connection connection, String key) throws Exception {
        try (var statement = connection.prepareStatement("SELECT 1 FROM system_settings WHERE setting_key = ?")) {
            statement.setString(1, key);
            try (var result = statement.executeQuery()) {
                assertFalse(result.next());
            }
        }
    }
}
