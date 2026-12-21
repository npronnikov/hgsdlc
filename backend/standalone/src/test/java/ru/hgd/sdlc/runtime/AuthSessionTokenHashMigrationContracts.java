package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import liquibase.resource.CompositeResourceAccessor;
import liquibase.resource.DirectoryResourceAccessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import ru.hgd.sdlc.application.auth.SessionTokenHasher;
import ru.hgd.sdlc.application.scheduling.SchedulerExecutionState;
import ru.hgd.sdlc.application.scheduling.SchedulerHistoryQueries;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationJournal;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerJobResult;
import ru.hgd.sdlc.application.scheduling.SchedulerTaskData;
import ru.hgd.sdlc.bootstrap.ApiApplication;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

abstract class AuthSessionTokenHashMigrationContracts {
    private static final String MASTER = "db/changelog/db.changelog-master.yaml";
    private static final List<String> RETIRED = List.of("worker-metric-prune", "idempotency-prune", "scheduler-history-prune");
    private static final ObjectMapper JSON = new ObjectMapper().registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private static final String OLD_TOKEN = "old-active-session";
    private static final String USERNAME = "migration-local-user";
    private static final String PASSWORD = "migration-password";

    @TempDir
    Path temp;

    abstract DriverManagerDataSource datasource();

    void prepareWorker(DriverManagerDataSource ds, UUID user) {}

    void checkWorker(DriverManagerDataSource ds, UUID user, String rawToken, String digest) {}

    @Test
    void upgradesOldSessionsAndSchedulesOnceAndPreservesNewSessionsOnRestart() throws Exception {
        var ds = datasource();
        migrateBefore(ds);
        var jdbc = new JdbcTemplate(ds);
        var user = UUID.randomUUID();
        var passwordHash = new BCryptPasswordEncoder(4).encode(PASSWORD);
        jdbc.update("""
                INSERT INTO users(id, username, display_name, password_hash, enabled, created_at, role, global_role)
                VALUES (?, ?, 'Migration User', ?, TRUE, CURRENT_TIMESTAMP, 'ADMIN', 'ADMIN')
                """, user, USERNAME, passwordHash);
        jdbc.update("INSERT INTO user_roles(user_id, role) VALUES (?, 'ADMIN')", user);
        jdbc.update("""
                INSERT INTO user_identity_links(id, user_id, issuer, subject, linked_at)
                VALUES (?, ?, 'https://id.invalid', 'migration-subject', CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), user);
        jdbc.update("""
                INSERT INTO api_keys(id, name, key_prefix, key_hash, expires_at, created_at, created_by)
                VALUES (?, 'Migration Key', 'fixture-key', 'fixture-hash', ?, CURRENT_TIMESTAMP, ?)
                """, UUID.randomUUID(), time(Instant.now().plus(1, ChronoUnit.DAYS)), USERNAME);
        insertOldSession(jdbc, user, OLD_TOKEN, Instant.now().plus(1, ChronoUnit.DAYS));
        insertOldSession(jdbc, user, "old-expired-session", Instant.now().minus(1, ChronoUnit.DAYS));
        prepareWorker(ds, user);

        var pending = insertInvocation(jdbc, RETIRED.get(0), "PENDING");
        var running = insertInvocation(jdbc, RETIRED.get(1), "RUNNING");
        var finished = insertInvocation(jdbc, RETIRED.get(2), "SUCCEEDED");
        var alreadyAdvanced = insertInvocation(jdbc, RETIRED.get(2), "SUCCEEDED");
        var previousMarker = time(Instant.now().minus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MICROS));
        jdbc.update("UPDATE scheduler_job_executions SET advanced_at=? WHERE invocation_id=?", previousMarker, alreadyAdvanced);
        var unrelated = insertInvocation(jdbc, "catalog-pr-queue", "PENDING");
        for (String job : RETIRED) insertSchedule(jdbc, job, UUID.randomUUID());
        insertSchedule(jdbc, "catalog-pr-queue", unrelated);
        var previousTask = catalogQueueTask(jdbc);

        String rawToken;
        var first = boot(ds);
        try (var lease = StandaloneTestEnvironment.workspaceLease(first); var context = first) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM sessions", Integer.class)).isZero();
            assertThat(jdbc.queryForList("""
                    SELECT LOWER(column_name) FROM information_schema.columns
                    WHERE LOWER(table_schema)='public' AND LOWER(table_name)='sessions'
                    """, String.class)).containsExactlyInAnyOrder("id", "user_id", "token_hash", "expires_at", "created_at",
                    // журнал действий: отметка, что истечение сессии записано (строка не удаляется до отметки)
                    "expired_reported_at");
            assertThat(jdbc.queryForObject("SELECT password_hash FROM users WHERE id=?", String.class, user)).isEqualTo(passwordHash);
            assertThat(jdbc.queryForList("SELECT role FROM user_roles WHERE user_id=?", String.class, user)).containsExactly("ADMIN");
            assertThat(jdbc.queryForObject("SELECT subject FROM user_identity_links WHERE user_id=?", String.class, user)).isEqualTo("migration-subject");
            assertThat(jdbc.queryForObject("SELECT key_hash FROM api_keys WHERE key_prefix='fixture-key'", String.class)).isEqualTo("fixture-hash");
            assertThat(me(context, OLD_TOKEN)).isEqualTo(401);
            rawToken = login(context);
            assertThat(UUID.fromString(rawToken)).isNotNull();
            String digest = SessionTokenHasher.hash(rawToken);
            assertThat(jdbc.queryForObject("SELECT token_hash FROM sessions WHERE user_id=?", String.class, user)).isEqualTo(digest);
            assertThat(me(context, rawToken)).isEqualTo(200);
            assertThat(me(context, digest)).isEqualTo(401);
            assertThatThrownBy(() -> insertSession(jdbc, user, digest)).isInstanceOf(DataIntegrityViolationException.class);
            assertThatThrownBy(() -> insertSession(jdbc, user, "short")).isInstanceOf(DataIntegrityViolationException.class);
            checkWorker(ds, user, rawToken, digest);

            assertSchedules(jdbc);
            assertThat(catalogQueueTask(jdbc)).isEqualTo(previousTask);
            var journal = context.getBean(SchedulerInvocationJournal.class);
            var history = context.getBean(SchedulerHistoryQueries.class);
            for (var id : List.of(pending, running)) {
                var execution = journal.find(id).orElseThrow();
                assertThat(execution.state()).isEqualTo(SchedulerExecutionState.DEFERRED);
                assertThat(execution.result()).isEqualTo(SchedulerJobResult.deferred("JOB_RETIRED"));
                assertThat(execution.finishedAt()).isNotNull();
                assertThat(execution.advancedAt()).isNotNull();
                assertThat(execution.leaseExpiresAt()).isNull();
            }
            var oldResult = journal.find(finished).orElseThrow();
            var advancedResult = journal.find(alreadyAdvanced).orElseThrow();
            assertThat(oldResult.result()).isEqualTo(SchedulerJobResult.succeeded(new SchedulerJobResult.Summary(5, 0, 0, 0)));
            assertThat(oldResult.advancedAt()).isNotNull();
            assertThat(advancedResult.advancedAt()).isEqualTo(previousMarker.toInstant());
            assertThat(advancedResult.result()).isEqualTo(oldResult.result());
            assertThat(history.executions(new SchedulerHistoryQueries.Filter(SchedulerJobName.of(RETIRED.get(2)), null, null, 0, 10)))
                    .containsExactlyInAnyOrder(oldResult, advancedResult);
            assertThat(journal.find(unrelated).orElseThrow().state()).isEqualTo(SchedulerExecutionState.PENDING);
            assertThat(journal.pruneHistory(Instant.now().minus(7, ChronoUnit.DAYS), 1000)).isZero();
            var old = time(Instant.now().minus(8, ChronoUnit.DAYS));
            jdbc.update("UPDATE scheduler_job_executions SET finished_at=?, advanced_at=? WHERE invocation_id=?", old, old, finished);
            assertThat(journal.pruneHistory(Instant.now().minus(7, ChronoUnit.DAYS), 1000)).isEqualTo(1);
            SystemDataPrunePersistenceChecks.verify(context, jdbc, user);
        }
        var restarted = boot(ds);
        try (var lease = StandaloneTestEnvironment.workspaceLease(restarted); var context = restarted) {
            assertThat(me(context, rawToken)).isEqualTo(200);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM sessions WHERE user_id=?", Integer.class, user)).isEqualTo(1);
            assertSchedules(jdbc);
            assertThat(catalogQueueTask(jdbc)).isEqualTo(previousTask);
            assertThat(context.getBean(SchedulerInvocationJournal.class).find(pending).orElseThrow().state())
                    .isEqualTo(SchedulerExecutionState.DEFERRED);
        }
    }

    private void assertSchedules(JdbcTemplate jdbc) {
        assertThat(jdbc.queryForList("SELECT task_name FROM scheduled_tasks", String.class))
                .doesNotContainAnyElementsOf(RETIRED).containsOnlyOnce("system-data-prune", "catalog-pr-queue");
    }

    private byte[] catalogQueueTask(JdbcTemplate jdbc) {
        return jdbc.queryForObject("SELECT task_data FROM scheduled_tasks WHERE task_name='catalog-pr-queue'", byte[].class);
    }

    private void insertSchedule(JdbcTemplate jdbc, String job, UUID invocation) throws Exception {
        var due = Instant.now().plus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MICROS);
        var task = new SchedulerTaskData(1, job, "global", invocation, due);
        jdbc.update("""
                INSERT INTO scheduled_tasks(task_name, task_instance, task_data, execution_time, picked, version)
                VALUES (?, 'global', ?, ?, FALSE, 1)
                """, job, JSON.writeValueAsBytes(task), time(due));
    }

    private UUID insertInvocation(JdbcTemplate jdbc, String job, String state) {
        var id = UUID.randomUUID();
        var old = time(Instant.now().minus(9, ChronoUnit.DAYS));
        boolean running = state.equals("RUNNING");
        boolean finished = state.equals("SUCCEEDED");
        jdbc.update("""
                INSERT INTO scheduler_job_executions(invocation_id, job_name, instance_id, scheduled_for, target_kind,
                    state, attempt_generation, started_at, last_heartbeat_at, lease_expires_at, finished_at, result_code, result_summary)
                VALUES (?, ?, 'global', ?, 'GLOBAL', ?, ?, ?, ?, ?, ?, ?, ?)
                """, id, job, old, state, running || finished ? 1 : 0,
                running || finished ? old : null, running || finished ? old : null,
                running ? time(Instant.now().plusSeconds(60)) : null, finished ? old : null,
                finished ? "OK" : null, finished ? "{\"processed\":5,\"created\":0,\"skipped\":0,\"failed\":0}" : null);
        return id;
    }

    private void insertOldSession(JdbcTemplate jdbc, UUID user, String token, Instant expires) {
        jdbc.update("INSERT INTO sessions(id,user_id,token,created_at,expires_at) VALUES (?,?,?,CURRENT_TIMESTAMP,?)",
                UUID.randomUUID(), user, token, time(expires));
    }

    private void insertSession(JdbcTemplate jdbc, UUID user, String digest) {
        jdbc.update("INSERT INTO sessions(id,user_id,token_hash,created_at,expires_at) VALUES (?,?,?,CURRENT_TIMESTAMP,?)",
                UUID.randomUUID(), user, digest, time(Instant.now().plus(1, ChronoUnit.DAYS)));
    }

    private static OffsetDateTime time(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    private ServletWebServerApplicationContext boot(DriverManagerDataSource ds) {
        Class<?> application = ds.getUrl().startsWith("jdbc:h2:") ? HgdSdlcApplication.class : ApiApplication.class;
        return (ServletWebServerApplicationContext) StandaloneTestEnvironment.application(application)
                .run("--server.port=0", "--hgsdlc.scheduler.enabled=true",
                        "--hgsdlc.scheduler.polling-interval=30s", "--spring.datasource.url=" + ds.getUrl(),
                        "--spring.datasource.username=" + ds.getUsername(), "--spring.datasource.password=" + ds.getPassword(),
                        "--hgsdlc.worker.workspace-root=" + temp.resolve("workspace"), "--hgsdlc.worker.standalone-id=worker_solo",
                        "--hgsdlc.worker.workspace-volume-id=", "--catalog.seed.repo-url=");
    }

    private String login(ServletWebServerApplicationContext context) throws Exception {
        var request = HttpRequest.newBuilder(endpoint(context, "/api/auth/login"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"username\":\"" + USERNAME + "\",\"password\":\"" + PASSWORD + "\"}"))
                .build();
        var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        return JSON.readTree(response.body()).path("data").path("token").asText();
    }

    private int me(ServletWebServerApplicationContext context, String token) throws Exception {
        var request = HttpRequest.newBuilder(endpoint(context, "/api/auth/me"))
                .header("Authorization", "Bearer " + token).GET().build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private URI endpoint(ServletWebServerApplicationContext context, String path) {
        return URI.create("http://127.0.0.1:" + context.getWebServer().getPort() + path);
    }

    private void migrateBefore(DriverManagerDataSource ds) throws Exception {
        String master;
        try (var input = getClass().getClassLoader().getResourceAsStream(MASTER)) {
            assertThat(input).isNotNull();
            master = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        String include = "  - include:\n      file: db/changelog/159-auth-session-token-hash.sql\n";
        assertThat(master).contains(include);
        Files.writeString(temp.resolve("prior.yaml"), master.substring(0, master.indexOf(include)));
        try (var connection = ds.getConnection(); var resources = new CompositeResourceAccessor(
                new DirectoryResourceAccessor(temp), new ClassLoaderResourceAccessor())) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            new Liquibase("prior.yaml", resources, database).update(new Contexts());
        }
    }
}
