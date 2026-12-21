package ru.hgd.sdlc.bootstrap.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.port.in.ExecutionRunReadUseCase;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunCreationRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.RuntimeModelSelection;
import ru.hgd.sdlc.bootstrap.ApiApplication;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;

import javax.sql.DataSource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers(disabledWithoutDocker = true)
class ApiRolePostgresTest {
    @Container
    static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void productionRoleReadsCatalogPublishedByRegisteredPostgresOwner() throws Exception {
        var application = SpringApplication.from(ApiApplication::main).run(
                "--spring.profiles.active=prod,postgres",
                "--spring.config.import=classpath:scm-defaults.properties",
                "--server.address=127.0.0.1",
                "--app.version=99.1.0",
                "--server.port=0",
                "--spring.datasource.url=" + DATABASE.getJdbcUrl(),
                "--spring.datasource.username=" + DATABASE.getUsername(),
                "--spring.datasource.password=" + DATABASE.getPassword(),
                "--spring.jpa.hibernate.ddl-auto=validate",
                "--runtime.external-gate.secret-store-encryption-key=" + Base64.getEncoder().encodeToString(new byte[32]),
                "--hgsdlc.worker.execution-profile-key=role-test",
                "--auth.initialization.mode=seed",
                "--auth.seed-users[0].username=postgres_role_admin",
                "--auth.seed-users[0].display-name=Postgres role test",
                "--auth.seed-users[0].password=postgres-role-password",
                "--auth.seed-users[0].global-role=ADMIN");
        try (var context = (ServletWebServerApplicationContext) application.getApplicationContext()) {
// плановые задачи идут через планировщик БД; в локальном реестре — только проверка истёкших сессий
            assertThat(context.getBean(JobRegistry.class).registrations())
                    .extracting(registration -> registration.job().name()).containsExactly("session-expiry-sweep");
            assertThat(context.getBeansOfType(ScheduledJobHandler.class).values())
                    .extracting(ScheduledJobHandler::job)
                    .containsExactlyInAnyOrder(SchedulerJobName.RUN_SCHEDULE_DISPATCH,
                            SchedulerJobName.CATALOG_PR_QUEUE, SchedulerJobName.ASSISTANT_CHAT_EXPIRY,
                            SchedulerJobName.SYSTEM_DATA_PRUNE, SchedulerJobName.BENCHMARK_REPORT,
                            SchedulerJobName.USER_ACTIVITY_CLEANUP, SchedulerJobName.USER_ACTIVITY_INTEGRITY_CHECK,
                            SchedulerJobName.NOTIFICATION_DELIVERY, SchedulerJobName.SCHEDULER_WORKER_SYNC,
                            SchedulerJobName.RUN_RETENTION_PURGE);
            var http = new TestRestTemplate();
            var mapper = context.getBean(ObjectMapper.class);
            String base = "http://127.0.0.1:" + context.getWebServer().getPort();
            var headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            var login = http.postForEntity(base + "/api/auth/login", new HttpEntity<>("""
                    {"username":"postgres_role_admin","password":"postgres-role-password"}
                    """, headers), String.class);
            assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
            headers.setBearerAuth(mapper.readTree(login.getBody()).at("/data/token").asText());

            var registry = context.getBean(WorkerRegistryRepository.class);
            var store = context.getBean(WorkerModelCatalogStore.class);
            var profile = context.getBean(RuntimeModelSelection.class).current();
            assertThat(profile.catalogKey()).isEqualTo("agent:qwen");
            var owner = new Identity("role-test-owner", UUID.randomUUID());
            assertThat(registry.insertStarting(new Registration(owner, URI.create("http://127.0.0.1:1"),
                    "/role-test-workspace", profile.executionProfileKey(), 3))).isTrue();
            assertThat(registry.recordSettingsApplied(owner, profile.settingsRevision(), 3)).isTrue();
            assertThat(registry.markReady(owner, profile.settingsRevision())).isTrue();

            String path = base + "/api/settings/coding-agent/models?coding_agent=qwen";
            assertThat(http.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), String.class)
                    .getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            Duration fresh = Duration.ofMinutes(2);
            var checkId = store.readOrRequest(profile).checkId().orElseThrow();
            var claim = store.claim(profile, owner, fresh, checkId).orElseThrow();
            assertThat(store.finish(claim, WorkerModelCatalogStore.Outcome.PUBLISH,
                    List.of(new AcpModelInfo("model-from-postgres", "PostgreSQL model", null)), fresh)).isTrue();

            var published = http.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), String.class);
            assertThat(published.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(mapper.readTree(published.getBody()).at("/data/models/0/model_id").asText())
                    .isEqualTo("model-from-postgres");
            assertBenchmarkCaseCommands(context, http, mapper, base, headers, owner.workerId());
        }
    }

    private static void assertBenchmarkCaseCommands(ServletWebServerApplicationContext context, TestRestTemplate http,
            ObjectMapper mapper, String base, HttpHeaders headers, String workerId) throws Exception {
        UUID project = UUID.randomUUID();
        UUID basket = UUID.randomUUID();
        UUID definition = UUID.randomUUID();
        UUID benchmark = UUID.randomUUID();
        UUID retryCase = UUID.randomUUID();
        UUID pendingCase = UUID.randomUUID();
        UUID activeCase = UUID.randomUUID();
        Instant now = Instant.now();
        context.getBean(ProjectRepository.class).save(Project.builder().id(project).name("API benchmark commands")
                .teamId(Project.DEFAULT_TEAM_ID).status(ProjectStatus.ACTIVE).createdAt(now).updatedAt(now).build());
        var transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        var runs = context.getBean(OwnedRunCreationRepository.class);
        UUID source = UUID.randomUUID();
        UUID completed = UUID.randomUUID();
        UUID running = UUID.randomUUID();
        transactions.executeWithoutResult(ignored -> {
            runs.insertRun(benchmarkInput(project, source, RunStatus.COMPLETED, RunLaunchSource.PRODUCT_UI, now), workerId);
            runs.insertRun(benchmarkInput(project, completed, RunStatus.COMPLETED, RunLaunchSource.BENCHMARK, now), workerId);
            runs.insertRun(benchmarkInput(project, running, RunStatus.RUNNING, RunLaunchSource.BENCHMARK, now), workerId);
        });

        var database = context.getBean(DataSource.class);
        writeBenchmarkFixture(database, """
                INSERT INTO benchmark_baskets(id, project_id, reference_flow, repository_aliases_json, created_by,
                    created_at, updated_at)
                VALUES (?, ?, 'flow@1', '[]', 'test', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, basket, project);
        writeBenchmarkFixture(database, """
                INSERT INTO benchmarks(id, project_id, basket_id, config_json, created_by, created_at, updated_at)
                VALUES (?, ?, ?, '{}', 'test', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, definition, project, basket);
        writeBenchmarkFixture(database, """
                INSERT INTO benchmark_runs(id, project_id, basket_id, reference_flow, challenger_flow, comparison_mode,
                    gate_mode, status, config_json, created_by, created_at, benchmark_id)
                VALUES (?, ?, ?, 'flow@1', 'flow@1', 'SELF_FLOW', 'AUTOMATIC', 'RUNNING', '{}',
                    'test', CURRENT_TIMESTAMP, ?)
                """, benchmark, project, basket, definition);
        writeBenchmarkCase(database, retryCase, benchmark, 1, source, completed, "EVALUATION_FAILED", workerId);
        writeBenchmarkCase(database, pendingCase, benchmark, 2, source, null, "PENDING", workerId);
        writeBenchmarkCase(database, activeCase, benchmark, 3, source, running, "RUNNING", workerId);
        writeBenchmarkFixture(database, """
                INSERT INTO benchmark_case_evidence(id, run_case_id, root_path, manifest_json, manifest_sha256, created_at)
                VALUES (?, ?, '/role-test/frozen', '{}', 'test', CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), retryCase);

        String path = base + "/api/benchmark/runs/" + benchmark + "/cases/";
        String retry = path + retryCase + "/judge/retry";
        var unauthenticated = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(retry))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.discarding());
        assertThat(unauthenticated.statusCode()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
        var retried = http.postForEntity(retry, new HttpEntity<>(headers), String.class);
        assertThat(retried.getStatusCode()).as("Judge retry response %s", retried.getBody()).isEqualTo(HttpStatus.OK);
        var retryState = mapper.readTree(retried.getBody()).at("/data/run/cases/0");
        assertThat(retryState.path("id").asText()).isEqualTo(retryCase.toString());
        assertThat(retryState.path("status").asText()).isEqualTo("JUDGING");
        assertThat(retryState.path("judgeStatus").asText()).isEqualTo("PENDING");
        assertThat(http.postForEntity(retry, new HttpEntity<>(headers), String.class).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);

        var cancelled = http.postForEntity(path + pendingCase + "/cancel", new HttpEntity<>(headers), String.class);
        assertThat(cancelled.getStatusCode()).as("Case cancel response %s", cancelled.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(cancelled.getBody()).at("/data/cases/1/status").asText()).isEqualTo("CANCELLED");
        var stop = http.postForEntity(path + activeCase + "/cancel", new HttpEntity<>(headers), String.class);
        assertThat(stop.getStatusCode()).as("Candidate stop response %s", stop.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(context.getBean(ExecutionRunReadUseCase.class).findRun(running).getStatus()).isEqualTo(RunStatus.STOPPING);
        assertThat(http.postForEntity(path + UUID.randomUUID() + "/cancel", new HttpEntity<>(headers), String.class)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertBenchmarkDecision(database, http, mapper, base, headers, benchmark);
    }

    private static void assertBenchmarkDecision(DataSource database, TestRestTemplate http, ObjectMapper mapper,
            String base, HttpHeaders headers, UUID benchmark) throws Exception {
        UUID recommendation = UUID.randomUUID();
        UUID comparison = UUID.randomUUID();
        writeBenchmarkFixture(database, """
                INSERT INTO benchmark_comparison_snapshots(id, benchmark_run_id, version_no, schema_hash,
                    evaluation_ids_json, summary_json, created_at)
                VALUES (?, ?, 1, 'test', '[]', '{}', CURRENT_TIMESTAMP)
                """, comparison, benchmark);
        writeBenchmarkFixture(database, """
                INSERT INTO benchmark_recommendations(id, benchmark_run_id, comparison_snapshot_id,
                    recommended_flow, reason, created_at)
                VALUES (?, ?, ?, 'flow@1', 'Bigger score', CURRENT_TIMESTAMP)
                """, recommendation, benchmark, comparison);

        String path = base + "/api/benchmark/runs/" + benchmark + "/recommendations/";
        var request = new HttpEntity<>("""
                {"decision":"accept","comment":"Reviewed comparison"}
                """, headers);
        assertThat(http.postForEntity(path + UUID.randomUUID() + "/decisions", request, String.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        String url = path + recommendation + "/decisions";
        var response = http.postForEntity(url, request, String.class);
        assertThat(response.getStatusCode()).as("Recommendation decision response %s", response.getBody())
                .isEqualTo(HttpStatus.OK);
        var decision = mapper.readTree(response.getBody()).path("data");
        assertThat(decision.path("decision").asText()).isEqualTo("ACCEPT");
        assertThat(decision.path("actor").asText()).isEqualTo("postgres_role_admin");
        assertThat(decision.path("recommendedFlow").asText()).isEqualTo("flow@1");
        assertThat(http.postForEntity(url, request, String.class).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        var stored = http.exchange(base + "/api/benchmark/runs/" + benchmark + "/report", HttpMethod.GET,
                new HttpEntity<>(headers), String.class);
        assertThat(stored.getStatusCode()).isEqualTo(HttpStatus.OK);
        var decisions = mapper.readTree(stored.getBody()).at("/data/decisions");
        assertThat(decisions).hasSize(1);
        assertThat(decisions.get(0).path("id")).isEqualTo(decision.path("id"));
        assertThat(decisions.get(0).path("comment").asText()).isEqualTo("Reviewed comparison");
    }

    private static RunEntity benchmarkInput(UUID project, UUID id, RunStatus status, RunLaunchSource source, Instant now) {
        return RunEntity.builder().id(id).projectId(project).targetBranch("main").flowCanonicalName("flow@1")
                .flowSnapshotJson("{}").status(status).launchSource(source).benchmarkProtected(source == RunLaunchSource.BENCHMARK)
                .currentNodeId("done").featureRequest("Compare outputs").createdAt(now).createdBy("test").build();
    }

    private static void writeBenchmarkCase(DataSource database, UUID id, UUID benchmark, int ordinal, UUID source,
            UUID candidate, String status, String workerId) throws Exception {
        writeBenchmarkFixture(database, """
                INSERT INTO benchmark_run_cases(id, benchmark_run_id, ordinal, source_run_id, source_run_uuid,
                    candidate_run_id,candidate_run_uuid, source_manifest_json, feature_request, status, judge_status,
                    availability_status, worker_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, '{}', 'Compare outputs', ?, 'NOT_RUN', 'HEALTHY', ?)
                """, id, benchmark, ordinal, source, source, candidate, candidate, status, workerId);
    }

    private static void writeBenchmarkFixture(DataSource database, String sql, Object... args) throws Exception {
        try (var connection = database.getConnection(); var statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                statement.setObject(i + 1, args[i]);
            }
            assertThat(statement.executeUpdate()).isEqualTo(1);
        }
    }
}
