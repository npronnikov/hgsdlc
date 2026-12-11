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
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.settings.ExecutionModelProfiles;
import ru.hgd.sdlc.bootstrap.ApiApplication;

import java.net.URI;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers(disabledWithoutDocker = true)
class ApiV2ModuleContextPostgresTest {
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
                "--hgsdlc.worker.model-catalog.enabled=true",
                """
                --hgsdlc.worker.model-catalog.profiles-json={"schema_version":1,"profiles":{"role-test":{"profile_revision":"1","credential_scopes":[{"coding_agent":"qwen","credential_scope":"default","credential_scope_revision":"1"}]}}}
                """.strip(),
                "--auth.initialization.mode=seed",
                "--auth.seed-users[0].username=postgres_role_admin",
                "--auth.seed-users[0].display-name=Postgres role test",
                "--auth.seed-users[0].password=postgres-role-password",
                "--auth.seed-users[0].global-role=ADMIN");
        try (var context = (ServletWebServerApplicationContext) application.getApplicationContext()) {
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
            var profile = context.getBean(ExecutionModelProfiles.class).current().getFirst();
            assertThat(profile.settingsRevision()).isOne();
            var owner = new Identity("role-test-owner", UUID.randomUUID());
            assertThat(registry.insertStarting(new Registration(owner, URI.create("http://127.0.0.1:1"),
                    "/role-test-workspace", profile.profile().executionProfileKey(), 3))).isTrue();
            assertThat(registry.recordSettingsApplied(owner, profile.settingsRevision(), 3)).isTrue();
            assertThat(registry.markReady(owner, profile.settingsRevision())).isTrue();

            String path = base + "/api/settings/coding-agent/models?coding_agent=qwen";
            assertThat(http.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), String.class)
                    .getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            Duration fresh = Duration.ofMinutes(2);
            var claim = store.claim(profile, owner, fresh).orElseThrow();
            assertThat(store.finish(claim, WorkerModelCatalogStore.Outcome.PUBLISH,
                    List.of(new AcpModelInfo("model-from-postgres", "PostgreSQL model", null)), fresh)).isTrue();

            var published = http.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), String.class);
            assertThat(published.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(mapper.readTree(published.getBody()).at("/data/models/0/model_id").asText())
                    .isEqualTo("model-from-postgres");
        }
    }
}
