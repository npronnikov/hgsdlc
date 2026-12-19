package ru.hgd.sdlc.application.auth.initialize;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import ru.hgd.sdlc.adapters.internal.worker.WorkerGateContextController;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpRuntimeAdapter;
import ru.hgd.sdlc.adapters.plugin.agent.acp.StubAcpRuntimeAdapter;
import ru.hgd.sdlc.adapters.plugin.agent.acp.StubCodingAgentModelCatalogAdapter;
import ru.hgd.sdlc.adapters.rest.events.RunStreamAccess;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.port.out.AcpModelCatalogProbe;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.SharedWorkerModelCatalog;
import ru.hgd.sdlc.adapters.rest.runtime.GateCommandController;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCommentContext;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerGateContext;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentModelCatalogPort;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.bootstrap.E2eApplication;
import ru.hgd.sdlc.bootstrap.E2eRunEventsSeed;
import ru.hgd.sdlc.bootstrap.E2eStubCodingAgentSeed;
import ru.hgd.sdlc.domain.auth.GlobalRole;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(
        classes = E2eApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "hgsdlc.application.role=standalone",
                "DB_URL=jdbc:h2:mem:unrelated_e2e;DB_CLOSE_DELAY=-1;MODE=PostgreSQL",
                "DB_USERNAME=unrelated",
                "DB_PASSWORD=unrelated",
                "HGSDLC_E2E_RUN_EVENTS=true",
                "runtime.external-gate.secret-store-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        }
)
@ActiveProfiles("e2e")
@DirtiesContext
class E2eProfileIntegrationTest {
    private static final UUID WORKSPACE_VOLUME_ID = UUID.randomUUID();

    @TempDir
    static Path stand;

    @Autowired
    private ApplicationContext context;
    @Autowired
    private DataSource dataSource;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private TeamRepository teamRepository;
    @Autowired
    private TestRestTemplate http;
    @Autowired
    private SystemSettingStore settings;

    @BeforeAll
    static void prepareStand() throws IOException {
        var workspace = Files.createDirectory(stand.resolve("workspace"));
        Files.writeString(workspace.resolve(".hgsdlc-volume-id"), WORKSPACE_VOLUME_ID.toString());

        // This suite exercises auth and agent stubs. The Linux browser stand uses the real supervisor.
        var supervisor = Files.writeString(stand.resolve("supervisor"), """
                #!/bin/sh
                test "$#" -eq 1 && test "$1" = self-check
                """);
        Files.setPosixFilePermissions(supervisor, PosixFilePermissions.fromString("rwx------"));
    }

    @DynamicPropertySource
    static void standProperties(DynamicPropertyRegistry properties) {
        properties.add("HGSDLC_E2E_DB_PATH", () -> stand.resolve("database").toString());
        properties.add("HGSDLC_E2E_WORKSPACE_ROOT", () -> stand.resolve("workspace").toString());
        properties.add("hgsdlc.worker.endpoint", () -> "http://127.0.0.1:8080");
        properties.add("hgsdlc.worker.workspace-volume-id", WORKSPACE_VOLUME_ID::toString);
        properties.add("hgsdlc.worker.process-cgroup", () -> "");
        properties.add("hgsdlc.process-supervisor.path", () -> stand.resolve("supervisor").toString());
    }

    @Test
    void standaloneProfileUsesMigratedTestDatabaseDespiteUnrelatedDatabaseSettings() throws SQLException {
        assertThat(context.getEnvironment().getActiveProfiles()).containsExactly("e2e");
        assertThat(context.getEnvironment().getProperty("hgsdlc.application.role")).isEqualTo("standalone");
        try (var connection = dataSource.getConnection()) {
            assertThat(connection.getMetaData().getURL()).isEqualTo("jdbc:h2:file:" + stand.resolve("database"));
            assertThat(connection.getMetaData().getUserName()).isEqualTo("SA");
        }
        var defaultTeam = teamRepository.findDefaultTeam().orElseThrow();
        assertThat(defaultTeam.getId()).isEqualTo(UUID.fromString("00000000-0000-0000-0000-000000000001"));
        assertThat(defaultTeam.getName()).isEqualTo("Default Team");
        assertThat(context.getBeansOfType(InitialAdminBootstrap.class)).isEmpty();
        assertThat(context.getBeansOfType(SeedUserInitializer.class)).hasSize(1);
        assertThat(context.containsBean("testPasswordEncoder")).isFalse();
    }

    @Test
    void standaloneRegistersSharedGateRoutesAndConfirmsContextLocally() {
        var mappings = context.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
        assertThat(mappings.getHandlerMethods().entrySet().stream()
                .filter(mapping -> mapping.getValue().getBeanType().equals(GateCommandController.class))
                .flatMap(mapping -> mapping.getKey().getPatternValues().stream()))
                .containsExactlyInAnyOrder("/api/runs/{runId}/gates", "/api/runs/{runId}/gates/current",
                        "/api/runtime/gates/{gateId}/permissions", "/api/gates/inbox",
                        "/api/gates/{gateId}/commands/{commandId}", "/api/gates/{gateId}/submit-input",
                        "/api/gates/{gateId}/approve", "/api/runtime/gates/{gateId}/approve",
                        "/api/gates/{gateId}/request-rework", "/api/runtime/gates/{gateId}/request-rework");
        assertThat(context.getBeansOfType(WorkerGateContextController.class)).isEmpty();
        assertThat(context.getBeansOfType(RunOwnerGateContext.class)).isEmpty();
        assertThat(context.getBeansOfType(GateReviewCommentContext.class)).hasSize(1);
    }

    @Test
    void seededAdministratorCanLoginAndAccessFlowsWithoutTeamRole() {
        var users = userRepository.findAllByOrderByCreatedAtAsc();
        assertThat(users).hasSize(1);
        var admin = users.getFirst();
        assertThat(admin.getUsername()).isEqualTo("admin");
        assertThat(admin.getGlobalRole()).isEqualTo(GlobalRole.ADMIN);
        assertThat(admin.getTeamRole()).isNull();
        assertThat(admin.getTeamId()).isNull();

        var login = http.postForEntity("/api/auth/login",
                Map.of("username", "admin", "password", "admin"), JsonNode.class);
        assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(login.getBody()).isNotNull();
        String token = login.getBody().path("data").path("token").asText();
        assertThat(token).isNotBlank();
        var headers = new HttpHeaders();
        headers.setBearerAuth(token);
        var flows = http.exchange("/api/flows", HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
        assertThat(flows.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void standaloneProfileSelectsStubRuntimeAndModelCatalog() {
        assertThat(context.getBeansOfType(AcpRuntimePort.class)).hasSize(1);
        assertThat(context.getBean(AcpRuntimePort.class)).isInstanceOf(StubAcpRuntimeAdapter.class);
        assertThat(context.getBeansOfType(AcpRuntimeAdapter.class)).isEmpty();
        assertThat(context.getBeansOfType(StubCodingAgentModelCatalogAdapter.class)).hasSize(1);
        assertThat(context.getBeansOfType(AcpModelCatalogProbe.class).values())
                .containsExactly(context.getBean(StubCodingAgentModelCatalogAdapter.class));
        assertThat(context.getBeansOfType(CodingAgentModelCatalogPort.class)).containsOnlyKeys("sharedWorkerModelCatalog");
        var models = context.getBean(CodingAgentModelCatalogPort.class);
        assertThat(models).isInstanceOf(SharedWorkerModelCatalog.class);
        assertThat(models.loadModels("claude")).extracting(AcpModelInfo::modelId).containsExactly("e2e-default");
        assertThat(settings.getRuntimeCodingAgent()).isEqualTo("claude");
    }

    @Test
    void explicitSeedersRunAndTheRegisteredWorkerAppliesTheSettingsRevision() throws IOException {
        assertThat(context.getBeansOfType(E2eStubCodingAgentSeed.class)).hasSize(1);
        assertThat(context.getBeansOfType(E2eRunEventsSeed.class)).hasSize(1);
        assertThat(settings.getWorkspaceRoot()).isEqualTo(stand.resolve("workspace").toRealPath().toString());
        assertThat(settings.findSetting(RunStreamAccess.ENABLED_KEY).orElseThrow().getSettingValue()).isEqualTo("true");

        var worker = context.getBean(WorkerRegistrationSession.class);
        var registry = context.getBean(WorkerRegistryRepository.class);
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            var registered = registry.findByWorkerId(worker.identity().workerId()).orElseThrow();
            assertThat(registered.registration().identity()).isEqualTo(worker.identity());
            assertThat(registered.state()).isEqualTo(WorkerRegistryRepository.State.READY);
            assertThat(registered.settingsAppliedRevision()).isEqualTo(settings.findExecutionRevision().orElseThrow());
            assertThat(worker.acceptsWork()).isTrue();
        });
    }
}
