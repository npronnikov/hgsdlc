package ru.hgd.sdlc.benchmark;

import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import liquibase.resource.CompositeResourceAccessor;
import liquibase.resource.DirectoryResourceAccessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Opt-in against a disposable PostgreSQL database supplied by BENCHMARK_POSTGRES_JDBC_URL. */
class BenchmarkMigrationPostgresTest {
    @TempDir Path temp;

    @Test
    @EnabledIfEnvironmentVariable(named = "BENCHMARK_POSTGRES_JDBC_URL", matches = ".+")
    void clearsOldBenchmarkProtectionAndKeepsTheNewRunGuards() throws Exception {
        String url = System.getenv("BENCHMARK_POSTGRES_JDBC_URL");
        String user = System.getenv().getOrDefault("BENCHMARK_POSTGRES_USER", "hgsdlc");
        String password = System.getenv().getOrDefault("BENCHMARK_POSTGRES_PASSWORD", "hgsdlc");
        String master;
        try (var stream = getClass().getClassLoader().getResourceAsStream("db/changelog/db.changelog-master.yaml")) {
            master = new String(stream.readAllBytes());
        }
        String before = master;
        for (int number = 127; number <= 132; number++) {
            String filename = switch (number) {
                case 127 -> "127-benchmark-run-protection.sql";
                case 128 -> "128-benchmark-rebuild.sql";
                case 129 -> "129-benchmark-dispatch-lease.sql";
                case 130 -> "130-benchmark-retire-legacy.sql";
                case 131 -> "131-run-purge-audit.sql";
                default -> "132-benchmark-definitions.sql";
            };
            before = before.replace("  - include:\n      file: db/changelog/" + filename + "\n", "");
        }
        Files.writeString(temp.resolve("pre127.yaml"), before);
        String pre132 = master.replace("  - include:\n      file: db/changelog/132-benchmark-definitions.sql\n", "");
        Files.writeString(temp.resolve("pre132.yaml"), pre132);
        try (var connection = DriverManager.getConnection(url, user, password);
             var resources = new CompositeResourceAccessor(
                     new DirectoryResourceAccessor(temp), new ClassLoaderResourceAccessor())) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            new Liquibase("pre127.yaml", resources, database).update(new Contexts());
            UUID legacyRun = UUID.randomUUID();
            UUID legacySuite = UUID.randomUUID();
            try (var statement = connection.createStatement()) {
                statement.executeUpdate("INSERT INTO runs(id,project_id,target_branch,flow_canonical_name,flow_snapshot_json,status,current_node_id,feature_request,created_by,created_at,work_branch,gate_mode,launch_source) VALUES ('"
                        + legacyRun + "','" + UUID.randomUUID() + "','main','legacy@1','{}','COMPLETED','done','legacy','test',now(),'work','REQUIRE_ALL_GATES','BENCHMARK')");
                statement.executeUpdate("INSERT INTO benchmark_suites(id,name,status,gates,created_by,created_at,config_json) VALUES ('"
                        + legacySuite + "','old','COMPLETED','MANUAL','test',now(),'{}')");
            }
            new Liquibase("pre132.yaml", resources, database).update(new Contexts());
            UUID protectedSource = UUID.randomUUID();
            try (var statement = connection.createStatement()) {
                statement.executeUpdate("INSERT INTO runs(id,project_id,target_branch,flow_canonical_name,flow_snapshot_json,status,current_node_id,feature_request,created_by,created_at,work_branch,gate_mode,launch_source,benchmark_protected) VALUES ('"
                        + protectedSource + "','" + UUID.randomUUID() + "','main','source@1','{}','COMPLETED','done','source','test',now(),'source-work','REQUIRE_ALL_GATES','PRODUCT_UI',true)");
            }
            new Liquibase("db/changelog/db.changelog-master.yaml", resources, database).update(new Contexts());
            connection.commit();
            try (var statement = connection.createStatement()) {
                try (var rows = statement.executeQuery("SELECT benchmark_protected FROM runs WHERE id='" + legacyRun + "'")) {
                    assertTrue(rows.next());
                    assertFalse(rows.getBoolean(1));
                }
                try (var rows = statement.executeQuery("SELECT benchmark_protected FROM runs WHERE id='" + protectedSource + "'")) {
                    assertTrue(rows.next());
                    assertFalse(rows.getBoolean(1));
                }
                try (var rows = statement.executeQuery("SELECT COUNT(*) FROM information_schema.tables WHERE table_name='benchmark_suites'")) {
                    rows.next(); assertEquals(0, rows.getInt(1));
                }
                assertEquals(1, statement.executeUpdate("DELETE FROM runs WHERE id='" + legacyRun + "'"));
            }
            UUID newProtectedSource = UUID.randomUUID();
            connection.setAutoCommit(false);
            try (var statement = connection.createStatement()) {
                statement.executeUpdate("INSERT INTO runs(id,project_id,target_branch,flow_canonical_name,flow_snapshot_json,status,current_node_id,feature_request,created_by,created_at,work_branch,gate_mode,launch_source,benchmark_protected) VALUES ('"
                        + newProtectedSource + "','" + UUID.randomUUID() + "','main','source@1','{}','COMPLETED','done','source','test',now(),'source-new','REQUIRE_ALL_GATES','PRODUCT_UI',true)");
                connection.commit();
                assertThrows(SQLException.class, () -> statement.executeUpdate(
                        "UPDATE runs SET feature_request='changed' WHERE id='" + newProtectedSource + "'"));
                connection.rollback();
                statement.execute("SET LOCAL hgsdlc.allow_benchmark_purge = 'true'");
                assertEquals(1, statement.executeUpdate("DELETE FROM runs WHERE id='" + newProtectedSource + "'"));
            }
            connection.commit();
            try (var statement = connection.createStatement();
                 var rows = statement.executeQuery("SELECT id FROM runs WHERE id='" + newProtectedSource + "'")) {
                assertFalse(rows.next());
            }
        }
    }
}
