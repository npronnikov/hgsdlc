package ru.hgd.sdlc.externalgate;

import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import liquibase.resource.CompositeResourceAccessor;
import liquibase.resource.DirectoryResourceAccessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ExternalAdapterProjectMigrationPostgresTest {
    private static final String MASTER = "db/changelog/db.changelog-master.yaml";
    private static final String BEFORE = "db/changelog/external-gate-pre115-master.yaml";
    @TempDir Path tempDir;

    @Test
    void perAttemptUpgradePreservesPopulatedLegacyRowsOnPostgres() throws Exception {
        String master;
        try (var input = getClass().getClassLoader().getResourceAsStream("db/changelog/db.changelog-before-cluster.yaml")) {
            assertThat(input).isNotNull();
            master = new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        String include = "  - include:\n      file: db/changelog/123-per-attempt-checkpoints.sql\n";
        assertThat(master).contains(include);
        Files.writeString(tempDir.resolve("pre123.yaml"), master.replace(include, ""));
        withPostgres(connection -> {
            var db = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (var resources = new CompositeResourceAccessor(
                    new DirectoryResourceAccessor(tempDir), new ClassLoaderResourceAccessor())) {
                new Liquibase("pre123.yaml", resources, db).update(new Contexts());
                UUID runId = UUID.randomUUID();
                UUID attemptId = UUID.randomUUID();
                UUID artifactId = UUID.randomUUID();
                try (Statement st = connection.createStatement()) {
                    st.executeUpdate("INSERT INTO runs(id, project_id, target_branch, flow_canonical_name, "
                            + "flow_snapshot_json, status, current_node_id, feature_request, created_by, "
                            + "created_at, work_branch, gate_mode, launch_source) VALUES ('" + runId
                            + "','" + UUID.randomUUID() + "','main','legacy-flow','{}','FAILED','step',"
                            + "'old request','test',now(),'work','REQUIRE_ALL_GATES','RUN_CONSOLE')");
                    st.executeUpdate("INSERT INTO node_executions(id, run_id, node_id, node_kind, attempt_no, "
                            + "status, started_at, pre_attempt_sha, checkpoint_ref) VALUES ('" + attemptId
                            + "','" + runId + "','step','ai',2,'FAILED',now(),'legacy-sha',"
                            + "'refs/hgdlc/checkpoints/legacy/base')");
                    st.executeUpdate("INSERT INTO artifact_versions(id, run_id, node_id, artifact_key, path, "
                            + "scope, kind, created_at, version_no) VALUES ('" + artifactId + "','" + runId
                            + "','step','file','legacy.md','run','file',now(),7)");
                }
                new Liquibase(MASTER, resources, db).update(new Contexts());
                try (Statement st = connection.createStatement(); ResultSet rows = st.executeQuery(
                        "SELECT status, current_node_id, checkpoint_mode FROM runs WHERE id='" + runId + "'")) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getString(1)).isEqualTo("FAILED");
                    assertThat(rows.getString(2)).isEqualTo("step");
                    assertThat(rows.getString(3)).isNull();
                }
                try (Statement st = connection.createStatement(); ResultSet rows = st.executeQuery(
                        "SELECT status, attempt_no, pre_attempt_sha, checkpoint_ref, current_line "
                                + "FROM node_executions WHERE id='" + attemptId + "'")) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getString(1)).isEqualTo("FAILED");
                    assertThat(rows.getInt(2)).isEqualTo(2);
                    assertThat(rows.getString(3)).isEqualTo("legacy-sha");
                    assertThat(rows.getString(4)).endsWith("/base");
                    assertThat(rows.getObject(5)).isNull();
                }
                try (Statement st = connection.createStatement(); ResultSet rows = st.executeQuery(
                        "SELECT path, version_no, node_execution_id, identity_key FROM artifact_versions "
                                + "WHERE id='" + artifactId + "'")) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getString(1)).isEqualTo("legacy.md");
                    assertThat(rows.getInt(2)).isEqualTo(7);
                    assertThat(rows.getObject(3)).isNull();
                    assertThat(rows.getString(4)).isEqualTo("legacy");
                }
            }
        });
    }

    @Test
    void freshPostgresAppliesCurrentSchemaAndReapplyIsIdempotent() throws Exception {
        withPostgres(connection -> {
            migrate(connection, MASTER);
            migrate(connection, MASTER);
            assertThat(columnNullable(connection, "external_adapter_config", "project_id")).isEqualTo("NO");
            assertThat(columnNullable(connection, "run_schedules", "external_gate_bindings_json")).isEqualTo("YES");
            assertThat(columnNullable(connection, "run_schedules", "last_launch_error_code")).isEqualTo("YES");
            assertThat(columnNullable(connection, "external_adapter_config", "deleted_at")).isEqualTo("YES");
            assertThat(columnNullable(connection, "external_adapter_config", "active_display_name")).isEqualTo("YES");
            assertThat(columnNullable(connection, "runs", "external_gate_retry_reserved_at")).isEqualTo("YES");
            assertThat(columnNullable(connection, "runs", "checkpoint_mode")).isEqualTo("YES");
            assertThat(columnNullable(connection, "node_executions", "current_line")).isEqualTo("YES");
            assertThat(columnNullable(connection, "artifact_versions", "node_execution_id")).isEqualTo("YES");
            assertThat(columnNullable(connection, "artifact_versions", "identity_key")).isEqualTo("NO");
            assertThat(hasForeignKey(connection, "run_external_gate_binding", "fk_external_gate_binding_run")).isTrue();
            assertThat(hasForeignKey(connection, "external_gate_execution", "fk_external_gate_execution_run")).isTrue();
            assertThat(hasForeignKey(connection, "run_external_gate_binding", "run_external_gate_binding_adapter_id_fkey")).isTrue();
        });
    }

    @Test
    void preReleaseRowsAreRemovedBeforeProjectNotNullAndNewConstraintsWork() throws Exception {
        withPostgres(connection -> {
            migrate(connection, BEFORE);
            try (Statement st = connection.createStatement()) {
                st.executeUpdate("INSERT INTO external_gate_secrets(id,ciphertext,created_at) VALUES ('00000000-0000-0000-0000-000000000011','encrypted',now())");
                st.executeUpdate("INSERT INTO external_adapter_config(id,team_id,provider_type,display_name,config_yaml,config_sha256,secret_ref,status,created_at,updated_at) VALUES ('jenkins@legacy','00000000-0000-0000-0000-000000000001','jenkins','Legacy','x','sha','secret','ACTIVE',now(),now())");
                st.executeUpdate("INSERT INTO run_external_gate_binding(id,run_id,node_id,adapter_id,config_yaml,config_sha256,binding_source,bound_at) VALUES ('00000000-0000-0000-0000-000000000012','00000000-0000-0000-0000-000000000013','gate','jenkins@legacy','x','sha','AUTO_SINGLE',now())");
                st.executeUpdate("INSERT INTO external_gate_execution(id,run_id,node_execution_id,node_id,binding_id,adapter_id,provider_type,completion_mode,status,deadline_at,started_at,updated_at) VALUES ('00000000-0000-0000-0000-000000000014','00000000-0000-0000-0000-000000000013','00000000-0000-0000-0000-000000000015','gate','00000000-0000-0000-0000-000000000012','jenkins@legacy','jenkins','POLLING','WAITING',now(),now(),now())");
            }
            migrate(connection, MASTER);
            connection.commit();
            connection.setAutoCommit(true);
            for (String table : new String[]{"external_gate_execution", "run_external_gate_binding",
                    "external_adapter_config", "external_gate_secrets"}) {
                assertThat(count(connection, table)).isZero();
            }
            assertThat(columnNullable(connection, "external_adapter_config", "project_id")).isEqualTo("NO");
            UUID first = UUID.randomUUID();
            UUID second = UUID.randomUUID();
            try (Statement st = connection.createStatement()) {
                for (UUID id : new UUID[]{first, second}) {
                    st.executeUpdate("INSERT INTO projects(id,name,status,created_at,updated_at,team_id) VALUES ('" + id + "','P','ACTIVE',now(),now(),'00000000-0000-0000-0000-000000000001')");
                }
                insertAdapter(st, "jenkins@11111111111111111111111111111111", first, "Shared");
                insertAdapter(st, "jenkins@22222222222222222222222222222222", second, "Shared");
                assertThatThrownBy(() -> insertAdapter(st, "jenkins@33333333333333333333333333333333", first, "Shared"))
                        .hasMessageContaining("uq_external_adapter_active_name");
                st.executeUpdate("UPDATE external_adapter_config SET deleted_at=now(), active_display_name=NULL "
                        + "WHERE id='jenkins@11111111111111111111111111111111'");
                insertAdapter(st, "jenkins@33333333333333333333333333333333", first, "Shared");
                assertThatThrownBy(() -> insertAdapter(st, "jenkins@44444444444444444444444444444444", UUID.randomUUID(), "Other"))
                        .hasMessageContaining("foreign key");
            }
            migrate(connection, MASTER);
        });
    }

    @Test
    void orphanGateRowsFromEarlierRunPurgeAreRemovedBeforeAddingRunForeignKeys() throws Exception {
        withPostgres(connection -> {
            migrate(connection, BEFORE);
            migrate(connection, "db/changelog/115-external-adapter-project-scope.sql");
            migrate(connection, "db/changelog/116-external-gate-callback-token.sql");
            UUID projectId = UUID.randomUUID();
            UUID runId = UUID.randomUUID();
            UUID bindingId = UUID.randomUUID();
            UUID executionId = UUID.randomUUID();
            try (Statement st = connection.createStatement()) {
                st.executeUpdate("INSERT INTO projects(id,name,status,created_at,updated_at,team_id) VALUES ('"
                        + projectId + "','P','ACTIVE',now(),now(),'00000000-0000-0000-0000-000000000001')");
                st.executeUpdate("INSERT INTO external_adapter_config(id,project_id,provider_type,display_name,"
                        + "config_yaml,config_sha256,secret_ref,status,created_at,updated_at) VALUES "
                        + "('jenkins@orphan','" + projectId + "','jenkins','Orphan','x','sha','ref','ACTIVE',now(),now())");
                st.executeUpdate("INSERT INTO run_external_gate_binding(id,run_id,node_id,adapter_id,config_yaml,"
                        + "config_sha256,binding_source,bound_at) VALUES ('" + bindingId + "','" + runId
                        + "','gate','jenkins@orphan','x','sha','USER_SELECTED',now())");
                st.executeUpdate("INSERT INTO external_gate_execution(id,run_id,node_execution_id,node_id,binding_id,"
                        + "adapter_id,provider_type,completion_mode,status,deadline_at,started_at,updated_at) VALUES ('"
                        + executionId + "','" + runId + "','" + UUID.randomUUID() + "','gate','" + bindingId
                        + "','jenkins@orphan','jenkins','POLLING','RESOLVED',now(),now(),now())");
                st.executeUpdate("INSERT INTO external_gate_exchange(id,execution_id,sequence_no,direction,exchange_type,"
                        + "request_method,request_url,created_at) VALUES ('" + UUID.randomUUID() + "','"
                        + executionId + "',1,'OUTBOUND','poll','GET','https://example.test',now())");
            }
            migrate(connection, "db/changelog/117-external-adapter-retirement.sql");
            assertThat(count(connection, "external_gate_exchange")).isZero();
            assertThat(count(connection, "external_gate_execution")).isZero();
            assertThat(count(connection, "run_external_gate_binding")).isZero();
            assertThat(count(connection, "external_adapter_config")).isEqualTo(1);
            migrate(connection, MASTER);
        });
    }

    private static void insertAdapter(Statement st, String id, UUID projectId, String name) throws Exception {
        st.executeUpdate("INSERT INTO external_adapter_config(id,project_id,provider_type,display_name,active_display_name,config_yaml,config_sha256,secret_ref,status,created_at,updated_at) VALUES ('"
                + id + "','" + projectId + "','jenkins','" + name + "','" + name
                + "','x','sha','ref','ACTIVE',now(),now())");
    }

    private static int count(Connection connection, String table) throws Exception {
        try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery("SELECT count(*) FROM " + table)) {
            rs.next(); return rs.getInt(1);
        }
    }

    private static String columnNullable(Connection connection, String table, String column) throws Exception {
        try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery(
                "SELECT is_nullable FROM information_schema.columns WHERE table_name='" + table
                        + "' AND column_name='" + column + "'")) {
            rs.next(); return rs.getString(1);
        }
    }

    private static boolean hasForeignKey(Connection connection, String table, String constraint) throws Exception {
        try (var statement = connection.prepareStatement("SELECT count(*) FROM information_schema.table_constraints "
                + "WHERE table_name = ? AND constraint_name = ? AND constraint_type = 'FOREIGN KEY'")) {
            statement.setString(1, table);
            statement.setString(2, constraint);
            try (ResultSet rs = statement.executeQuery()) {
                rs.next();
                return rs.getInt(1) == 1;
            }
        }
    }

    private static void migrate(Connection connection, String changelog) throws Exception {
        var db = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
        Liquibase liquibase = new Liquibase(changelog, new ClassLoaderResourceAccessor(), db);
        liquibase.update(new Contexts());
    }

    private static void withPostgres(SqlWork work) throws Exception {
        try (PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")) {
            postgres.start();
            try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(),
                    postgres.getUsername(), postgres.getPassword())) {
                work.run(connection);
            }
        }
    }

    private interface SqlWork { void run(Connection connection) throws Exception; }
}
