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
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class StandaloneTestEnvironmentIntegrationTest {
    @TempDir Path temp;
    private final TestRestTemplate http = new TestRestTemplate();

    @Test
    void legacyContextAndCurrentContextUseDifferentDatabasesDuringMigration() throws Exception {
        String oldUrl = "jdbc:h2:mem:legacy-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;MODE=PostgreSQL";
        var oldDatabase = new JdbcTemplate(new DriverManagerDataSource(oldUrl, "sa", ""));
        try {
            try (var legacy = new SpringApplicationBuilder(HgdSdlcApplication.class).profiles("test")
                    .run("--server.port=0", "--spring.datasource.url=" + oldUrl, "--catalog.seed.repo-url=")) {
                assertThat(legacy.getBean(JdbcTemplate.class).queryForObject("""
                        SELECT count(*) FROM information_schema.tables WHERE upper(table_name)='SERVER_METRIC_SAMPLES'
                        """, Long.class)).isEqualTo(1);
                assertThat(legacy.getBean(JdbcTemplate.class).queryForObject("""
                        SELECT count(*) FROM information_schema.tables WHERE upper(table_name)='WORKER_METRIC_SAMPLES'
                        """, Long.class)).isZero();
            }
            try (var current = new SpringApplicationBuilder(HgdSdlcApplication.class).profiles("test", "test-v2")
                    .initializers(new StandaloneTestEnvironment()).run("--server.port=0")) {
                assertReady(current);
                assertThat(current.getBean(JdbcTemplate.class).queryForObject("""
                        SELECT count(*) FROM information_schema.tables WHERE upper(table_name)='WORKER_METRIC_SAMPLES'
                        """, Long.class)).isEqualTo(1);
                assertThat(oldDatabase.queryForObject("""
                        SELECT count(*) FROM information_schema.tables WHERE upper(table_name)='SERVER_METRIC_SAMPLES'
                        """, Long.class)).isEqualTo(1);
            }
        } finally {
            oldDatabase.execute("SHUTDOWN");
        }
    }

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
                    .profiles("test", "test-v2").initializers(new StandaloneTestEnvironment()).run("--server.port=0")) {
                assertReady(first);
                assertReady(isolated);
                var isolatedJdbc = isolated.getBean(JdbcTemplate.class);
                assertThat(isolatedJdbc.queryForList("SELECT worker_id FROM run_workers", String.class)).containsExactly("worker_solo");
                identity = first.getBean(WorkerRegistrationSession.class).identity();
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
