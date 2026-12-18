package ru.hgd.sdlc.bootstrap.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.bootstrap.ApiApplication;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers(disabledWithoutDocker = true)
class ApiAssistantModuleHttpTest {
    @Container
    final PostgreSQLContainer<?> database = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void createsConversationAndRoutesAuthenticatedStreamToTheStoredOwner() throws Exception {
        var application = SpringApplication.from(ApiApplication::main).run(
                "--server.address=127.0.0.1",
                "--runtime.external-gate.secret-store-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                "--server.port=0",
                "--spring.datasource.url=" + database.getJdbcUrl(),
                "--spring.datasource.username=" + database.getUsername(),
                "--spring.datasource.password=" + database.getPassword(),
                "--spring.jpa.hibernate.ddl-auto=validate",
                "--spring.config.import=classpath:scm-defaults.properties",
                "--hgsdlc.worker.execution-profile-key=assistant-test",
                "--app.version=99.1.0",
                "--auth.initialization.mode=seed",
                "--auth.seed-users[0].username=assistant_test",
                "--auth.seed-users[0].display-name=Assistant test",
                "--auth.seed-users[0].password=role-test-password",
                "--auth.seed-users[0].global-role=ADMIN");
        try (var context = (ServletWebServerApplicationContext) application.getApplicationContext()) {
            String base = "http://127.0.0.1:" + context.getWebServer().getPort() + "/api";
            var http = new TestRestTemplate();
            var mapper = context.getBean(ObjectMapper.class);
            var headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            var login = http.postForEntity(base + "/auth/login", new HttpEntity<>("""
                    {"username":"assistant_test","password":"role-test-password"}
                    """, headers), String.class);
            assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
            headers.setBearerAuth(mapper.readTree(login.getBody()).at("/data/token").asText());
            var created = http.postForEntity(base + "/assistant/conversations", new HttpEntity<>("""
                    {"context_key":"overview"}
                    """, headers), String.class);
            assertThat(created.getStatusCode()).as("Create conversation response %s", created.getBody())
                    .isEqualTo(HttpStatus.OK);
            UUID id = UUID.fromString(mapper.readTree(created.getBody()).at("/data/id").asText());
            assertThat(context.getBean(AssistantConversationRepository.class).findById(id)).isPresent();

            var request = new LinkedBlockingQueue<String>();
            String reply = """
                    {"type":"message","text":"Hello"}
                    {"type":"done"}
                    """;
            byte[] body = reply.getBytes(StandardCharsets.UTF_8);
            HttpServer ownerHttp = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            ownerHttp.createContext("/internal/worker/assistant/conversations/" + id + "/stream", exchange -> {
                try (exchange) {
                    request.add(exchange.getRequestHeaders().getFirst(HttpHeaders.AUTHORIZATION));
                    request.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                    exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_NDJSON_VALUE);
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
            });
            ownerHttp.start();
            try {
                var workers = context.getBean(WorkerRegistryRepository.class);
                var identity = new Identity("assistant-test-worker", UUID.randomUUID());
                assertThat(workers.insertStarting(new Registration(identity,
                        URI.create("http://127.0.0.1:" + ownerHttp.getAddress().getPort()),
                        "/tmp/assistant-test", "assistant-test", 1))).isTrue();
                assertThat(workers.recordSettingsApplied(identity, 0, 1)).isTrue();
                assertThat(workers.markReady(identity, 0)).isTrue();
                headers.set("Idempotency-Key", "assistant-turn");
                var stream = http.postForEntity(base + "/assistant/conversations/" + id + "/chat/stream",
                        new HttpEntity<>("""
                                {"message":"Hello","ui":{"screen":"OVERVIEW"}}
                                """, headers), String.class);
                assertThat(stream.getStatusCode()).as("Assistant stream response %s", stream.getBody()).isEqualTo(HttpStatus.OK);
                assertThat(stream.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_NDJSON);
                assertThat(stream.getBody()).isEqualTo(reply);
                assertThat(request.poll()).isEqualTo(headers.getFirst(HttpHeaders.AUTHORIZATION));
                var ownerRequest = mapper.readTree(request.poll());
                assertThat(ownerRequest.path("workerId").asText()).isEqualTo(identity.workerId());
                assertThat(ownerRequest.path("incarnationId").asText()).isEqualTo(identity.incarnationId().toString());
                assertThat(ownerRequest.path("idempotencyKey").asText()).isEqualTo("assistant-turn");
            } finally {
                ownerHttp.stop(0);
            }
        }
    }
}
