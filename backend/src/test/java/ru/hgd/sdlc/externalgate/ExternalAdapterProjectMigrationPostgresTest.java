package ru.hgd.sdlc.externalgate;

import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ExternalAdapterProjectMigrationPostgresTest {
    private static final String MASTER = "db/changelog/db.changelog-master.yaml";
    private static final String BEFORE = "db/changelog/external-gate-pre115-master.yaml";

    @Test
    void freshPostgresAppliesCurrentSchemaAndReapplyIsIdempotent() throws Exception {
        withPostgres(connection -> {
            migrate(connection, MASTER);
            migrate(connection, MASTER);
            assertThat(columnNullable(connection, "external_adapter_config", "project_id")).isEqualTo("NO");
            assertThat(columnNullable(connection, "run_schedules", "external_gate_bindings_json")).isEqualTo("YES");
            assertThat(columnNullable(connection, "run_schedules", "last_launch_error_code")).isEqualTo("YES");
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
                        .hasMessageContaining("uq_external_adapter_name");
                assertThatThrownBy(() -> insertAdapter(st, "jenkins@44444444444444444444444444444444", UUID.randomUUID(), "Other"))
                        .hasMessageContaining("foreign key");
            }
            migrate(connection, MASTER);
        });
    }

    private static void insertAdapter(Statement st, String id, UUID projectId, String name) throws Exception {
        st.executeUpdate("INSERT INTO external_adapter_config(id,project_id,provider_type,display_name,config_yaml,config_sha256,secret_ref,status,created_at,updated_at) VALUES ('"
                + id + "','" + projectId + "','jenkins','" + name + "','x','sha','ref','ACTIVE',now(),now())");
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
