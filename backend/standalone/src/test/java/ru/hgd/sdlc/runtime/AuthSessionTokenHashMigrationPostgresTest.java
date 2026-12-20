package ru.hgd.sdlc.runtime;

import org.postgresql.util.PSQLException;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers(disabledWithoutDocker = true)
class AuthSessionTokenHashMigrationPostgresTest extends AuthSessionTokenHashMigrationContracts {
    @Container
    static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");
    private Map<String, Object> initialFunction;

    @Override
    DriverManagerDataSource datasource() {
        return new DriverManagerDataSource(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
    }

    @Override
    void prepareWorker(DriverManagerDataSource ds, UUID user) {
        var jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE ROLE migration_worker LOGIN PASSWORD 'migration-worker-fixture'");
        jdbc.execute("GRANT SELECT (id, expires_at) ON sessions TO migration_worker");
        jdbc.execute("""
                CREATE FUNCTION public.hgsdlc_worker_session_user(worker_token text) RETURNS uuid
                LANGUAGE sql STABLE STRICT SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
                    SELECT session.user_id FROM public.sessions AS session
                    WHERE session.token = worker_token AND session.expires_at >= statement_timestamp()
                $$
                """);
        jdbc.execute("REVOKE ALL ON FUNCTION public.hgsdlc_worker_session_user(text) FROM PUBLIC");
        jdbc.execute("GRANT EXECUTE ON FUNCTION public.hgsdlc_worker_session_user(text) TO migration_worker");
        initialFunction = functionMetadata(jdbc);
        assertThat(worker(ds).queryForObject("SELECT hgsdlc_worker_session_user('old-active-session')", UUID.class)).isEqualTo(user);
    }

    @Override
    void checkWorker(DriverManagerDataSource ds, UUID user, String rawToken, String digest) {
        var jdbc = new JdbcTemplate(ds);
        var worker = worker(ds);
        assertThat(functionMetadata(jdbc)).isEqualTo(initialFunction);
        assertThat(worker.queryForObject("SELECT hgsdlc_worker_session_user(?)", UUID.class, digest)).isEqualTo(user);
        assertThat(worker.queryForObject("SELECT hgsdlc_worker_session_user(?)", UUID.class, rawToken)).isNull();
        assertThat(worker.queryForObject("SELECT hgsdlc_worker_session_user('old-active-session')", UUID.class)).isNull();
        assertThat(worker.queryForObject("SELECT count(id) FROM sessions WHERE expires_at > CURRENT_TIMESTAMP", Integer.class)).isEqualTo(1);
        for (String sql : new String[]{"SELECT token_hash FROM sessions", "INSERT INTO sessions(id) VALUES (NULL)",
                "UPDATE sessions SET expires_at=CURRENT_TIMESTAMP", "DELETE FROM sessions", "DELETE FROM scheduler_job_executions",
                "DELETE FROM idempotency_keys"}) {
            assertThatThrownBy(() -> worker.execute(sql)).isInstanceOfSatisfying(DataAccessException.class, failure ->
                    assertThat(failure.getMostSpecificCause()).isInstanceOfSatisfying(PSQLException.class,
                            error -> assertThat(error.getSQLState()).isEqualTo("42501")));
        }
    }

    private JdbcTemplate worker(DriverManagerDataSource ds) {
        return new JdbcTemplate(new DriverManagerDataSource(ds.getUrl(), "migration_worker", "migration-worker-fixture"));
    }

    private Map<String, Object> functionMetadata(JdbcTemplate jdbc) {
        return jdbc.queryForMap("""
                SELECT proowner, proacl::text, prosecdef, proisstrict, provolatile::text, proconfig::text, proargnames::text
                FROM pg_proc WHERE oid='public.hgsdlc_worker_session_user(text)'::regprocedure
                """);
    }
}
