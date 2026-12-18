package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunCreationRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceRoot;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class StandaloneTestEnvironmentIntegrationTest {
    @TempDir Path temp;
    private final TestRestTemplate http = new TestRestTemplate();

    @Test
    void contextsKeepIdenticalUsersAndWorkerRegistrationsIsolatedAndRestartTheSameVolume() throws Exception {
        Path workspace = Files.createDirectory(temp.resolve("persistent-volume"));
        String database = "jdbc:h2:mem:owned-restart-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;MODE=PostgreSQL";
        var jdbc = new JdbcTemplate(new DriverManagerDataSource(database, "sa", ""));
        String token;
        WorkerRegistryRepository.Identity identity;
        String volumeId;
        List<Map<String, Object>> markers;
        try {
            var first = StandaloneTestEnvironment.startPersistentContext(database, "sa", "", workspace);
            var lease = first.getBean(WorkerProcessConfiguration.WorkerProcessResources.class).lease();
            try (first; var isolated = new SpringApplicationBuilder(HgdSdlcApplication.class)
                    .profiles("test").initializers(new StandaloneTestEnvironment()).run("--server.port=0")) {
                assertReady(first);
                assertReady(isolated);
                var isolatedJdbc = isolated.getBean(JdbcTemplate.class);
                for (var databaseContext : List.of(jdbc, isolatedJdbc)) {
                    assertThat(databaseContext.queryForObject("""
                            SELECT count(*) FROM information_schema.tables WHERE upper(table_name)='WORKER_METRIC_SAMPLES'
                            """, Long.class)).isEqualTo(1);
                    assertThat(databaseContext.queryForObject("""
                            SELECT count(*) FROM information_schema.tables WHERE upper(table_name)='SERVER_METRIC_SAMPLES'
                            """, Long.class)).isZero();
                }
                assertThat(isolatedJdbc.queryForList("SELECT worker_id FROM run_workers", String.class)).containsExactly("worker_solo");
                identity = first.getBean(WorkerRegistrationSession.class).identity();
                assertThat(identity.workerId()).isEqualTo("worker_solo");
                assertThat(isolated.getBean(WorkerRegistrationSession.class).identity()).isNotEqualTo(identity);
                assertThat(isolated.getBean(WorkerRegistrationSession.class).workspaceRoot()).isNotEqualTo(workspace.toString());
                token = login(first);
                String isolatedToken = login(isolated);
                assertThat(token).isNotEqualTo(isolatedToken);
                assertThat(projects(first, token)).isEqualTo(HttpStatus.OK);
                assertThat(projects(isolated, isolatedToken)).isEqualTo(HttpStatus.OK);
                assertThat(projects(first, isolatedToken)).isEqualTo(HttpStatus.UNAUTHORIZED);
                assertThat(projects(isolated, token)).isEqualTo(HttpStatus.UNAUTHORIZED);
                volumeId = Files.readString(workspace.resolve(".hgsdlc-volume-id"));
                markers = jdbc.queryForList("SELECT setting_key, setting_value FROM system_settings WHERE setting_key LIKE '%worker_execution_v2%' ORDER BY setting_key");
                assertThat(markers).hasSize(3);
                assertThat(WorkerSchemaMarkers.schemaComplete(jdbc.getDataSource())).isTrue();
            } finally {
                lease.close();
            }

            var restarted = StandaloneTestEnvironment.startPersistentContext(database, "sa", "", workspace);
            var restartedLease = restarted.getBean(WorkerProcessConfiguration.WorkerProcessResources.class).lease();
            try (restarted) {
                assertReady(restarted);
                assertThat(jdbc.queryForList("SELECT worker_id FROM run_workers", String.class)).containsExactly("worker_solo");
                var replacement = restarted.getBean(WorkerRegistrationSession.class).identity();
                assertThat(replacement.workerId()).isEqualTo(identity.workerId());
                assertThat(replacement.incarnationId()).isNotEqualTo(identity.incarnationId());
                assertThat(Files.readString(workspace.resolve(".hgsdlc-volume-id"))).isEqualTo(volumeId);
                assertThat(jdbc.queryForList("SELECT setting_key, setting_value FROM system_settings WHERE setting_key LIKE '%worker_execution_v2%' ORDER BY setting_key"))
                        .isEqualTo(markers);
                assertThat(projects(restarted, token)).isEqualTo(HttpStatus.OK);
            } finally {
                restartedLease.close();
            }
        } finally {
            jdbc.execute("SHUTDOWN");
        }
    }

    @Test
    void explicitWorkerIdKeepsExistingRunWorkspaceAndBindingAcrossIncarnations() throws Exception {
        String workerId = "standalone-persistent-owner";
        Path workspace = Files.createDirectory(temp.resolve("explicit-volume")).toRealPath();
        String database = "jdbc:h2:mem:owned-custom-restart-" + UUID.randomUUID()
                + ";DB_CLOSE_DELAY=-1;MODE=PostgreSQL";
        var jdbc = new JdbcTemplate(new DriverManagerDataSource(database, "sa", ""));
        UUID runId = UUID.randomUUID();
        Path runWorkspace = RunWorkspaceRoot.resolve(workspace, runId);
        WorkerRegistryRepository.Registration original;
        String volumeId;
        try {
            var first = StandaloneTestEnvironment.startPersistentContext(database, "sa", "", workspace, workerId);
            var firstLease = first.getBean(WorkerProcessConfiguration.WorkerProcessResources.class).lease();
            try (first) {
                assertReady(first);
                original = first.getBean(WorkerRegistryRepository.class).findByWorkerId(workerId).orElseThrow().registration();
                assertThat(original.identity().workerId()).isEqualTo(workerId);
                assertThat(original.workspaceBindingId()).isNotNull();
                assertThat(original.workspaceRoot()).isEqualTo(workspace.toString());
                volumeId = Files.readString(workspace.resolve(".hgsdlc-volume-id"));

                Instant now = Instant.now();
                UUID projectId = first.getBean(ProjectRepository.class).save(Project.builder().id(UUID.randomUUID())
                        .name("Persistent run project").teamId(Project.DEFAULT_TEAM_ID).status(ProjectStatus.ACTIVE)
                        .createdAt(now).updatedAt(now).build()).getId();
                var run = RunEntity.builder().id(runId).projectId(projectId).targetBranch("main")
                        .flowCanonicalName("restart-flow@1.0").flowSnapshotJson("{}").status(RunStatus.COMPLETED)
                        .currentNodeId("complete").featureRequest("Stored run").createdBy("test").createdAt(now)
                        .workspaceRoot(runWorkspace.toString()).build();
                new TransactionTemplate(first.getBean(PlatformTransactionManager.class)).executeWithoutResult(transaction ->
                        first.getBean(OwnedRunCreationRepository.class).insertRun(run, workerId));
                Files.createDirectories(runWorkspace);
                Files.writeString(runWorkspace.resolve("evidence.txt"), "persisted content");
                first.getBean(SettingsService.class).updateWorkspaceRoot(temp.resolve("different-runtime-setting").toString(), "test");
            } finally {
                firstLease.close();
            }

            var restarted = StandaloneTestEnvironment.startPersistentContext(database, "sa", "", workspace, workerId);
            var restartedLease = restarted.getBean(WorkerProcessConfiguration.WorkerProcessResources.class).lease();
            try (restarted) {
                assertReady(restarted);
                var registry = restarted.getBean(WorkerRegistryRepository.class);
                var replacement = registry.findByWorkerId(workerId).orElseThrow().registration();
                assertThat(replacement.identity().workerId()).isEqualTo(original.identity().workerId());
                assertThat(replacement.identity().incarnationId()).isNotEqualTo(original.identity().incarnationId());
                assertThat(replacement.workspaceBindingId()).isEqualTo(original.workspaceBindingId());
                assertThat(replacement.workspaceRoot()).isEqualTo(original.workspaceRoot());
                assertThat(Files.readString(workspace.resolve(".hgsdlc-volume-id"))).isEqualTo(volumeId);
                assertThat(registry.heartbeat(original.identity(), 1)).isFalse();
                var historical = restarted.getBean(ExecutionRunRepository.class).findById(runId).orElseThrow();
                assertThat(historical.getStatus()).isEqualTo(RunStatus.COMPLETED);
                assertThat(historical.getWorkspaceRoot()).isEqualTo(runWorkspace.toString());
                assertThat(jdbc.queryForObject("SELECT worker_id FROM runs WHERE id=?", String.class, runId)).isEqualTo(workerId);
                assertThat(Files.readString(runWorkspace.resolve("evidence.txt"))).isEqualTo("persisted content");
            } finally {
                restartedLease.close();
            }
        } finally {
            jdbc.execute("SHUTDOWN");
        }
    }

    private void assertReady(ConfigurableApplicationContext context) {
        assertThat(context.getBean(RuntimeStartupAdmission.class).isReady()).isTrue();
        assertThat(context.getBean(WorkerRegistrationSession.class).acceptsWork()).isTrue();
    }

    private String login(ConfigurableApplicationContext context) {
        var reply = http.postForEntity(url(context, "/api/auth/login"), Map.of("username", "admin", "password", "admin"), JsonNode.class);
        assertThat(reply.getStatusCode()).isEqualTo(HttpStatus.OK);
        return reply.getBody().path("data").path("token").asText();
    }

    private HttpStatus projects(ConfigurableApplicationContext context, String token) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(token);
        var reply = http.exchange(url(context, "/api/projects"), HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
        return HttpStatus.valueOf(reply.getStatusCode().value());
    }

    private String url(ConfigurableApplicationContext context, String path) {
        return "http://127.0.0.1:" + ((WebServerApplicationContext) context).getWebServer().getPort() + path;
    }
}
