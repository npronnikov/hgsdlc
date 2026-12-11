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
import ru.hgd.sdlc.bootstrap.ApiApplication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ApiModuleContextTest {
    @Test
    void productionMainStartsApiWithAuthAndWorkerDirectory() throws Exception {
        var application = SpringApplication.from(ApiApplication::main).run(
                "--server.address=127.0.0.1",
                "--server.port=0",
                "--spring.datasource.url=jdbc:h2:mem:production_api;MODE=PostgreSQL",
                "--spring.datasource.username=sa",
                "--spring.jpa.hibernate.ddl-auto=validate",
                "--spring.config.import=classpath:scm-defaults.properties",
                "--hgsdlc.worker.execution-profile-key=api-context",
                "--management.endpoint.health.probes.enabled=true",
                "--management.endpoint.health.group.readiness.include=readinessState,db,workerWriterFence",
                "--app.version=99.1.0",
                "--auth.initialization.mode=seed",
                "--auth.seed-users[0].username=role_test_admin",
                "--auth.seed-users[0].display-name=Role test admin",
                "--auth.seed-users[0].password=role-test-password",
                "--auth.seed-users[0].global-role=ADMIN");
        try (var context = (ServletWebServerApplicationContext) application.getApplicationContext()) {
            assertThat(context.getEnvironment().getRequiredProperty("hgsdlc.application.role")).isEqualTo("api");
            var loader = ApiApplication.class.getClassLoader();
            assertThat(loader.getResource("ru/hgd/sdlc/domain/execution/RunEntity.class")).isNotNull();
            assertThat(loader.getResource("ru/hgd/sdlc/bootstrap/HgdSdlcApplication.class")).isNull();
            assertThat(loader.getResource("ru/hgd/sdlc/adapters/plugin/shared/WorkerRunProcesses.class")).isNull();

            String base = "http://127.0.0.1:" + context.getWebServer().getPort();
            var http = new TestRestTemplate();
            var mapper = context.getBean(ObjectMapper.class);
            var readiness = http.getForEntity(base + "/actuator/health/readiness", String.class);
            assertThat(readiness.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(mapper.readTree(readiness.getBody()).path("status").asText()).isEqualTo("UP");

            var headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            var session = http.postForEntity(base + "/api/auth/login", new HttpEntity<>("""
                    {"username":"role_test_admin","password":"role-test-password"}
                    """, headers), String.class);
            assertThat(session.getStatusCode()).isEqualTo(HttpStatus.OK);
            String token = mapper.readTree(session.getBody()).at("/data/token").asText();
            assertThat(token).isNotBlank();
            headers.setBearerAuth(token);

            var directory = http.exchange(base + "/api/runtime/server-state/workers", HttpMethod.GET,
                    new HttpEntity<>(headers), String.class);
            assertThat(directory.getStatusCode()).isEqualTo(HttpStatus.OK);
            var body = mapper.readTree(directory.getBody()).path("data");
            assertThat(body.path("selection_required").asBoolean()).isTrue();
            assertThat(body.path("workers").isEmpty()).isTrue();

            var version = http.exchange(base + "/api/system/version", HttpMethod.GET,
                    new HttpEntity<>(headers), String.class);
            assertThat(version.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(mapper.readTree(version.getBody()).at("/data/version").asText()).isEqualTo("99.1.0");
        }
    }

    @Test
    void productionMainRejectsAnotherRole() {
        assertThatThrownBy(() -> ApiApplication.main(new String[] { "--hgsdlc.application.role=worker" }))
                .hasMessageContaining("ApiApplication requires hgsdlc.application.role=api");
    }
}
