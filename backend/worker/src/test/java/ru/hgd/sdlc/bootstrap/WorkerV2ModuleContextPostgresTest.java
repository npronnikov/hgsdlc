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
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicketStore;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeDefaults;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkEvidenceService;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudge;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.RunScheduleDispatchJob;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleLeadership;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;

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
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

@Testcontainers(disabledWithoutDocker = true)
class WorkerV2ModuleContextPostgresTest {
    @Container
    static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");

    @TempDir
    Path root;

    @Test
    void productionRoleRegistersReadyAndElectsOneScheduleLeaderOnPostgres() throws Exception {
        UUID volume = UUID.randomUUID();
        Files.writeString(root.resolve(".hgsdlc-volume-id"), volume.toString());
        int port;
        try (var socket = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
            port = socket.getLocalPort();
        }
        URI endpoint = URI.create("http://127.0.0.1:" + port);
        var application = SpringApplication.from(WorkerApplication::main).with(ProcessFixture.class).run(
                "--spring.profiles.active=prod,postgres",
                "--spring.config.import=classpath:scm-defaults.properties",
                "--server.address=127.0.0.1",
                "--app.version=99.1.0",
                "--server.port=" + port,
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
            assertThat(context.getBean(RunScheduleDispatchJob.class)).isNotNull();
            assertThat(context.getBean(WorkerScheduleLeadership.class).isCurrentLeader()).isTrue();

            try (var http = HttpClient.newHttpClient()) {
                var response = http.send(HttpRequest.newBuilder(endpoint.resolve("/actuator/health/readiness"))
                        .timeout(Duration.ofSeconds(5)).GET().build(), HttpResponse.BodyHandlers.ofString());
                assertThat(response.statusCode()).isEqualTo(200);
                assertThat(context.getBean(ObjectMapper.class).readTree(response.body()).path("status").asText())
                        .isEqualTo("UP");
            }
            verifyBenchmarkWorkerRecordsUnavailableInputs(context, session.identity().workerId());
        }
    }

    private static void verifyBenchmarkWorkerRecordsUnavailableInputs(ServletWebServerApplicationContext context,
            String workerId) throws Exception {
        var jdbc = context.getBean(JdbcTemplate.class);
        UUID project = UUID.randomUUID();
        UUID basket = UUID.randomUUID();
        UUID definition = UUID.randomUUID();
        UUID run = UUID.randomUUID();
        UUID judgeCase = UUID.randomUUID();
        UUID evidenceCase = UUID.randomUUID();
        UUID judge = UUID.randomUUID();
        Instant now = Instant.now();
        context.getBean(ProjectRepository.class).save(Project.builder().id(project).name("Worker Judge test")
                .teamId(Project.DEFAULT_TEAM_ID).status(ProjectStatus.ACTIVE).createdAt(now).updatedAt(now).build());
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
                VALUES (?, ?, ?, 'flow@1', 'flow@1', 'SELF_FLOW', 'AUTOMATIC', 'RUNNING', '{}',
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

        context.getBean(OwnedBenchmarkJudge.class).tick();
        context.getBean(OwnedBenchmarkEvidenceService.class).collectPending();
        String runStatus = "SELECT status FROM benchmark_runs WHERE id=?";
        for (int attempt = 0; attempt < 200; attempt++) {
            if ("COMPLETED".equals(jdbc.queryForObject(runStatus, String.class, run))) {
                break;
            }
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
