package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManagerFactory;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.actuate.beans.BeansEndpoint;
import org.springframework.boot.actuate.web.mappings.servlet.DispatcherServletsMappingDescriptionProvider;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.data.repository.core.support.RepositoryFactoryInformation;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.shared.secret.SecretStorePort;
import ru.hgd.sdlc.application.auth.SessionTokenHasher;
import ru.hgd.sdlc.application.auth.port.in.AuthSessionCleanup;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.adapters.http.auth.AuthenticationEvents;
import ru.hgd.sdlc.adapters.http.auth.SecurityChainExtension;
import ru.hgd.sdlc.adapters.internal.worker.WorkerObservabilityController;
import ru.hgd.sdlc.adapters.persistence.execution.WorkerRegistryRepositoryImpl;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.adapters.persistence.scheduling.JdbcSchedulerInvocationJournal;
import ru.hgd.sdlc.adapters.internal.scheduler.SchedulerWorkerAdmissionAdapter;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicketStore;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeDefaults;
import ru.hgd.sdlc.application.benchmark.BenchmarkReportQueries;
import ru.hgd.sdlc.application.benchmark.BenchmarkReportPublication;
import ru.hgd.sdlc.application.benchmark.BenchmarkRunQueries;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkDispatcher;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkGateDispatch;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkEvidenceService;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudge;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunCreationRepository;
import ru.hgd.sdlc.application.execution.port.out.RunEventPublisher;
import ru.hgd.sdlc.application.assistant.port.out.AssistantEventPublisher;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.RunScheduleDispatchJob;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.serverstate.port.out.LocalWorkerObservability;
import ru.hgd.sdlc.application.project.port.in.ProjectAccess;
import ru.hgd.sdlc.application.scheduling.WorkerSchedulerReceiver;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationExecutor;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerJobResult;
import ru.hgd.sdlc.application.scheduling.SchedulerExecutionState;
import ru.hgd.sdlc.application.scheduling.SchedulerTaskData;
import ru.hgd.sdlc.application.scheduling.SchedulerTarget;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricSamplerJob;
import ru.hgd.sdlc.application.settings.SettingsWriteOperations;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.webhook.port.in.RunWebhookSelection;
import ru.hgd.sdlc.application.webhook.port.in.WebhookUseCase;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricSamplerService;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import javax.sql.DataSource;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

@Testcontainers(disabledWithoutDocker = true)
class WorkerRolePostgresTest {
    @Container
    static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");

    @TempDir
    Path root;

    @Test
    void productionRoleRegistersReadyAndLeavesGlobalSchedulingToControlPlane() throws Exception {
        var controlDataSource = new DriverManagerDataSource(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
        var migrate = new SpringLiquibase();
        migrate.setDataSource(controlDataSource);
        migrate.setChangeLog("classpath:db/changelog/db.changelog-master.yaml");
        migrate.afterPropertiesSet();
        String workerPassword = UUID.randomUUID() + "abcdefgh";
        String grants = Files.readString(Path.of("..", "..", "deploy", "k8s", "worker-postgres.sql"))
                .replace(":'worker_password'", "'" + workerPassword + "'");
        try (var connection = controlDataSource.getConnection(); var statement = connection.createStatement()) {
            statement.execute(grants);
        }
        var controlJdbc = new JdbcTemplate(controlDataSource);
        UUID secretId = UUID.randomUUID();
        byte[] value = "worker-role-fixture-token".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] nonce = new byte[12];
        new java.security.SecureRandom().nextBytes(nonce);
        var cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, new javax.crypto.spec.SecretKeySpec(new byte[32], "AES"),
                new javax.crypto.spec.GCMParameterSpec(128, nonce));
        byte[] ciphertext = cipher.doFinal(value);
        String encoded = "v1:" + Base64.getEncoder().encodeToString(java.nio.ByteBuffer
                .allocate(nonce.length + ciphertext.length).put(nonce).put(ciphertext).array());
        controlJdbc.update("INSERT INTO secret_store_entries(id,ciphertext,created_at) VALUES (?,?,CURRENT_TIMESTAMP)",
                secretId, encoded);
        UUID volume = UUID.randomUUID();
        Files.writeString(root.resolve(".hgsdlc-volume-id"), volume.toString());
        int port;
        int schedulerPort;
        try (var socket = new ServerSocket(0, 0, InetAddress.getLoopbackAddress());
             var privateSocket = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
            port = socket.getLocalPort();
            schedulerPort = privateSocket.getLocalPort();
        }
        URI endpoint = URI.create("http://127.0.0.1:" + port);
        var profile = Files.writeString(root.resolve("profile.yaml"),
                "codex: {connection: {baseUrl: https://gateway.invalid/v1, apiKeyFile: codex-key, defaultModel: test}}");
        Files.writeString(root.resolve("codex-key"), UUID.randomUUID().toString());
        var application = SpringApplication.from(WorkerApplication::main).with(ProcessFixture.class).run(
                "--HGSDLC_AGENT_PROFILE_FILE=" + profile,
                "--spring.profiles.active=prod,postgres",
                "--spring.config.import=classpath:scm-defaults.properties",
                "--server.address=127.0.0.1",
                "--app.version=99.1.0",
                "--server.port=" + port,
                "--hgsdlc.scheduler.internal-port=" + schedulerPort,
                "--spring.datasource.url=" + DATABASE.getJdbcUrl(),
                "--spring.datasource.username=hgsdlc_worker",
                "--spring.datasource.password=" + workerPassword,
                "--spring.liquibase.enabled=false",
                "--hgsdlc.worker.operator-recovery-enabled=true",
                "--spring.jpa.hibernate.ddl-auto=validate",
                "--runtime.external-gate.secret-store-encryption-key=" + Base64.getEncoder().encodeToString(new byte[32]),
                "--management.endpoint.health.probes.enabled=true",
                "--management.endpoint.health.group.readiness.include=readinessState,db,workerWriterFence",
                "--hgsdlc.worker.id=worker-role-postgres",
                "--hgsdlc.worker.workspace-root=" + root,
                "--hgsdlc.worker.workspace-volume-id=" + volume,
                "--hgsdlc.worker.execution-profile-key=role-test",
                "--hgsdlc.worker.endpoint=" + endpoint,
                // база журнала действий недоступна: у worker её нет, и на его запуск это не влияет
                "--user-audit.store.url=jdbc:postgresql://127.0.0.1:1/unreachable");
        try (var context = (ServletWebServerApplicationContext) application.getApplicationContext()) {
            var session = context.getBean(WorkerRegistrationSession.class);
            var registry = context.getBean(WorkerRegistryRepository.class);
            assertThat(session.acceptsWork()).isTrue();
            var owner = registry.findByWorkerId(session.identity().workerId()).orElseThrow();
            assertThat(owner.state()).isEqualTo(State.READY);
            assertThat(owner.registration().identity()).isEqualTo(session.identity());
            assertThat(owner.settingsAppliedRevision()).isNotNull();
            assertThat(context.getBeansOfType(RunScheduleDispatchJob.class)).isEmpty();
            assertThat(context.containsBean("workerScheduleLeadership")).isFalse();
            assertThat(context.getBean(WorkerSchedulerReceiver.class)).isNotNull();
            assertThat(context.getBean(SchedulerInvocationExecutor.class)).isNotNull();
            assertThat(context.getBeansOfType(WorkerRuntimeLifecycle.class)).hasSize(1);
            assertThat(context.getBeansOfType(RuntimeStartupAdmission.class)).hasSize(1);
            assertThat(context.getBeansOfType(ProjectAccess.class)).containsOnlyKeys("projectAuthorization");
            assertThat(context.getBean(RuntimeStartupAdmission.class).isReady()).isTrue();
            assertThat(context.getBeansOfType(DataSource.class)).containsOnlyKeys("dataSource");
            assertThat(context.getBeansOfType(SecretStorePort.class)).hasSize(1);
            var secretStore = context.getBean(SecretStorePort.class);
            String secretReference = "encdb://" + secretId;
            assertThat(secretStore.resolve(secretReference)).isEqualTo(value);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> secretStore.store(value))
                    .isInstanceOf(RuntimeException.class);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> secretStore.delete(secretReference))
                    .isInstanceOf(RuntimeException.class);
            assertThat(secretStore.resolve(secretReference)).isEqualTo(value);
            assertThat(context.getBeansOfType(EntityManagerFactory.class)).containsOnlyKeys("entityManagerFactory");
            var entities = context.getBean(EntityManagerFactory.class).getMetamodel().getEntities();
            assertThat(entities).hasSize(51);
            assertThat(context.getBeansOfType(PlatformTransactionManager.class)).containsOnlyKeys("transactionManager");
            assertThat(context.getBeansOfType(RepositoryFactoryInformation.class).values()).hasSize(50)
                    .extracting(factory -> factory.getRepositoryInformation().getRepositoryInterface())
                    .doesNotHaveDuplicates();
            assertThat(context.getBeansOfType(RunEventPublisher.class)).hasSize(1);
            assertThat(context.getBeansOfType(AssistantEventPublisher.class)).hasSize(1);
            assertThat(context.getBean(JobRegistry.class).registrations()).extracting(registration -> registration.job().name())
                    .containsExactlyInAnyOrder("acp-deferred-cleanup", "mcp-diagnostic-cleanup",
                            "server-metric-sample", "worker-heartbeat", "worker-run-queue", "workspace-cleanup-queue");
            // журнала действий в роли worker нет при работающем планировщике: очистка журнала описана в общем
            // каталоге задач, но её обработчик здесь не зарегистрирован; у общей security-цепочки нет ни
            // слушателя событий аутентификации, ни расширений журнала
            assertThat(SchedulerJobName.USER_ACTIVITY_CLEANUP).isNotNull();
            assertThat(context.getBeanProvider(AuthenticationEvents.class).getIfAvailable()).isNull();
            assertThat(context.getBeanProvider(SecurityChainExtension.class).getIfAvailable()).isNull();
            assertThat(context.getBean(LocalWorkerObservability.class)).isNotNull();
            assertThat(context.getBean(WorkerObservabilityController.class)).isNotNull();
            assertThat(context.getBean(ServerMetricSamplerJob.class)).isNotNull();
            assertThat(context.getBeansOfType(SystemSettingStore.class)).isEmpty();
            assertThat(context.getBeansOfType(SettingsWriteOperations.class)).isEmpty();
            assertThat(context.getBeansOfType(AuthSessionCleanup.class)).isEmpty();
            assertThat(context.getBeansOfType(WebhookUseCase.class)).isEmpty();
            assertThat(context.getBeansOfType(RunWebhookSelection.class)).hasSize(1);
            context.getBean(ServerMetricSamplerService.class).tick();
            assertThat(context.getBean(JdbcTemplate.class).queryForObject(
                    "SELECT count(*) FROM worker_metric_samples WHERE incarnation_id = ?", Long.class,
                    session.identity().incarnationId())).isPositive();
            context.getBean(OwnedBenchmarkGateDispatch.class).tick();
            assertThat(context.getBean(JdbcTemplate.class).queryForObject(
                    "SELECT schedule_leader FROM run_workers WHERE worker_id = ?", Boolean.class,
                    session.identity().workerId())).isFalse();

            try (var http = HttpClient.newHttpClient()) {
                var response = http.send(HttpRequest.newBuilder(endpoint.resolve("/actuator/health/readiness"))
                        .timeout(Duration.ofSeconds(5)).GET().build(), HttpResponse.BodyHandlers.ofString());
                assertThat(response.statusCode()).isEqualTo(200);
                assertThat(context.getBean(ObjectMapper.class).readTree(response.body()).path("status").asText())
                        .isEqualTo("UP");
                assertOwnerObservabilityProtocol(http, endpoint, context.getBean(ObjectMapper.class), controlJdbc,
                        session.identity());
            }
            if ("true".equals(System.getenv("HGSDLC_TEST_COMPOSITION_INVENTORY"))) {
                var mapper = context.getBean(ObjectMapper.class);
                System.out.println("COMPOSITION worker-postgres,scheduler=true BEANS "
                        + mapper.writeValueAsString(new BeansEndpoint(context).beans()));
                System.out.println("COMPOSITION worker-postgres,scheduler=true ROUTES "
                        + mapper.writeValueAsString(new DispatcherServletsMappingDescriptionProvider().describeMappings(context)));
                System.out.println("COMPOSITION worker-postgres,scheduler=true ENTITIES "
                        + mapper.writeValueAsString(entities.stream().map(entity -> entity.getJavaType().getName()).sorted().toList()));
            }
            verifyBenchmarkWorkerRouting(context, session, controlJdbc);
        }
    }

    private static void assertOwnerObservabilityProtocol(HttpClient http, URI endpoint, ObjectMapper mapper,
            JdbcTemplate controlJdbc, Identity owner) throws Exception {
        // The real restricted Worker DB role authenticates a presented session through its approved SQL function.
        UUID userId = UUID.randomUUID();
        String token = UUID.randomUUID().toString();
        controlJdbc.update("""
                INSERT INTO users (id, username, display_name, global_role, enabled, created_at)
                VALUES (?, 'worker-role-observer', 'Worker role observer', 'ADMIN', TRUE, CURRENT_TIMESTAMP)
                """, userId);
        controlJdbc.update("INSERT INTO user_roles (user_id, role) VALUES (?, 'ADMIN')", userId);
        UUID sessionId = UUID.randomUUID();
        String digest = SessionTokenHasher.hash(token);
        controlJdbc.update("""
                INSERT INTO sessions (id, user_id, token_hash, expires_at, created_at)
                VALUES (?, ?, ?, CURRENT_TIMESTAMP + interval '10 minutes', CURRENT_TIMESTAMP)
                """, sessionId, userId, digest);

        var denied = http.send(diskRequest(endpoint, owner, UUID.randomUUID().toString()),
                HttpResponse.BodyHandlers.ofString());
        assertThat(denied.statusCode()).isEqualTo(401);
        assertThat(denied.headers().firstValue("X-HGSDLC-Worker-Protocol-Version")).isEmpty();
        assertThat(mapper.readTree(denied.body()).at("/error/code").asText()).isEqualTo("unauthorized");
        assertThat(http.send(diskRequest(endpoint, owner, digest), HttpResponse.BodyHandlers.ofString())
                .statusCode()).isEqualTo(401);

        var response = http.send(diskRequest(endpoint, owner, token), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("X-HGSDLC-Worker-Protocol-Version")).contains("1");
        assertThat(mapper.readTree(response.body()).path("workerId").asText()).isEqualTo(owner.workerId());
        assertThat(mapper.readTree(response.body()).path("incarnationId").asText()).isEqualTo(owner.incarnationId().toString());

        var stale = new Identity(owner.workerId(), UUID.randomUUID());
        var staleResponse = http.send(diskRequest(endpoint, stale, token), HttpResponse.BodyHandlers.ofString());
        assertThat(staleResponse.statusCode()).isEqualTo(503);
        assertThat(staleResponse.headers().firstValue("X-HGSDLC-Worker-Protocol-Version")).contains("1");
        assertThat(mapper.readTree(staleResponse.body()).at("/error/code").asText()).isEqualTo("run_worker_unavailable");

        var invalidVersion = HttpRequest.newBuilder(endpoint.resolve("/internal/worker/observability/disk"))
                .timeout(Duration.ofSeconds(5))
                .header("Authorization", "Bearer " + token)
                .header("X-HGSDLC-Worker-Protocol-Version", "2")
                .header("Content-Type", "multipart/form-data")
                .method("GET", HttpRequest.BodyPublishers.ofString("missing multipart boundary"))
                .build();
        var invalidVersionResponse = http.send(invalidVersion, HttpResponse.BodyHandlers.ofString());
        assertThat(invalidVersionResponse.statusCode()).isEqualTo(400);
        assertThat(invalidVersionResponse.headers().firstValue("X-HGSDLC-Worker-Protocol-Version")).contains("1");
        assertThat(mapper.readTree(invalidVersionResponse.body()).at("/error/code").asText())
                .isEqualTo("UNSUPPORTED_WORKER_PROTOCOL_VERSION");

        controlJdbc.update("UPDATE sessions SET expires_at = CURRENT_TIMESTAMP - interval '1 minute' WHERE id = ?", sessionId);
        assertThat(http.send(diskRequest(endpoint, owner, token), HttpResponse.BodyHandlers.ofString())
                .statusCode()).isEqualTo(401);
        controlJdbc.update("UPDATE sessions SET expires_at = CURRENT_TIMESTAMP + interval '1 minute' WHERE id = ?", sessionId);
        controlJdbc.update("DELETE FROM sessions WHERE id = ?", sessionId);
        assertThat(http.send(diskRequest(endpoint, owner, token), HttpResponse.BodyHandlers.ofString())
                .statusCode()).isEqualTo(401);
    }

    private static HttpRequest diskRequest(URI endpoint, Identity owner, String token) {
        return HttpRequest.newBuilder(endpoint.resolve("/internal/worker/observability/disk"))
                .timeout(Duration.ofSeconds(5))
                .header("Authorization", "Bearer " + token)
                .header("X-HGSDLC-Worker-Protocol-Version", "1")
                .header("X-HGSDLC-Worker-Id", owner.workerId())
                .header("X-HGSDLC-Worker-Incarnation", owner.incarnationId().toString())
                .GET().build();
    }

    private static void verifyBenchmarkWorkerRouting(ServletWebServerApplicationContext context,
            WorkerRegistrationSession session, JdbcTemplate jdbc) throws Exception {
        String workerId = session.identity().workerId();
        UUID project = UUID.randomUUID();
        UUID basket = UUID.randomUUID();
        UUID definition = UUID.randomUUID();
        UUID run = UUID.randomUUID();
        UUID judgeCase = UUID.randomUUID();
        UUID evidenceCase = UUID.randomUUID();
        UUID dispatchCase = UUID.randomUUID();
        UUID judge = UUID.randomUUID();
        Instant now = Instant.now();
        UUID provider = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO scm_providers(id,name,scm_provider,created_at,updated_at)
                VALUES (?, 'Worker benchmark SCM', 'github', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, provider);
        jdbc.update("""
                INSERT INTO projects(id,name,team_id,status,scm_provider_id,created_at,updated_at)
                VALUES (?, 'Worker benchmark test', ?, 'ACTIVE', ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, project, Project.DEFAULT_TEAM_ID, provider);
        var source = createBenchmarkSource(context, session, jdbc, project, now);
        jdbc.update("""
                INSERT INTO benchmark_baskets(id, project_id, reference_flow, repository_aliases_json,
                    created_by, created_at, updated_at)
                VALUES (?, ?, 'flow@1', '[]', 'test', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, basket, project);
        jdbc.update("""
                INSERT INTO benchmarks(id, project_id, basket_id, config_json, created_by, created_at, updated_at)
                VALUES (?, ?, ?, '{}', 'test', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, definition, project, basket);
        jdbc.update("""
                INSERT INTO benchmark_runs(id, project_id, basket_id, reference_flow, challenger_flow, comparison_mode,
                    gate_mode, status, config_json, created_by, created_at, benchmark_id)
                VALUES (?, ?, ?, 'flow@1', 'flow@1', 'SELF_FLOW', 'AUTOMATIC', 'RUNNING', '{"repository_aliases":["main"]}',
                    'test', CURRENT_TIMESTAMP, ?)
                """, run, project, basket, definition);
        jdbc.update("""
                INSERT INTO benchmark_judge_configs(id, benchmark_run_id, name, model, instruction, skills_json,
                    subagents_json, schema_json, schema_hash, created_at)
                VALUES (?, ?, 'Judge', 'test', 'Judge the case', '[]', '[]', ?, 'test', CURRENT_TIMESTAMP)
                """, judge, run, BenchmarkJudgeDefaults.CORE_SCHEMA);
        jdbc.update("UPDATE benchmark_runs SET judge_config_id=? WHERE id=?", judge, run);
        insertUnlinkedBenchmarkCase(jdbc, run, judgeCase, workerId, 1, "JUDGING", "PENDING");
        insertUnlinkedBenchmarkCase(jdbc, run, evidenceCase, workerId, 2, "EVIDENCE_PENDING", "NOT_RUN");

        jdbc.update("""
                INSERT INTO benchmark_run_cases(id, benchmark_run_id, ordinal, source_run_id, source_run_uuid,
                    source_manifest_json, feature_request, status, judge_status, availability_status, worker_id)
                VALUES (?, ?, 3, ?, ?, '{}', 'Compare outputs', 'PENDING', 'NOT_RUN', 'HEALTHY', ?)
                """, dispatchCase, run, source, source, workerId);

        var dispatcher = context.getBean(OwnedBenchmarkDispatcher.class);
        context.getBean(OwnedBenchmarkJudge.class).tick();
        context.getBean(OwnedBenchmarkEvidenceService.class).collectPending();
        String runStatus = "SELECT status FROM benchmark_runs WHERE id=?";
        for (int attempt = 0; attempt < 200; attempt++) {
            if ("COMPLETED".equals(jdbc.queryForObject(runStatus, String.class, run))) {
                break;
            }
            dispatcher.tick();
            Thread.sleep(50);
        }
        assertThat(jdbc.queryForObject(runStatus, String.class, run)).isEqualTo("COMPLETED");
        String caseStatus = "SELECT status FROM benchmark_run_cases WHERE id=?";
        String caseError = "SELECT error_message FROM benchmark_run_cases WHERE id=?";
        assertThat(jdbc.queryForObject(caseStatus, String.class, judgeCase)).isEqualTo("EVIDENCE_FAILED");
        assertThat(jdbc.queryForObject(caseError, String.class, judgeCase))
                .isEqualTo("Source or candidate Run explicitly purged");
        assertThat(jdbc.queryForObject(caseStatus, String.class, evidenceCase)).isEqualTo("EVIDENCE_FAILED");
        assertThat(jdbc.queryForObject(caseError, String.class, evidenceCase))
                .isEqualTo("Source or candidate Run was explicitly purged");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM benchmark_evaluations WHERE run_case_id=?", Integer.class,
                judgeCase)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM benchmark_case_evidence WHERE run_case_id=?", Integer.class,
                evidenceCase)).isZero();
        var candidate = jdbc.queryForMap("""
                SELECT c.status AS case_status, c.error_code AS case_error, r.status AS run_status,
                    r.launch_source, r.worker_id
                FROM benchmark_run_cases c JOIN runs r ON r.id=c.candidate_run_id
                WHERE c.id=? AND c.candidate_run_id=c.candidate_run_uuid
                """, dispatchCase);
        assertThat(candidate).containsEntry("case_status", "FAILED").containsEntry("case_error", "PREPARATION_FAILED")
                .containsEntry("run_status", "FAILED").containsEntry("launch_source", "BENCHMARK")
                .containsEntry("worker_id", workerId);
        verifyBenchmarkReports(context, jdbc, project, basket, definition, run, workerId);
    }

    private static void verifyBenchmarkReports(ServletWebServerApplicationContext context, JdbcTemplate jdbc,
            UUID project, UUID basket, UUID definition, UUID unavailableRun, String workerId) {
        UUID comparableRun = UUID.randomUUID();
        UUID runCase = UUID.randomUUID();
        UUID judge = UUID.randomUUID();
        UUID evaluation = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO benchmark_runs(id, project_id, basket_id, reference_flow, challenger_flow, comparison_mode,
                    gate_mode, status, config_json, created_by, created_at, benchmark_id)
                VALUES (?, ?, ?, 'flow@1', 'flow@2', 'OTHER_FLOW', 'AUTOMATIC', 'COMPLETED', '{}',
                    'test', CURRENT_TIMESTAMP, ?)
                """, comparableRun, project, basket, definition);
        jdbc.update("""
                INSERT INTO benchmark_judge_configs(id, benchmark_run_id, name, model, instruction, skills_json,
                    subagents_json, schema_json, schema_hash, created_at)
                VALUES (?, ?, 'Judge', 'test', 'Judge the case', '[]', '[]', ?, 'comparison-schema', CURRENT_TIMESTAMP)
                """, judge, comparableRun, BenchmarkJudgeDefaults.CORE_SCHEMA);
        jdbc.update("UPDATE benchmark_runs SET judge_config_id=? WHERE id=?", judge, comparableRun);
        insertUnlinkedBenchmarkCase(jdbc, comparableRun, runCase, workerId, 1, "EVALUATED", "VALID");
        jdbc.update("""
                INSERT INTO benchmark_evaluations(id, run_case_id, judge_config_id, attempt_no, status, schema_hash,
                    model, instruction_hash, skills_json, subagents_json, reference_result_json,
                    challenger_result_json, validation_errors_json, created_at)
                VALUES (?, ?, ?, 1, 'VALID', 'comparison-schema', 'test', 'test', '[]', '[]', ?, ?, '[]',
                    CURRENT_TIMESTAMP)
                """, evaluation, runCase, judge, """
                {"completeness":80,"correctness":85,"test_coverage":80,"critical_vulnerabilities":0,"critical_errors":0}
                """, """
                {"completeness":95,"correctness":95,"test_coverage":95,"critical_vulnerabilities":0,"critical_errors":0,
                 "verdict":"PASS","summary":"Improved","findings":[]}
                """);

        assertThat(context.containsBean("workerBenchmarkReportTimer")).isFalse();
        assertThat(context.getBeansOfType(BenchmarkReportPublication.class)).isEmpty();
        assertThat(context.getBeansOfType(BenchmarkReportQueries.class)).hasSize(1);
        assertThat(context.getBeansOfType(ScheduledJobHandler.class).values())
                .noneMatch(handler -> handler.job() == SchedulerJobName.BENCHMARK_REPORT);
        assertThat(jdbc.queryForObject("""
                SELECT has_column_privilege('hgsdlc_worker', 'benchmark_runs', 'report_checked_resource_version', 'UPDATE')
                """, Boolean.class)).isFalse();
        assertThat(jdbc.queryForObject("""
                SELECT has_column_privilege('hgsdlc_worker', 'benchmark_runs', 'resource_version', 'UPDATE')
                """, Boolean.class)).isTrue();
        // The Control Plane publishes against the same business DB through a fenced global invocation.
        var controlDataSource = new DriverManagerDataSource(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
        var controlTransactions = new DataSourceTransactionManager(controlDataSource);
        var controlJdbc = new JdbcTemplate(controlDataSource);
        var controlJournal = new JdbcSchedulerInvocationJournal(controlJdbc, controlTransactions,
                new SchedulerWorkerAdmissionAdapter(new WorkerRegistryRepositoryImpl(new NamedParameterJdbcTemplate(controlDataSource),
                        org.mockito.Mockito.mock(WorkerSettingQueries.class))));
        var json = new ObjectMapper();
        var publication = new BenchmarkReportPublication(controlJdbc, json, new BenchmarkRunQueries(controlJdbc, json),
                new BenchmarkJudgeDefaults(json));
        var reportHandler = new ScheduledJobHandler() {
            @Override public SchedulerJobName job() { return SchedulerJobName.BENCHMARK_REPORT; }
            @Override public SchedulerJobResult execute(Context invocation) {
                var summary = publication.publishFenced(operation -> invocation.transaction(operation::getAsBoolean));
                return SchedulerJobResult.succeeded(new SchedulerJobResult.Summary(summary.processed(), summary.created(),
                        summary.skipped(), summary.failed()));
            }
        };
        try (var controlExecutor = new SchedulerInvocationExecutor(controlJournal, List.of(reportHandler),
                Duration.ofSeconds(30), Duration.ofSeconds(5))) {
            for (int attempt = 0; attempt < 2; attempt++) {
                var task = SchedulerTaskData.create(SchedulerJobName.BENCHMARK_REPORT, null, Instant.now());
                controlJournal.createOrRead(task);
                var execution = controlExecutor.execute(task.invocationId(), SchedulerTarget.global());
                assertThat(execution.state()).isEqualTo(SchedulerExecutionState.SUCCEEDED);
                assertThat(execution.result().summary()).isEqualTo(attempt == 0
                        ? new SchedulerJobResult.Summary(2, 2, 0, 0) : SchedulerJobResult.Summary.EMPTY);
            }
        }

        var reports = context.getBean(BenchmarkReportQueries.class);
        var comparable = reports.get(comparableRun);
        assertThat(comparable.summary().path("comparable_cases").asInt()).isOne();
        assertThat(comparable.summary().path("evaluation_ids").get(0).asText()).isEqualTo(evaluation.toString());
        assertThat(comparable.recommendation().flow()).isEqualTo("flow@2");
        assertThat(comparable.evaluations()).extracting(BenchmarkReportQueries.Evaluation::id).containsExactly(evaluation);
        var unavailable = reports.get(unavailableRun);
        assertThat(unavailable.summary().path("comparable_cases").asInt()).isZero();
        assertThat(unavailable.recommendation()).isNull();
        assertThat(jdbc.queryForList("""
                SELECT version_no FROM benchmark_comparison_snapshots
                WHERE benchmark_run_id IN (?, ?) ORDER BY benchmark_run_id
                """, Integer.class, unavailableRun, comparableRun)).containsExactly(1, 1);
        assertThat(context.getBean(JdbcTemplate.class).queryForList("""
                SELECT report_checked_resource_version=resource_version FROM benchmark_runs WHERE id IN (?, ?)
                """, Boolean.class, unavailableRun, comparableRun)).containsExactly(true, true);
    }

    private static UUID createBenchmarkSource(ServletWebServerApplicationContext context, WorkerRegistrationSession session,
            JdbcTemplate jdbc, UUID project, Instant now) {
        jdbc.update("""
                INSERT INTO project_repositories(id,project_id,alias,default_branch,repo_url,created_at,updated_at)
                VALUES (?, ?, 'main', 'main', 'file:///nonexistent/benchmark-role.git', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), project);
        String yaml = """
                id: flow
                version: "1"
                canonical_name: flow@1
                title: Worker benchmark
                status: published
                start_node_id: done
                failure_node_id: done
                nodes:
                  - id: done
                    title: Complete
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """;
        jdbc.update("""
                INSERT INTO flows(id,flow_id,version,canonical_name,title,status,lifecycle_status,coding_agent,
                    start_node_id,flow_yaml,checksum,saved_by,saved_at)
                VALUES (?, 'flow', '1', 'flow@1', 'Worker benchmark', 'PUBLISHED', 'ACTIVE', 'qwen',
                    'done', ?, ?, 'test', CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), yaml, ChecksumUtil.sha256(yaml));
        UUID source = UUID.randomUUID();
        // Leave the source directory absent so workspace preparation fails after real candidate admission.
        var sourceRun = RunEntity.builder().id(source).projectId(project)
                .targetBranch("main").flowCanonicalName("flow@1").flowSnapshotJson("{}").status(RunStatus.COMPLETED)
                .launchSource(RunLaunchSource.PRODUCT_UI).currentNodeId("done").featureRequest("Compare outputs")
                .createdAt(now).createdBy("test").workspaceRoot(Path.of(session.workspaceRoot(), source.toString()).toString())
                .build();
        var transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        transactions.executeWithoutResult(ignored -> context.getBean(OwnedRunCreationRepository.class)
                .insertRun(sourceRun, session.identity().workerId()));
        return source;
    }

    private static void insertUnlinkedBenchmarkCase(JdbcTemplate jdbc, UUID parent, UUID runCase, String workerId,
            int ordinal, String status, String judgeStatus) {
        jdbc.update("""
                INSERT INTO benchmark_run_cases(id, benchmark_run_id, ordinal, source_run_uuid, candidate_run_uuid,
                    source_manifest_json, feature_request, status, judge_status, availability_status, worker_id)
                VALUES (?, ?, ?, ?, ?, '{}', 'Compare outputs', ?, ?, 'HEALTHY', ?)
                """, runCase, parent, ordinal, UUID.randomUUID(), UUID.randomUUID(), status, judgeStatus, workerId);
    }

    @Configuration(proxyBeanMethods = false)
    static class ProcessFixture {
        @Bean
        static BeanFactoryPostProcessor removeNativeLauncher() {
            return beans -> ((BeanDefinitionRegistry) beans).removeBeanDefinition("workerProcessResources");
        }

        @Bean(destroyMethod = "close")
        WorkerWorkspaceLease fixtureLease(Environment environment) throws Exception {
            Path root = Path.of(environment.getRequiredProperty("hgsdlc.worker.workspace-root"));
            UUID volume = environment.getRequiredProperty("hgsdlc.worker.workspace-volume-id", UUID.class);
            var lease = WorkerWorkspaceLease.acquire(root, volume, environment.getRequiredProperty("hgsdlc.worker.id"));
            try {
                lease.bindWorkspace(null, false);
                return lease;
            } catch (Exception failure) {
                lease.close();
                throw failure;
            }
        }

        @Bean
        WorkerProcessConfiguration.WorkerProcessResources fixtureProcesses(Environment environment,
                WorkerWorkspaceLease lease, ObjectMapper mapper) throws Exception {
            Path root = Path.of(environment.getRequiredProperty("hgsdlc.worker.workspace-root"));
            UUID volume = environment.getRequiredProperty("hgsdlc.worker.workspace-volume-id", UUID.class);
            var identity = new Identity(environment.getRequiredProperty("hgsdlc.worker.id"), UUID.randomUUID());
            var tickets = new LaunchTicketStore(lease.launchDirectory(), volume, identity.workerId(), mapper);
            var processGroups = mock(ManagedProcessController.PlatformProcessGroups.class);
            return new WorkerProcessConfiguration.WorkerProcessResources(root, lease,
                    new WorkerRunProcesses(lease, volume, identity, new ManagedProcessController(tickets, processGroups)));
        }
    }
}
