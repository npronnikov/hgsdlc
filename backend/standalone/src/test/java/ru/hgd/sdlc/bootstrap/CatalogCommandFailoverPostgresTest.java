package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import ru.hgd.sdlc.testing.postgres.TestPostgres;

@Testcontainers(disabledWithoutDocker = true)
class CatalogCommandFailoverPostgresTest {
    private static final long BARRIER = 894563L;
    private static final String RESPONSE_BARRIER = "X-Test-Response-Barrier";
    private static final Duration TIMEOUT = Duration.ofSeconds(60);
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = TestPostgres.migratedDatabase();
    private static DriverManagerDataSource database;
    private static JdbcTemplate jdbc;

    @TempDir Path directory;
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeAll
    static void migrate() {
        database = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        WorkerSchemaTestDatabase.migrate(database);
        jdbc = new JdbcTemplate(database);
    }

    @Test
    void killedApiRollsBackReservationAndBusinessWritesBeforeCommitAndReplaysAfterCommit() throws Exception {
        // Both replicas use real API role wiring in separate JVMs, with only a test response barrier.
        try (var first = start("before-reservation"); var successor = start("successor")) {
            String successorToken = login(successor);
            crashBeforeCommit(first, successor, successorToken, "reserve", "INSERT");
            try (var afterBusiness = start("after-business")) {
                crashBeforeCommit(afterBusiness, successor, successorToken, "complete", "UPDATE");
            }
            try (var afterCommit = start("after-commit")) {
                String flow = "process-failover-committed";
                String key = UUID.randomUUID().toString();
                String body = flowBody(flow);
                var lost = http.sendAsync(save(afterCommit, login(afterCommit), flow, key, body, true),
                        HttpResponse.BodyHandlers.ofString());
                await().atMost(TIMEOUT).until(() -> Files.exists(afterCommit.responseBarrier()));
                JsonNode committed = receipt(key, flow);
                assertThat(lost).isNotDone();
                afterCommit.kill();
                assertThatThrownBy(() -> lost.get(15, TimeUnit.SECONDS)).isInstanceOf(Exception.class);
                var replay = http.send(save(successor, successorToken, flow, key, body, false), HttpResponse.BodyHandlers.ofString());
                assertThat(data(replay, 200)).isEqualTo(committed);
                assertThat(receipt(key, flow)).isEqualTo(committed);
            }
        }
    }

    private void crashBeforeCommit(Api first, Api successor, String successorToken, String phase, String event) throws Exception {
        String flow = "process-failover-" + phase;
        String key = UUID.randomUUID().toString();
        String body = flowBody(flow);
        String token = login(first);
        jdbc.execute("""
                CREATE FUNCTION command_failover_barrier() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.idempotency_key = '%s' THEN
                        IF TG_OP = 'UPDATE' AND (
                            NOT EXISTS (SELECT 1 FROM flows WHERE flow_id = '%s')
                            OR NOT EXISTS (SELECT 1 FROM publication_requests WHERE entity_id = '%s')
                        ) THEN
                            RAISE EXCEPTION 'Catalog business writes are missing at receipt completion';
                        END IF;
                        PERFORM pg_advisory_xact_lock(%d);
                    END IF;
                    RETURN NEW;
                END $$
                """.formatted(key, flow, flow, BARRIER));
        jdbc.execute("CREATE TRIGGER command_failover_probe BEFORE " + event + " ON idempotency_keys "
                + "FOR EACH ROW EXECUTE FUNCTION command_failover_barrier()");
        try (Connection blocker = database.getConnection()) {
            try (var statement = blocker.createStatement()) {
                statement.execute("SELECT pg_advisory_lock(" + BARRIER + ")");
            }
            var lost = http.sendAsync(save(first, token, flow, key, body, false), HttpResponse.BodyHandlers.ofString());
            // The PostgreSQL session is inside the receipt statement; the UPDATE probe runs after business writes.
            await().atMost(TIMEOUT).until(() -> waitingSessions() == 1);
            assertAbsent(key, flow);
            assertThat(lost).isNotDone();
            first.kill();
            try (var statement = blocker.createStatement()) {
                statement.execute("SELECT pg_advisory_unlock(" + BARRIER + ")");
            }
            assertThatThrownBy(() -> lost.get(15, TimeUnit.SECONDS)).isInstanceOf(Exception.class);
            // Obtaining an exclusive lock on the table proves the killed connection released its transaction.
            try (var statement = blocker.createStatement()) {
                blocker.setAutoCommit(false);
                statement.execute("SET LOCAL lock_timeout='15s'");
                statement.execute("LOCK TABLE idempotency_keys IN ACCESS EXCLUSIVE MODE");
                blocker.commit();
            }
            assertAbsent(key, flow);
        } finally {
            jdbc.execute("DROP TRIGGER command_failover_probe ON idempotency_keys");
            jdbc.execute("DROP FUNCTION command_failover_barrier()");
        }
        var accepted = http.send(save(successor, successorToken, flow, key, body, false), HttpResponse.BodyHandlers.ofString());
        var committed = receipt(key, flow);
        assertThat(data(accepted, 200)).isEqualTo(committed);
        var replay = http.send(save(successor, successorToken, flow, key, body, false), HttpResponse.BodyHandlers.ofString());
        assertThat(data(replay, 200)).isEqualTo(committed);
        assertThat(receipt(key, flow)).isEqualTo(committed);
    }

    private int waitingSessions() {
        return jdbc.queryForObject("""
                SELECT count(*) FROM pg_stat_activity
                WHERE datname=current_database() AND wait_event_type='Lock' AND wait_event='advisory'
                  AND query ILIKE '%idempotency_keys%'
                """, Integer.class);
    }

    private void assertAbsent(String key, String flow) {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM idempotency_keys WHERE idempotency_key=?", Integer.class, key)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM flows WHERE flow_id=?", Integer.class, flow)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM publication_requests WHERE entity_id=?", Integer.class, flow)).isZero();
    }

    private JsonNode receipt(String key, String flow) throws IOException {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM flows WHERE flow_id=?", Integer.class, flow)).isOne();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM publication_requests WHERE entity_id=?", Integer.class, flow)).isOne();
        var receipt = jdbc.queryForMap("""
                SELECT response_json::text AS body, response_status, actor_user_id, completed_at
                FROM idempotency_keys WHERE idempotency_key=? AND scope='flows.save'
                """, key);
        assertThat(receipt.get("response_status")).isEqualTo(200);
        assertThat(receipt.get("actor_user_id")).isEqualTo(jdbc.queryForObject("SELECT id FROM users WHERE username='admin'", UUID.class));
        assertThat(receipt.get("completed_at")).isNotNull();
        return json.readTree((String) receipt.get("body"));
    }

    private String login(Api api) throws Exception {
        var request = HttpRequest.newBuilder(api.uri("/api/auth/login"))
                .timeout(TIMEOUT).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"username\":\"admin\",\"password\":\"admin\"}")).build();
        return data(http.send(request, HttpResponse.BodyHandlers.ofString()), 200).path("token").asText();
    }

    private HttpRequest save(Api api, String token, String flow, String key, String body, boolean pauseResponse) {
        var request = HttpRequest.newBuilder(api.uri("/api/flows/" + flow + "/save"))
                .timeout(TIMEOUT).header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json").header("Idempotency-Key", key);
        if (pauseResponse) request.header(RESPONSE_BARRIER, "true");
        return request.POST(HttpRequest.BodyPublishers.ofString(body)).build();
    }

    private String flowBody(String flow) throws IOException {
        String yaml = """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Process failover flow
                status: draft
                start_node_id: done
                failure_node_id: done
                nodes:
                  - id: done
                    title: Done
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flow, flow);
        return json.writeValueAsString(Map.of("flow_id", flow, "flow_yaml", yaml, "resource_version", 0,
                "coding_agent", "claude", "team_code", "qa", "platform_code", "BACK",
                "scope", "organization", "lifecycle_status", "ACTIVE", "publish", true, "flow_kind", "analysis"));
    }

    private JsonNode data(HttpResponse<String> reply, int status) throws IOException {
        assertThat(reply.statusCode()).as("%s %s", reply.uri(), reply.body()).isEqualTo(status);
        return json.readTree(reply.body()).path("data");
    }

    private Api start(String name) throws Exception {
        Path ready = directory.resolve(name + ".port");
        Path responseBarrier = directory.resolve(name + ".response");
        Path log = directory.resolve(name + ".log");
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx512m", "-cp", System.getProperty("hgsdlc.test.workspace.launch-worker.classpath"),
                ChildApi.class.getName(), ready.toString(), responseBarrier.toString(),
                "--server.address=127.0.0.1", "--server.port=0", "--spring.liquibase.enabled=false",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--hgsdlc.worker.execution-profile-key=command-failover")
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            await().atMost(TIMEOUT).until(() -> Files.exists(ready) || !process.isAlive());
            assertThat(process.isAlive()).as("API JVM startup log: %s", Files.readString(log)).isTrue();
            return new Api(process, Integer.parseInt(Files.readString(ready)), responseBarrier);
        } catch (Throwable failure) {
            process.destroyForcibly();
            throw failure;
        }
    }

    private record Api(Process process, int port, Path responseBarrier) implements AutoCloseable {
        URI uri(String path) { return URI.create("http://127.0.0.1:" + port + path); }
        void kill() throws InterruptedException {
            process.destroyForcibly();
            assertThat(process.waitFor(15, TimeUnit.SECONDS)).isTrue();
        }
        @Override public void close() throws InterruptedException { if (process.isAlive()) kill(); }
    }

    public static final class ChildApi {
        public static void main(String[] args) throws IOException {
            Path ready = Path.of(args[0]);
            Path barrier = Path.of(args[1]);
            var context = StandaloneTestEnvironment.application(ApiApplication.class)
                    .initializers(application -> ((GenericApplicationContext) application).registerBean(
                            "commandResponseBarrier", OncePerRequestFilter.class, () -> new OncePerRequestFilter() {
                                @Override
                                protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                        FilterChain chain) throws ServletException, IOException {
                                    if (!"true".equals(request.getHeader(RESPONSE_BARRIER))) {
                                        chain.doFilter(request, response);
                                        return;
                                    }
                                    var buffered = new ContentCachingResponseWrapper(response);
                                    chain.doFilter(request, buffered);
                                    Files.writeString(barrier, "committed");
                                    try {
                                        new CountDownLatch(1).await();
                                    } catch (InterruptedException interrupted) {
                                        Thread.currentThread().interrupt();
                                        throw new IOException(interrupted);
                                    }
                                }
                            }))
                    .run(List.of(args).subList(2, args.length).toArray(String[]::new));
            Path portFile = ready.resolveSibling(ready.getFileName() + ".tmp");
            Files.writeString(portFile, Integer.toString(((WebServerApplicationContext) context).getWebServer().getPort()));
            Files.move(portFile, ready, StandardCopyOption.ATOMIC_MOVE);
        }
    }
}
