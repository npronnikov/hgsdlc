package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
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
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import ru.hgd.sdlc.testing.postgres.TestPostgres;

/** Runs the pre-P0 packaged API against the migrated schema and a current API context. */
@Testcontainers(disabledWithoutDocker = true)
@EnabledIfEnvironmentVariable(named = "HGSDLC_P0_LEGACY_API_JAR", matches = ".+")
class LegacyApiReceiptCompatibilityPostgresTest {
    private static final Duration TIMEOUT = Duration.ofSeconds(60);
    private static final Pattern TOMCAT_PORT = Pattern.compile("Tomcat started on port (\\d+)");
    @Container
    static final PostgreSQLContainer<?> DATABASE = TestPostgres.migratedDatabase();

    @TempDir Path directory;
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void bothApiVersionsReplayEachOthersReceiptsAfterAdditiveMigration() throws Exception {
        Path legacyJar = Path.of(System.getenv("HGSDLC_P0_LEGACY_API_JAR")).toAbsolutePath();
        assertThat(legacyJar).isRegularFile();
        var database = new DriverManagerDataSource(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
        WorkerSchemaTestDatabase.migrate(database);
        var jdbc = new JdbcTemplate(database);

        try (var current = StandaloneTestEnvironment.application(ApiApplication.class)
                .run("--server.address=127.0.0.1", "--server.port=0", "--spring.liquibase.enabled=false",
                        "--spring.datasource.url=" + DATABASE.getJdbcUrl(),
                        "--spring.datasource.username=" + DATABASE.getUsername(),
                        "--spring.datasource.password=" + DATABASE.getPassword(),
                        "--catalog.seed.repo-url=", "--spring.jmx.enabled=false")) {
            int currentPort = ((WebServerApplicationContext) current).getWebServer().getPort();
            String token = login(currentPort);
            UUID actor = jdbc.queryForObject("SELECT id FROM users WHERE username='admin'", UUID.class);
            try (var legacy = startLegacy(legacyJar)) {
                String legacyToken = login(legacy.port());
                String newFlow = "rolling-new-api";
                String newKey = UUID.randomUUID().toString();
                String newBody = flowBody(newFlow);
                JsonNode newAccepted = save(currentPort, token, newFlow, newKey, newBody);
                var newReceipt = receipt(jdbc, newKey);
                assertThat(newReceipt).containsEntry("actor_user_id", actor).containsEntry("response_status", 200);
                assertThat(newReceipt.get("completed_at")).isNotNull();
                assertThat(json.readTree((String) newReceipt.get("response_body"))).isEqualTo(newAccepted);
                assertThat(save(legacy.port(), legacyToken, newFlow, newKey, newBody)).isEqualTo(newAccepted);
                assertThat(receipt(jdbc, newKey)).isEqualTo(newReceipt);
                assertSingleBusinessResult(jdbc, newFlow);

                String oldFlow = "rolling-old-api";
                String oldKey = UUID.randomUUID().toString();
                String oldBody = flowBody(oldFlow);
                JsonNode oldAccepted = save(legacy.port(), legacyToken, oldFlow, oldKey, oldBody);
                var oldReceipt = receipt(jdbc, oldKey);
                assertThat(oldReceipt).containsEntry("actor_user_id", null).containsEntry("response_status", null);
                assertThat(oldReceipt.get("completed_at")).isNotNull();
                assertThat(json.readTree((String) oldReceipt.get("response_body"))).isEqualTo(oldAccepted);
                assertThat(save(currentPort, token, oldFlow, oldKey, oldBody)).isEqualTo(oldAccepted);
                assertThat(receipt(jdbc, oldKey)).isEqualTo(oldReceipt);
                assertSingleBusinessResult(jdbc, oldFlow);

                legacyCompletionFailureDoesNotRollbackBusiness(jdbc, legacy, legacyToken);
                legacyCrashLeavesIncompleteReceipt(database, jdbc, legacy, legacyToken, currentPort, token);
            }
        }
    }

    private void legacyCompletionFailureDoesNotRollbackBusiness(JdbcTemplate jdbc, LegacyApi legacy,
            String token) throws Exception {
        String flow = "rolling-old-completion-failure";
        String key = UUID.randomUUID().toString();
        jdbc.execute("""
                ALTER TABLE idempotency_keys ADD CONSTRAINT old_completion_failure
                CHECK (idempotency_key <> '%s' OR completed_at IS NULL)
                """.formatted(key));
        try {
            var failure = http.send(saveRequest(legacy.port(), token, flow, key, flowBody(flow)),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(failure.statusCode()).isEqualTo(500);
            assertSingleBusinessResult(jdbc, flow);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM idempotency_keys WHERE idempotency_key=?",
                    Integer.class, key)).isZero();
        } finally {
            jdbc.execute("ALTER TABLE idempotency_keys DROP CONSTRAINT old_completion_failure");
        }
    }

    private void legacyCrashLeavesIncompleteReceipt(DriverManagerDataSource database, JdbcTemplate jdbc,
            LegacyApi legacy, String legacyToken, int currentPort, String currentToken) throws Exception {
        String flow = "rolling-old-incomplete";
        String key = UUID.randomUUID().toString();
        String body = flowBody(flow);
        try (var blocker = database.getConnection()) {
            blocker.setAutoCommit(false);
            try (var statement = blocker.createStatement()) {
                statement.executeQuery("""
                        SELECT catalog_key FROM catalog_operation_lease WHERE catalog_key='catalog' FOR UPDATE
                        """).close();
            }
            var lost = http.sendAsync(saveRequest(legacy.port(), legacyToken, flow, key, body),
                    HttpResponse.BodyHandlers.ofString());
            await().atMost(TIMEOUT).untilAsserted(() -> {
                assertThat(jdbc.queryForObject("""
                        SELECT count(*) FROM idempotency_keys WHERE idempotency_key=? AND completed_at IS NULL
                        """, Integer.class, key)).isOne();
                assertThat(jdbc.queryForObject("""
                        SELECT count(*) FROM pg_stat_activity WHERE datname=current_database()
                            AND wait_event_type='Lock'
                            AND query LIKE 'SELECT catalog_key FROM catalog_operation_lease WHERE catalog_key=%'
                        """, Integer.class)).isOne();
            });
            assertNoBusinessResult(jdbc, flow);
            assertThat(lost).isNotDone();
            legacy.kill();
            blocker.commit();
            assertThatThrownBy(() -> lost.get(15, TimeUnit.SECONDS)).isInstanceOf(Exception.class);
            // Confirm the terminated PostgreSQL transaction no longer holds or waits for the lease.
            try (var statement = blocker.createStatement()) {
                statement.execute("SET LOCAL lock_timeout='15s'");
                statement.execute("LOCK TABLE catalog_operation_lease IN ACCESS EXCLUSIVE MODE");
                blocker.commit();
            }
        }
        var pending = receipt(jdbc, key);
        assertThat(pending).containsEntry("actor_user_id", null).containsEntry("completed_at", null);
        var replay = http.send(saveRequest(currentPort, currentToken, flow, key, body),
                HttpResponse.BodyHandlers.ofString());
        assertThat(replay.statusCode()).isEqualTo(409);
        assertThat(json.readTree(replay.body()).path("error").path("message").asText())
                .isEqualTo("Idempotency key is already in progress");
        assertThat(receipt(jdbc, key)).isEqualTo(pending);
        assertNoBusinessResult(jdbc, flow);
    }

    private LegacyApi startLegacy(Path jar) throws Exception {
        Path log = directory.resolve("legacy-api.log");
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx512m", "-jar", jar.toString(), "--spring.profiles.active=prod,postgres",
                "--server.address=127.0.0.1", "--server.port=0", "--spring.liquibase.enabled=false",
                "--spring.datasource.url=" + DATABASE.getJdbcUrl(), "--spring.datasource.username=" + DATABASE.getUsername(),
                "--spring.datasource.password=" + DATABASE.getPassword(), "--hgsdlc.scheduler.enabled=false",
                "--auth.initialization.mode=none", "--catalog.seed.repo-url=", "--logging.file.name=",
                "--runtime.external-gate.secret-store-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")
                .directory(directory.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            await().atMost(TIMEOUT).until(() -> !process.isAlive() || TOMCAT_PORT.matcher(Files.readString(log)).find());
            assertThat(process.isAlive()).as("Legacy API startup log: %s", log).isTrue();
            var matcher = TOMCAT_PORT.matcher(Files.readString(log));
            assertThat(matcher.find()).isTrue();
            int port = Integer.parseInt(matcher.group(1));
            await().atMost(TIMEOUT).ignoreExceptions().until(() -> !process.isAlive() || http.send(
                    HttpRequest.newBuilder(uri(port, "/actuator/health/readiness")).timeout(Duration.ofSeconds(5)).GET().build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode() == 200);
            assertThat(process.isAlive()).as("Legacy API startup log: %s", log).isTrue();
            return new LegacyApi(process, port);
        } catch (Throwable failure) {
            process.destroyForcibly();
            process.waitFor(15, TimeUnit.SECONDS);
            throw failure;
        }
    }

    private String login(int port) throws Exception {
        var request = HttpRequest.newBuilder(uri(port, "/api/auth/login"))
                .timeout(TIMEOUT).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"username\":\"admin\",\"password\":\"admin\"}")).build();
        return data(http.send(request, HttpResponse.BodyHandlers.ofString()), 200).path("token").asText();
    }

    private JsonNode save(int port, String token, String flow, String key, String body) throws Exception {
        return data(http.send(saveRequest(port, token, flow, key, body), HttpResponse.BodyHandlers.ofString()), 200);
    }

    private HttpRequest saveRequest(int port, String token, String flow, String key, String body) {
        return HttpRequest.newBuilder(uri(port, "/api/flows/" + flow + "/save"))
                .timeout(TIMEOUT).header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json").header("Idempotency-Key", key)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
    }

    private String flowBody(String flow) throws IOException {
        String yaml = """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Rolling compatibility flow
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

    private Map<String, Object> receipt(JdbcTemplate jdbc, String key) {
        return jdbc.queryForMap("""
                SELECT id,request_hash,created_at,completed_at,response_json::text AS response_body,
                    response_status,actor_user_id FROM idempotency_keys WHERE idempotency_key=? AND scope='flows.save'
                """, key);
    }

    private void assertSingleBusinessResult(JdbcTemplate jdbc, String flow) {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM flows WHERE flow_id=?", Integer.class, flow)).isOne();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM publication_requests WHERE entity_id=?", Integer.class, flow)).isOne();
    }

    private void assertNoBusinessResult(JdbcTemplate jdbc, String flow) {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM flows WHERE flow_id=?", Integer.class, flow)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM publication_requests WHERE entity_id=?", Integer.class, flow)).isZero();
    }

    private JsonNode data(HttpResponse<String> reply, int status) throws IOException {
        assertThat(reply.statusCode()).as("%s %s", reply.uri(), reply.body()).isEqualTo(status);
        return json.readTree(reply.body()).path("data");
    }

    private static URI uri(int port, String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private record LegacyApi(Process process, int port) implements AutoCloseable {
        void kill() throws InterruptedException {
            process.destroyForcibly();
            assertThat(process.waitFor(15, TimeUnit.SECONDS)).isTrue();
        }
        @Override public void close() throws InterruptedException {
            if (process.isAlive()) kill();
        }
    }
}
