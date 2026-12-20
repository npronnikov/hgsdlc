package ru.hgd.sdlc.runtime;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers(disabledWithoutDocker = true)
class UnifiedSecretStoreMigrationPostgresTest extends UnifiedSecretStoreMigrationContracts {
    @Container
    static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");

    @Override
    DriverManagerDataSource datasource() {
        String name = "secret_upgrade_" + UUID.randomUUID().toString().replace("-", "");
        var admin = new DriverManagerDataSource(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
        new JdbcTemplate(admin).execute("CREATE DATABASE " + name);
        return new DriverManagerDataSource("jdbc:postgresql://%s:%d/%s".formatted(
                DATABASE.getHost(), DATABASE.getMappedPort(5432), name), DATABASE.getUsername(), DATABASE.getPassword());
    }

    @Override
    void prepareWorker(DriverManagerDataSource ds) {
        var jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE ROLE hgsdlc_worker LOGIN PASSWORD 'fixture-previous-worker'");
        jdbc.execute("GRANT SELECT ON external_gate_secrets TO hgsdlc_worker");
        jdbc.execute("GRANT SELECT (id, expires_at) ON sessions TO hgsdlc_worker");
        jdbc.execute("""
                CREATE FUNCTION public.hgsdlc_worker_session_user(worker_token text) RETURNS uuid
                LANGUAGE sql STABLE STRICT SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
                    SELECT session.user_id FROM public.sessions AS session
                    WHERE session.token_hash = worker_token AND session.expires_at >= statement_timestamp()
                $$
                """);
        jdbc.execute("REVOKE ALL ON FUNCTION public.hgsdlc_worker_session_user(text) FROM PUBLIC");
        jdbc.execute("GRANT EXECUTE ON FUNCTION public.hgsdlc_worker_session_user(text) TO hgsdlc_worker");
    }

    @Override
    void checkWorker(DriverManagerDataSource ds, String reference, UUID user, String digest) throws Exception {
        UUID secretId = UUID.fromString(reference.substring("encdb://".length()));
        var previousWorker = new JdbcTemplate(new DriverManagerDataSource(ds.getUrl(), "hgsdlc_worker", "fixture-previous-worker"));
        assertThat(previousWorker.queryForObject("SELECT ciphertext FROM secret_store_entries WHERE id=?", String.class, secretId))
                .startsWith("v1:");
        assertThat(previousWorker.queryForObject("SELECT hgsdlc_worker_session_user(?)", UUID.class, digest)).isEqualTo(user);
        String password = UUID.randomUUID().toString() + "fixture";
        String provision = Files.readString(Path.of("..", "deploy", "k8s", "worker-postgres.sql"))
                .replace(":'worker_password'", "'" + password + "'");
        try (var connection = ds.getConnection(); var statement = connection.createStatement()) {
            statement.execute(provision);
            statement.execute(provision);
        }
        var worker = new JdbcTemplate(new DriverManagerDataSource(ds.getUrl(), "hgsdlc_worker", password));
        assertThat(worker.queryForObject("SELECT ciphertext FROM secret_store_entries WHERE id=?", String.class, secretId))
                .startsWith("v1:");
        assertThat(worker.queryForObject("SELECT hgsdlc_worker_session_user(?)", UUID.class, digest)).isEqualTo(user);
        assertThat(worker.update("UPDATE notification_deliveries SET pause_reason=NULL, paused_at=NULL WHERE false")).isZero();
        for (String forbidden : new String[] {
                "SELECT token_hash FROM sessions", "DELETE FROM secret_store_entries WHERE false",
                "UPDATE secret_store_entries SET ciphertext='denied' WHERE false",
                "INSERT INTO secret_store_entries(id) SELECT id FROM secret_store_entries WHERE false"}) {
            assertThatThrownBy(() -> worker.execute(forbidden)).isInstanceOf(DataAccessException.class);
        }
    }
}
