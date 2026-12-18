package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.adapters.internal.worker.WorkerObservabilityController;
import ru.hgd.sdlc.adapters.persistence.execution.WorkerRegistryRepositoryImpl;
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
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunCreationRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.RunScheduleDispatchJob;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleLeadership;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.application.serverstate.port.out.LocalWorkerObservability;
import ru.hgd.sdlc.application.scheduling.WorkerSchedulerReceiver;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationExecutor;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerJobResult;
import ru.hgd.sdlc.application.scheduling.SchedulerExecutionState;
import ru.hgd.sdlc.application.scheduling.SchedulerTaskData;
import ru.hgd.sdlc.application.scheduling.SchedulerTarget;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricSamplerJob;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricSamplerService;
import ru.hgd.sdlc.application.settings.port.out.ScmProviderConfigRepository;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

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
        var application = SpringApplication.from(WorkerApplication::main).with(ProcessFixture.class).run(
                "--spring.profiles.active=prod,postgres",
                "--spring.config.import=classpath:scm-defaults.properties",
                "--server.address=127.0.0.1",
                "--app.version=99.1.0",
                "--server.port=" + port,
                "--hgsdlc.scheduler.internal-port=" + schedulerPort,
                "--spring.datasource.url=" + DATABASE.getJdbcUrl(),
                "--spring.datasource.username=" + DATABASE.getUsername(),
                "--spring.datasource.password=" + DATABASE.getPassword(),
                "--spring.jpa.hibernate.ddl-auto=validate",
                "--runtime.external-gate.secret-store-encryption-key=" + Base64.getEncoder().encodeToString(new byte[32]),
                "--management.endpoint.health.probes.enabled=true",
                "--management.endpoint.health.group.readiness.include=readinessState,db,workerWriterFence",
                "--hgsdlc.worker.id=worker-role-postgres",
                "--hgsdlc.worker.workspace-root=" + root,
                "--hgsdlc.worker.workspace-volume-id=" + volume,
                "--hgsdlc.worker.execution-profile-key=role-test",
                "--hgsdlc.worker.endpoint=" + endpoint);
        try (var context = (ServletWebServerApplicationContext) application.getApplicationContext()) {
            var session = context.getBean(WorkerRegistrationSession.class);
            var registry = context.getBean(WorkerRegistryRepository.class);
            assertThat(session.acceptsWork()).isTrue();
            var owner = registry.findByWorkerId(session.identity().workerId()).orElseThrow();
            assertThat(owner.state()).isEqualTo(State.READY);
            assertThat(owner.registration().identity()).isEqualTo(session.identity());
            assertThat(owner.settingsAppliedRevision()).isNotNull();
            assertThat(context.getBeansOfType(RunScheduleDispatchJob.class)).isEmpty();
            assertThat(context.getBeansOfType(WorkerScheduleLeadership.class)).isEmpty();
            assertThat(context.getBean(WorkerSchedulerReceiver.class)).isNotNull();
            assertThat(context.getBean(SchedulerInvocationExecutor.class)).isNotNull();
            assertThat(context.getBean(JobRegistry.class).registrations()).extracting(registration -> registration.job().name())
                    .containsExactlyInAnyOrder("acp-deferred-cleanup", "acp-process-sweep", "assistant-acp-session-sweep",
                            "server-metric-sample", "worker-heartbeat", "worker-run-queue", "workspace-cleanup-queue");
            assertThat(context.getBean(LocalWorkerObservability.class)).isNotNull();
            assertThat(context.getBean(WorkerObservabilityController.class)).isNotNull();
            assertThat(context.getBean(ServerMetricSamplerJob.class)).isNotNull();
            context.getBean(ServerMetricSamplerService.class).tick(7);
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
            }
            verifyBenchmarkWorkerRouting(context, session);
        }
    }

    private static void verifyBenchmarkWorkerRouting(ServletWebServerApplicationContext context,
            WorkerRegistrationSession session) throws Exception {
        String workerId = session.identity().workerId();
        var jdbc = context.getBean(JdbcTemplate.class);
        UUID project = UUID.randomUUID();
        UUID basket = UUID.randomUUID();
        UUID definition = UUID.randomUUID();
        UUID run = UUID.randomUUID();
        UUID judgeCase = UUID.randomUUID();
        UUID evidenceCase = UUID.randomUUID();
        UUID dispatchCase = UUID.randomUUID();
        UUID judge = UUID.randomUUID();
        Instant now = Instant.now();
        UUID provider = context.getBean(ScmProviderConfigRepository.class).saveAndFlush(ScmProviderConfig.builder()
                .id(UUID.randomUUID()).name("Worker benchmark SCM").scmProvider("github")
                .createdAt(now).updatedAt(now).build()).getId();
        context.getBean(ProjectRepository.class).save(Project.builder().id(project).name("Worker benchmark test")
                .teamId(Project.DEFAULT_TEAM_ID).status(ProjectStatus.ACTIVE).scmProviderId(provider)
                .createdAt(now).updatedAt(now).build());
        var source = createBenchmarkSource(context, session, project, now);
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

        assertThat(context.getBeansOfType(WorkerBenchmarkReportTimer.class)).isEmpty();
        assertThat(context.getBeansOfType(ScheduledJobHandler.class).values())
                .noneMatch(handler -> handler.job() == SchedulerJobName.BENCHMARK_REPORT);
        // The Control Plane publishes against the same business DB through a fenced global invocation.
        var controlDataSource = new DriverManagerDataSource(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
        var controlTransactions = new DataSourceTransactionManager(controlDataSource);
        var controlJdbc = new JdbcTemplate(controlDataSource);
        var controlJournal = new JdbcSchedulerInvocationJournal(controlJdbc, controlTransactions,
                new SchedulerWorkerAdmissionAdapter(new WorkerRegistryRepositoryImpl(new NamedParameterJdbcTemplate(controlDataSource))));
        var json = new ObjectMapper();
        var publication = new BenchmarkReportPublication(controlJdbc, json, new BenchmarkRunQueries(controlJdbc, json),
                controlTransactions, new BenchmarkJudgeDefaults(json));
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
                assertThat(controlExecutor.execute(task.invocationId(), SchedulerTarget.global()).state())
                        .isEqualTo(SchedulerExecutionState.SUCCEEDED);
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
    }

    private static UUID createBenchmarkSource(ServletWebServerApplicationContext context, WorkerRegistrationSession session,
            UUID project, Instant now) {
        context.getBean(ProjectRepositoryRefRepository.class).saveAll(List.of(ProjectRepositoryEntity.builder()
                .id(UUID.randomUUID()).projectId(project).alias("main").defaultBranch("main")
                .repoUrl("file:///nonexistent/benchmark-role.git").createdAt(now).updatedAt(now).build()));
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
        context.getBean(WorkflowRepository.class).save(FlowVersion.builder()
                .id(UUID.randomUUID()).flowId("flow").version("1").canonicalName("flow@1").title("Worker benchmark")
                .status(FlowStatus.PUBLISHED).lifecycleStatus(FlowLifecycleStatus.ACTIVE).codingAgent("qwen")
                .startNodeId("done").flowYaml(yaml).checksum(ChecksumUtil.sha256(yaml)).savedBy("test").savedAt(now).build());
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
