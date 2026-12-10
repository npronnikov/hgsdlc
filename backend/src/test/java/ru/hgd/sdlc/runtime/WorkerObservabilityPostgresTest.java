package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.persistence.execution.WorkerRegistryRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.serverstate.WorkerMetricSampleRepositoryImpl;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.Sample;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.Worker;
import ru.hgd.sdlc.domain.serverstate.ServerMetricSampleEntity;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers(disabledWithoutDocker = true)
class WorkerObservabilityPostgresTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    private static JdbcTemplate jdbc;
    private static WorkerRegistryRepositoryImpl registry;
    private static TransactionTemplate transaction;
    private final Identity first = new Identity("worker-a", UUID.randomUUID());

    @BeforeAll
    static void migrate() throws Exception {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        registry = new WorkerRegistryRepositoryImpl(new NamedParameterJdbcTemplate(dataSource));
        transaction = new TransactionTemplate(new JdbcTransactionManager(dataSource));
        var migrations = new SpringLiquibase();
        migrations.setDataSource(dataSource);
        migrations.setChangeLog("classpath:db/changelog/db.changelog-master.yaml");
        migrations.afterPropertiesSet();
        migrations.setChangeLog("classpath:db/changelog/db.changelog-worker-execution-v2-cutover.yaml");
        migrations.setContexts("worker-v2-cutover");
        migrations.afterPropertiesSet();
        migrations.setChangeLog("classpath:db/changelog/138-worker-execution-v2-schema.sql");
        migrations.setContexts("worker-v2-schema");
        migrations.afterPropertiesSet();
    }

    @BeforeEach
    void clearSamples() {
        jdbc.execute("TRUNCATE worker_metric_samples, run_workers CASCADE");
    }

    @Test
    void samplerUsesDatabaseTimeAndRejectsAnExpiredRegistration() {
        register(first);
        var writer = workerRepository(first);
        var outdatedLocalTime = Instant.now().minus(Duration.ofDays(1));
        var sample = sample(outdatedLocalTime);
        transaction.executeWithoutResult(status -> writer.save(sample));
        assertThat(jdbc.queryForObject("SELECT captured_at FROM worker_metric_samples WHERE id = ?",
                OffsetDateTime.class, sample.getId()).toInstant()).isAfter(Instant.now().minusSeconds(10));

        jdbc.update("UPDATE run_workers SET last_heartbeat_at = now() - interval '1 hour' WHERE worker_id = ?",
                first.workerId());
        transaction.executeWithoutResult(status -> writer.save(sample(Instant.now())));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM worker_metric_samples", Integer.class)).isEqualTo(1);
    }

    @Test
    void readerKeepsTheWholeRangeAndRawLatestForTheSelectedOfflineWorker() {
        var second = new Identity("worker-b", UUID.randomUUID());
        register(first);
        register(second);
        var firstIncarnation = first.incarnationId();
        var replacement = new Identity(first.workerId(), UUID.randomUUID());
        var now = jdbc.queryForObject("SELECT date_trunc('second', clock_timestamp())", OffsetDateTime.class);
        var from = now.minusDays(7);
        jdbc.update("""
                INSERT INTO worker_metric_samples (
                    id, captured_at, cpu_percent, mem_used_bytes, mem_total_bytes, worker_id, incarnation_id
                )
                SELECT gen_random_uuid(), CAST(? AS timestamptz) + i * interval '100 seconds', 10, 7, 30, ?, ?
                FROM generate_series(0, 6000) AS i
                """, from, first.workerId(), firstIncarnation);
        retainRegistrationAsOffline(replacement);
        insert(replacement, now.minusSeconds(1), 97);
        insert(replacement, now.plusSeconds(60), 99);
        insert(second, now.minusSeconds(1), 25);

        var reader = workerRepository(null);
        var history = reader.findHistory(first.workerId(), from.toInstant(), now.toInstant(), 5000);
        assertThat(history.workerId()).isEqualTo(first.workerId());
        assertThat(history.samples()).hasSizeLessThanOrEqualTo(5000);
        assertThat(history.samples().getFirst().capturedAt()).isBefore(from.plusMinutes(5).toInstant());
        assertThat(history.samples().getLast().capturedAt()).isEqualTo(now.minusSeconds(1).toInstant());
        assertThat(history.samples()).extracting(Sample::cpuPercent).contains(10.0, 97.0).doesNotContain(25.0, 99.0);
        assertThat(history.samples()).extracting(Sample::incarnationId).contains(firstIncarnation, replacement.incarnationId());
        assertThat(history.latest().incarnationId()).isEqualTo(replacement.incarnationId());
        assertThat(history.latest().cpuPercent()).isEqualTo(97);

        var day = reader.findHistory(first.workerId(), now.minusDays(1).toInstant(), now.toInstant(), 5000);
        assertThat(day.samples().getFirst().capturedAt()).isBefore(now.minusDays(1).plusMinutes(5).toInstant());
        assertThat(day.samples().getLast()).isEqualTo(day.latest());
        assertThat(reader.findHistory(second.workerId(), from.toInstant(), now.toInstant(), 5000).samples())
                .extracting(Sample::cpuPercent).containsExactly(25.0);
        assertThat(reader.findWorkers()).containsExactly(
                new Worker(first.workerId(), replacement.incarnationId(), false),
                new Worker(second.workerId(), second.incarnationId(), true));
    }

    @Test
    void replacedWorkerCannotWriteAndOnlyTheLeaderPrunesExpiredOfflineSamples() {
        var second = new Identity("worker-b", UUID.randomUUID());
        register(first);
        register(second);
        var now = jdbc.queryForObject("SELECT clock_timestamp()", OffsetDateTime.class);
        insert(first, now.minusDays(8), 11);
        insert(first, now.minusDays(2), 12);
        insert(second, now.minusDays(8), 21);
        var replacement = new Identity(first.workerId(), UUID.randomUUID());
        retainRegistrationAsOffline(replacement);
        transaction.executeWithoutResult(status -> assertThat(registry.electScheduleLeader(second, TIMEOUT)).isTrue());
        transaction.executeWithoutResult(status -> {
            workerRepository(first).save(sample(Instant.EPOCH));
            assertThat(workerRepository(first).deleteExpired(Instant.now(), 7, 10)).isZero();
        });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM worker_metric_samples", Integer.class)).isEqualTo(3);

        transaction.executeWithoutResult(status ->
                assertThat(workerRepository(second).deleteExpired(Instant.EPOCH, 7, 10)).isEqualTo(2));
        assertThat(jdbc.queryForList("SELECT cpu_percent FROM worker_metric_samples", Double.class))
                .containsExactly(12.0);
    }

    @Test
    void twoApiReplicasReadTheSameOfflineHistoryWithoutContactingTheWorker() throws Exception {
        var second = new Identity("worker-b", UUID.randomUUID());
        register(first);
        register(second);
        var now = jdbc.queryForObject("SELECT clock_timestamp()", OffsetDateTime.class);
        insert(first, now.minusMinutes(1), 22);
        insert(second, now.minusMinutes(1), 78);
        retainRegistrationAsOffline(first);
        String range = "?from=" + now.minusMinutes(15).toInstant() + "&to=" + now.toInstant();

        try (var apiA = startApi(); var apiB = startApi(); var client = HttpClient.newHttpClient()) {
            var mapper = apiA.getBean(ObjectMapper.class);
            var login = client.send(HttpRequest.newBuilder(apiUri(apiA, "/api/auth/login"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("""
                            {"username":"admin","password":"admin"}
                            """)).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(login.statusCode()).isEqualTo(200);
            var token = mapper.readTree(login.body()).path("data").path("token").asText();

            var requestA = get(client, apiA, "/api/runtime/server-state/metrics" + range + "&worker_id=worker-a", token);
            var requestB = get(client, apiB, "/api/runtime/server-state/metrics" + range + "&worker_id=worker-a", token);
            assertThat(requestA.statusCode()).isEqualTo(200);
            assertThat(requestB.statusCode()).isEqualTo(200);
            var data = mapper.readTree(requestA.body()).path("data");
            assertThat(mapper.readTree(requestB.body()).path("data")).isEqualTo(data);
            assertThat(data.path("worker_id").asText()).isEqualTo(first.workerId());
            assertThat(data.path("samples")).hasSize(1);
            assertThat(data.path("latest").path("cpu_percent").asDouble()).isEqualTo(22);
            assertThat(data.path("latest").path("incarnation_id").asText()).isEqualTo(first.incarnationId().toString());

            var directory = get(client, apiB, "/api/runtime/server-state/workers", token);
            assertThat(directory.statusCode()).isEqualTo(200);
            var workers = mapper.readTree(directory.body()).path("data").path("workers");
            assertThat(workers).hasSize(2);
            assertThat(workers.path(0).path("online").asBoolean()).isFalse();
            assertThat(workers.path(1).path("online").asBoolean()).isTrue();
            assertThat(get(client, apiA, "/api/runtime/server-state/metrics" + range, token).statusCode())
                    .isEqualTo(400);
            assertThat(get(client, apiA, "/api/runtime/server-state/workers", null).statusCode()).isEqualTo(401);
        }
    }

    private static ConfigurableApplicationContext startApi() {
        return new SpringApplicationBuilder(HgdSdlcApplication.class).profiles("test")
                .run("--server.address=127.0.0.1", "--server.port=0",
                        "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "--spring.datasource.username=" + POSTGRES.getUsername(),
                        "--spring.datasource.password=" + POSTGRES.getPassword(),
                        "--spring.jmx.enabled=false", "--hgsdlc.application.role=api", "--hgsdlc.worker.enabled=true",
                        "--hgsdlc.worker.schema-v2.enabled=true", "--hgsdlc.worker.execution-profile-key=test");
    }

    private static URI apiUri(ConfigurableApplicationContext context, String path) {
        return URI.create("http://127.0.0.1:" + ((WebServerApplicationContext) context).getWebServer().getPort() + path);
    }

    private static HttpResponse<String> get(HttpClient client, ConfigurableApplicationContext context,
            String path, String token) throws Exception {
        var request = HttpRequest.newBuilder(apiUri(context, path)).GET();
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static WorkerMetricSampleRepositoryImpl workerRepository(Identity worker) {
        return new WorkerMetricSampleRepositoryImpl(jdbc, () -> worker, () -> TIMEOUT,
                () -> worker != null && registry.lockScheduleLeader(worker, TIMEOUT));
    }

    private static void retainRegistrationAsOffline(Identity replacement) {
        jdbc.update("UPDATE run_workers SET incarnation_id = ?, state = 'UNREACHABLE' WHERE worker_id = ?",
                replacement.incarnationId(), replacement.workerId());
    }

    private static void insert(Identity worker, OffsetDateTime capturedAt, double cpu) {
        jdbc.update("""
                INSERT INTO worker_metric_samples (
                    id, captured_at, cpu_percent, mem_used_bytes, mem_total_bytes, worker_id, incarnation_id
                ) VALUES (?, ?, ?, 7, 30, ?, ?)
                """, UUID.randomUUID(), capturedAt, cpu, worker.workerId(), worker.incarnationId());
    }

    private static void register(Identity worker) {
        jdbc.update("""
                INSERT INTO run_workers (worker_id, incarnation_id, endpoint_uri, state, last_heartbeat_at,
                    capacity, workspace_root, execution_profile_key)
                VALUES (?, ?, 'http://127.0.0.1:1', 'READY', clock_timestamp(), 1, ?, 'test')
                """, worker.workerId(), worker.incarnationId(), "/" + worker.workerId());
    }

    private static ServerMetricSampleEntity sample(Instant capturedAt) {
        return ServerMetricSampleEntity.builder().id(UUID.randomUUID()).capturedAt(capturedAt)
                .cpuPercent(12.5).memUsedBytes(15).memTotalBytes(30).build();
    }
}
