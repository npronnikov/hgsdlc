package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicketStore;
import ru.hgd.sdlc.adapters.plugin.shared.MacOsProcessGroups;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@EnabledOnOs(OS.MAC)
@Testcontainers(disabledWithoutDocker = true)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest(classes = HgdSdlcApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.address=127.0.0.1", "hgsdlc.application.role=api", "hgsdlc.worker.enabled=true",
                "hgsdlc.worker.execution-profile-key=catalog-owner"})
class WorkerCatalogOwnershipPostgresTest extends RuntimeIntegrationTestBase {
    private static final String SCHEMA = "classpath:db/changelog/test-worker-execution-v2-schema.yaml";
    private static final String REPAIR = "/api/settings/catalog/repair";
    private static final String OWNER_REPAIR = "/internal/worker/catalog/repair";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.liquibase.change-log", () -> SCHEMA);
    }

    @LocalServerPort
    int apiPort;
    @Autowired
    WorkerRegistryRepository registry;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void repairUsesThePersistentOwnerFromEitherApiAndSurvivesItsRestart() throws Exception {
        Path apiWorkspace = tempDir.resolve("api-workspace");
        configureRuntime(apiWorkspace, initGitRemoteRepoOnce().toUri().toString());
        String admin = loginOverHttp("admin", "admin");
        var team = createTeam("catalog reader team");
        var reader = createTeamUser("catalog-reader", "catalog-test-password", TeamRole.DEV, team.getId());
        String readerToken = loginOverHttp(reader.getUsername(), "catalog-test-password");
        assertThat(repair(apiPort, admin).statusCode()).isEqualTo(503);

        Identity firstIdentity;
        Path ownerRoot;
        try (var owner = startWorker("catalog-0"); var other = startWorker("catalog-1");
             var replica = startApiReplica()) {
            firstIdentity = owner.identity();
            ownerRoot = owner.root();
            var response = data(repair(port(replica), admin), 200);
            assertThat(response.path("status").asText()).isEqualTo("completed");
            assertThat(response.path("requested_by").asText()).isEqualTo("admin");
            assertThat(response.path("finished_at").asText()).isNotBlank();
            try (var mirrors = Files.list(ownerRoot.resolve(".catalog-repo"))) {
                assertThat(mirrors.toList()).singleElement().satisfies(mirror ->
                        assertThat(mirror.resolve("README.md")).hasContent("# Runtime integration test"));
            }
            assertThat(apiWorkspace.resolve(".catalog-repo")).doesNotExist();
            assertThat(other.root().resolve(".catalog-repo")).doesNotExist();
            assertThat(registry.findByWorkerId("catalog-0").orElseThrow().catalogOwner()).isTrue();
            assertThat(registry.findByWorkerId("catalog-1").orElseThrow().catalogOwner()).isFalse();
            assertThat(repair(port(replica), readerToken).statusCode()).isEqualTo(403);
            assertThat(ownerRepair(owner, null, owner.identity()).statusCode()).isEqualTo(401);
            assertThat(ownerRepair(owner, readerToken, owner.identity()).statusCode()).isEqualTo(403);
            assertThat(ownerRepair(owner, admin, new Identity("catalog-0", UUID.randomUUID())).statusCode()).isEqualTo(503);
            assertThat(ownerRepair(other, admin, other.identity()).statusCode()).isEqualTo(503);

            owner.context().close();
            assertThat(repair(apiPort, admin).statusCode()).isEqualTo(503);
            assertThat(repair(port(replica), admin).statusCode()).isEqualTo(503);
            assertThat(other.root().resolve(".catalog-repo")).doesNotExist();
            assertThat(registry.findByWorkerId("catalog-0").orElseThrow().catalogOwner()).isTrue();
        }

        try (var replacement = startWorker("catalog-0")) {
            assertThat(replacement.identity()).isNotEqualTo(firstIdentity);
            assertThat(replacement.root()).isEqualTo(ownerRoot);
            assertThat(registry.findByWorkerId("catalog-0").orElseThrow().catalogOwner()).isTrue();
            assertThat(ownerRepair(replacement, admin, firstIdentity).statusCode()).isEqualTo(503);
            assertThat(data(repair(apiPort, admin), 200).path("status").asText()).isEqualTo("completed");
            assertThat(apiWorkspace.resolve(".catalog-repo")).doesNotExist();
        }
    }

    private HttpResponse<String> repair(int port, String token) throws Exception {
        return request(port, "PUT", REPAIR, token, Map.of("mode", "pull_remote"));
    }

    private HttpResponse<String> ownerRepair(WorkerNode worker, String token, Identity addressed) throws Exception {
        return request(port(worker.context()), "POST", OWNER_REPAIR, token, Map.of("mode", "pull_remote",
                "worker_id", addressed.workerId(), "incarnation_id", addressed.incarnationId()));
    }

    private String loginOverHttp(String username, String password) throws Exception {
        return data(request(apiPort, "POST", "/api/auth/login", null,
                Map.of("username", username, "password", password)), 200).path("token").asText();
    }

    private ConfigurableApplicationContext startApiReplica() {
        return new SpringApplicationBuilder(HgdSdlcApplication.class).profiles("test")
                .run("--server.address=127.0.0.1", "--server.port=0",
                        "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "--spring.datasource.username=" + POSTGRES.getUsername(),
                        "--spring.datasource.password=" + POSTGRES.getPassword(),
                        "--spring.liquibase.enabled=false", "--spring.jmx.enabled=false",
                        "--hgsdlc.application.role=api", "--hgsdlc.worker.enabled=true",
                        "--hgsdlc.worker.execution-profile-key=catalog-owner");
    }

    private int port(ConfigurableApplicationContext context) {
        return ((WebServerApplicationContext) context).getWebServer().getPort();
    }

    private WorkerNode startWorker(String name) throws Exception {
        Path root = Files.createDirectories(tempDir.resolve(name)).toRealPath();
        Path marker = root.resolve(".hgsdlc-volume-id");
        if (!Files.exists(marker)) {
            Files.writeString(marker, UUID.randomUUID().toString());
        }
        UUID volumeId = UUID.fromString(Files.readString(marker));
        var identity = new Identity(name, UUID.randomUUID());
        var lease = WorkerWorkspaceLease.acquire(root, volumeId, name);
        ConfigurableApplicationContext context = null;
        try {
            var tickets = new LaunchTicketStore(lease.launchDirectory(), volumeId, name, new ObjectMapper());
            var processes = new WorkerRunProcesses(lease, volumeId, identity,
                    new ManagedProcessController(tickets, new MacOsProcessGroups(tickets)));
            var resources = new WorkerProcessConfiguration.WorkerProcessResources(root, lease, processes);
            int port;
            try (var reservation = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
                port = reservation.getLocalPort();
            }
            context = new SpringApplicationBuilder(HgdSdlcApplication.class).profiles("test")
                    .initializers(application -> application.addBeanFactoryPostProcessor(beans -> {
                        ((BeanDefinitionRegistry) beans).removeBeanDefinition("workerProcessResources");
                        beans.registerSingleton("workerProcessResources", resources);
                    }))
                    .run("--server.address=127.0.0.1", "--server.port=" + port,
                            "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                            "--spring.datasource.username=" + POSTGRES.getUsername(),
                            "--spring.datasource.password=" + POSTGRES.getPassword(),
                            "--spring.liquibase.enabled=false", "--spring.jmx.enabled=false",
                            "--hgsdlc.application.role=worker", "--hgsdlc.worker.enabled=true",
                            "--server.forward-headers-strategy=none",
                            "--hgsdlc.worker.execution-profile-key=catalog-owner",
                            "--hgsdlc.worker.endpoint=http://127.0.0.1:" + port);
            var registration = context.getBean(WorkerRegistrationSession.class);
            assertThat(context.getBean(RunActivityRegistry.class)).isSameAs(processes.activities());
            assertThat(registration.acceptsWork()).isTrue();
            var registered = registry.findByWorkerId(name).orElseThrow();
            assertThat(registered.state()).isEqualTo(State.READY);
            assertThat(registered.settingsAppliedRevision()).isEqualTo(jdbcTemplate.queryForObject("""
                    SELECT CAST(setting_value AS BIGINT) FROM system_settings
                    WHERE setting_key = '_internal.settings_revision'
                    """, Long.class));
            assertThat(registered.settingsApplyJson()).contains("applied_at");
            return new WorkerNode(context, identity, root, lease);
        } catch (Exception | Error failure) {
            if (context != null) {
                context.close();
            }
            lease.close();
            throw failure;
        }
    }

    private HttpResponse<String> request(int port, String method, String path, String token, Map<String, ?> body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10));
        if (token != null) {
            assertThat(token).isNotBlank();
            builder.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        return http.send(builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode data(HttpResponse<String> response, int status) throws IOException {
        var envelope = objectMapper.readTree(response.body());
        assertThat(response.statusCode()).as("%s %s\n%s", response.request().method(), response.uri(),
                envelope.path("error").path("message").asText()).isEqualTo(status);
        return envelope.path("data");
    }

    private record WorkerNode(ConfigurableApplicationContext context, Identity identity, Path root,
                              WorkerWorkspaceLease lease) implements AutoCloseable {
        @Override
        public void close() throws IOException {
            try {
                context.close();
            } finally {
                lease.close();
            }
        }
    }
}
