package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.internal.worker.WorkerObservabilityHttpClient;
import ru.hgd.sdlc.adapters.rest.runtime.RunWorkspaceReadController;
import ru.hgd.sdlc.adapters.rest.runtime.RunWorkspaceWriteController;
import ru.hgd.sdlc.application.assistant.service.AssistantNdjson;
import ru.hgd.sdlc.application.assistant.service.AssistantStreamHandler;
import ru.hgd.sdlc.application.assistant.service.AssistantTurnExecution;
import ru.hgd.sdlc.application.execution.service.RunCodeEditService;
import ru.hgd.sdlc.application.execution.service.RunCodeViewService;
import ru.hgd.sdlc.application.serverstate.port.out.LocalWorkerObservability;
import ru.hgd.sdlc.testing.postgres.TestPostgres;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;

@SpringBootTest(classes = ApiApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "server.address=127.0.0.1",
                "hgsdlc.application.role=api"
        })
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
class ApiRoleHttpTest {
    @Container
    static final PostgreSQLContainer<?> DATABASE = TestPostgres.migratedDatabase();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        WorkerSchemaTestDatabase.migrate(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", DATABASE::getUsername);
        registry.add("spring.datasource.password", DATABASE::getPassword);
    }

    @Autowired
    TestRestTemplate http;
    @Autowired
    ObjectMapper json;
    @Autowired
    ApplicationContext context;
    @SpyBean
    AssistantNdjson assistantStream;

    @Test
    void apiDoesNotRegisterTheLocalRunCodeReader() {
        assertThat(context.getBeansOfType(RunCodeViewService.class)).isEmpty();
    }

    @Test
    void apiRegistersThePublicWorkspaceReadController() {
        var mappings = context.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
        assertThat(mappings.getHandlerMethods().values())
                .filteredOn(handler -> handler.getBeanType().equals(RunWorkspaceReadController.class))
                .hasSize(5);
    }

    @Test
    void apiRegistersThePublicWorkspaceWriteController() {
        var mappings = context.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
        assertThat(mappings.getHandlerMethods().values())
                .anyMatch(handler -> handler.getBeanType().equals(RunWorkspaceWriteController.class));
        assertThat(context.getBeansOfType(RunCodeEditService.class)).isEmpty();
    }

    @Test
    void assistantStreamHandlerBelongsToTheApiModule() {
        assertThat(context.getBeansOfType(AssistantTurnExecution.class)).isEmpty();
        assertThat(context.getBeansOfType(AssistantStreamHandler.class)).isEmpty();
        var mappings = context.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
        assertThat(mappings.getHandlerMethods().entrySet())
                .filteredOn(mapping -> mapping.getKey().getPatternValues()
                        .contains("/api/assistant/conversations/{id}/chat/stream"))
                .singleElement().satisfies(mapping -> assertThat(mapping.getValue().getBeanType()
                        .getProtectionDomain().getCodeSource())
                        .isEqualTo(RunWorkspaceReadController.class.getProtectionDomain().getCodeSource()));
    }

    @Test
    void observabilityRouteIsAbsentWhenTheApiIsAddressedAsAnOwner() throws Exception {
        assertThat(context.getBeansOfType(WorkerObservabilityHttpClient.class)).hasSize(1);
        assertThat(context.getBeansOfType(LocalWorkerObservability.class)).isEmpty();
        var headers = new HttpHeaders();
        headers.setBearerAuth(login());
        headers.set("X-HGSDLC-Worker-Protocol-Version", "1");
        headers.set("X-HGSDLC-Worker-Id", "addressed-worker");
        headers.set("X-HGSDLC-Worker-Incarnation", UUID.randomUUID().toString());
        var response = http.exchange("/internal/worker/observability/disk", HttpMethod.GET,
                new HttpEntity<>(headers), String.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getHeaders().getFirst("X-HGSDLC-Worker-Protocol-Version")).isNull();
        assertThat(json.readTree(response.getBody()).path("status").asText()).isEqualTo("error");
        assertThat(json.readTree(response.getBody()).path("error").path("code").asText())
                .isEqualTo("not_found");
    }

    @Test
    void settingsJobSchedulesRequireAuthenticationAndAllowAnUnavailableWorker() throws Exception {
        String path = "/api/settings/jobs?worker_id=offline";
        assertThat(http.getForEntity(path, String.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        var headers = new HttpHeaders();
        headers.setBearerAuth(login());
        var response = http.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), String.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        var data = json.readTree(response.getBody()).path("data");
        assertThat(data.path("local").isArray()).isTrue();
        assertThat(data.path("worker").isNull()).isTrue();
        assertThat(data.hasNonNull("scheduler")).isFalse();
        var history = http.exchange("/api/settings/jobs/history", HttpMethod.GET, new HttpEntity<>(headers), String.class);
        assertThat(history.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(json.readTree(history.getBody()).path("data").path("enabled").asBoolean()).isFalse();
    }

    @Test
    void authenticatedNdjsonStreamUsesMvcAsyncInApiRole() throws Exception {
        var streamThread = new AtomicReference<String>();
        doAnswer(call -> {
            streamThread.set(Thread.currentThread().getName());
            return call.callRealMethod();
        }).when(assistantStream).writeError(any(), eq("validation_error"), anyString());

        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(login());

        var conversation = http.postForEntity("/api/assistant/conversations", new HttpEntity<>("{}", headers),
                String.class);
        assertThat(conversation.getStatusCode()).isEqualTo(HttpStatus.OK);
        String conversationId = json.readTree(conversation.getBody()).path("data").path("id").asText();

        var stream = http.postForEntity("/api/assistant/conversations/{id}/chat/stream", new HttpEntity<>("{}", headers),
                String.class, conversationId);
        assertThat(stream.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(stream.getHeaders().getContentType()).matches(MediaType.APPLICATION_NDJSON::isCompatibleWith);
        var error = json.readTree(stream.getBody());
        assertThat(error.path("type").asText()).isEqualTo("error");
        assertThat(error.path("code").asText()).isEqualTo("validation_error");
        assertThat(streamThread.get()).startsWith("runtime-");
    }

    private String login() throws Exception {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        var login = http.postForEntity("/api/auth/login", new HttpEntity<>(
                """
                {"username":"test","password":"test"}
                """, headers), String.class);
        assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
        var token = json.readTree(login.getBody()).path("data").path("token");
        assertThat(token.isTextual()).isTrue();
        assertThat(token.asText()).isNotBlank();
        return token.asText();
    }
}
