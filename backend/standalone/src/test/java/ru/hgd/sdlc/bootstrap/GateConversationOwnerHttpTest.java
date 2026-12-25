package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.http.ApiError;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.exception.CapacityUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.ExecutionGateReviewUseCase;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.result.GateAskResult;
import ru.hgd.sdlc.application.execution.result.GateChatModelInfoResult;
import ru.hgd.sdlc.application.execution.result.GateChatModelStateResult;
import ru.hgd.sdlc.application.execution.result.GateChatSessionInfoResult;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.testing.postgres.TestPostgres;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@SpringBootTest(classes = ApiApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.address=127.0.0.1", "hgsdlc.application.role=api",
                "catalog.seed.repo-url="})
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
class GateConversationOwnerHttpTest {
    private static final String ASK = """
            {"question":"explain this","selected_diff":"+code","model":"chosen","session_id":"active-session"}
            """;
    private static final String MESSAGE = "{\"type\":\"message\",\"data\":\"first chunk\"}";
    private static final byte[] LARGE_MESSAGE = ("{\"type\":\"message\",\"data\":\"" + "x".repeat(16_384) + "\"}\n")
            .getBytes(StandardCharsets.UTF_8);
    private static final String DONE = "{\"type\":\"done\",\"data\":{\"stop_reason\":\"end_turn\"}}";

    @Container
    static final PostgreSQLContainer<?> DATABASE = TestPostgres.migratedDatabase();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        WorkerSchemaTestDatabase.migrate(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", DATABASE::getUsername);
        registry.add("spring.datasource.password", DATABASE::getPassword);
    }

    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper json;
    @MockBean AuthorizationService authorization;
    @MockBean ExecutionGateReviewUseCase reviews;
    @MockBean RunWorkerQueueRepository queue;
    @MockBean WorkerRegistryRepository registry;

    @Test
    void routesGateAskAndSessionModelsToAssignedWorkerAndLeavesHistoryReadableOffline() throws Exception {
        var headers = logIn();
        var runId = UUID.randomUUID();
        var gateId = UUID.randomUUID();
        String gatePath = "/api/gates/" + gateId;
        var identity = new WorkerRegistryRepository.Identity("worker-0", UUID.randomUUID());
        org.mockito.Mockito.doCallRealMethod().when(authorization).requireGateRespondSnapshot(eq(gateId), any());
        when(authorization.requireGateRespond(eq(gateId), any())).thenReturn(
                GateInstanceEntity.builder().id(gateId).runId(runId).build());
        when(queue.findOwner(runId)).thenReturn(Optional.of(identity.workerId()));
        var consumedFirstChunk = new CountDownLatch(1);
        var workerFailure = new AtomicReference<Throwable>();
        var clientDisconnected = new CountDownLatch(1);
        var workerSawDisconnect = new CountDownLatch(1);
        var workerMode = new AtomicReference<>("available");
        var worker = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        worker.createContext("/internal/worker/runs/" + runId + "/gates/" + gateId + "/", exchange -> {
            try (exchange) {
                assertThat(exchange.getRequestMethod()).isEqualTo("POST");
                assertThat(exchange.getRequestHeaders().getFirst("Authorization")).isEqualTo(headers.getFirst(HttpHeaders.AUTHORIZATION));
                assertThat(exchange.getRequestHeaders().getFirst("Content-Type")).isEqualTo("application/json");
                var body = json.readTree(exchange.getRequestBody());
                assertThat(body.path("worker_id").asText()).isEqualTo(identity.workerId());
                assertThat(body.path("incarnation_id").asText()).isEqualTo(identity.incarnationId().toString());
                assertThat(body.path("session_id").asText()).isEqualTo("active-session");
                String path = exchange.getRequestURI().getPath();
                if (path.endsWith("/models")) {
                    var data = new GateChatModelStateResult(List.of(new GateChatModelInfoResult("chosen", "Chosen", "")),
                            "chosen", List.of(new GateChatSessionInfoResult("active-session", UUID.randomUUID(), "ai", 1,
                                    Instant.EPOCH, "Active")), "active-session");
                    byte[] response = json.writeValueAsBytes(data);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, response.length);
                    exchange.getResponseBody().write(response);
                    return;
                }
                assertThat(body.path("question").asText()).isEqualTo("explain this");
                assertThat(body.path("selected_diff").asText()).isEqualTo("+code");
                assertThat(body.path("model").asText()).isEqualTo("chosen");
                if (workerMode.get().equals("capacity")) {
                    var error = ApiError.of(CapacityUnavailableException.ERROR_CODE, "Worker capacity reached", Map.of("retry_after_seconds", 10));
                    byte[] response = json.writeValueAsBytes(error);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.getResponseHeaders().set("Retry-After", "10");
                    exchange.sendResponseHeaders(503, response.length);
                    exchange.getResponseBody().write(response);
                    return;
                }
                if (path.endsWith("/ask/stream")) {
                    exchange.getResponseHeaders().set("Content-Type", "application/x-ndjson");
                    exchange.sendResponseHeaders(200, 0);
                    var output = exchange.getResponseBody();
                    output.write((MESSAGE + "\n").getBytes(StandardCharsets.UTF_8));
                    output.flush();
                    if (workerMode.get().equals("disconnect")) {
                        assertThat(clientDisconnected.await(5, TimeUnit.SECONDS)).isTrue();
                        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                        try {
                            while (System.nanoTime() < deadline) {
                                output.write(LARGE_MESSAGE);
                                output.flush();
                            }
                        } catch (IOException disconnected) {
                            workerSawDisconnect.countDown();
                        }
                        return;
                    }
                    assertThat(consumedFirstChunk.await(5, TimeUnit.SECONDS)).isTrue();
                    output.write((DONE + "\n").getBytes(StandardCharsets.UTF_8));
                    return;
                }
                assertThat(path).endsWith("/ask");
                byte[] response = json.writeValueAsBytes(new GateAskResult("owner answer"));
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            } catch (Throwable failure) {
                workerFailure.set(failure);
            }
        });
        worker.start();
        try {
            when(registry.findRoutes()).thenReturn(List.of(new WorkerRegistryRepository.Route(identity,
                    URI.create("http://127.0.0.1:" + worker.getAddress().getPort()), WorkerRegistryRepository.State.READY)));
            var asked = http.postForEntity(gatePath + "/ask", new HttpEntity<>(ASK, headers), String.class);
            assertThat(asked.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(json.readTree(asked.getBody()).at("/data/answer").asText()).isEqualTo("owner answer");
            var models = http.exchange(gatePath + "/chat/models?session_id=active-session", HttpMethod.GET,
                    new HttpEntity<>(headers), String.class);
            assertThat(models.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(json.readTree(models.getBody()).at("/data/current_session_id").asText()).isEqualTo("active-session");
            assertThat(json.readTree(models.getBody()).at("/data/available_models/0/model_id").asText()).isEqualTo("chosen");

            var request = HttpRequest.newBuilder(URI.create(http.getRootUri() + gatePath + "/ask/stream"))
                    .timeout(Duration.ofSeconds(10)).header(HttpHeaders.AUTHORIZATION, headers.getFirst(HttpHeaders.AUTHORIZATION))
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE).header(HttpHeaders.ACCEPT, "application/x-ndjson")
                    .POST(HttpRequest.BodyPublishers.ofString(ASK)).build();
            var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (var reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
                assertThat(response.statusCode()).isEqualTo(200);
                assertThat(response.headers().firstValue(HttpHeaders.CONTENT_TYPE)).hasValue("application/x-ndjson");
                assertThat(json.readTree(reader.readLine())).isEqualTo(json.readTree(MESSAGE));
                consumedFirstChunk.countDown();
                assertThat(json.readTree(reader.readLine())).isEqualTo(json.readTree(DONE));
                assertThat(reader.readLine()).isNull();
            }
            workerMode.set("disconnect");
            var abandoned = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (var reader = new BufferedReader(new InputStreamReader(abandoned.body(), StandardCharsets.UTF_8))) {
                assertThat(abandoned.statusCode()).isEqualTo(200);
                assertThat(json.readTree(reader.readLine())).isEqualTo(json.readTree(MESSAGE));
            } finally {
                clientDisconnected.countDown();
            }
            assertThat(workerSawDisconnect.await(6, TimeUnit.SECONDS)).isTrue();

            workerMode.set("capacity");
            var limited = http.postForEntity(gatePath + "/ask", new HttpEntity<>(ASK, headers), String.class);
            assertThat(limited.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(limited.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("10");
            assertThat(json.readTree(limited.getBody()).at("/error/code").asText()).isEqualTo(CapacityUnavailableException.ERROR_CODE);
            var limitedStream = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(limitedStream.statusCode()).isEqualTo(503);
            assertThat(limitedStream.headers().firstValue(HttpHeaders.CONTENT_TYPE)).hasValue("application/json");
            assertThat(json.readTree(limitedStream.body()).at("/error/code").asText()).isEqualTo(CapacityUnavailableException.ERROR_CODE);
            assertThat(workerFailure.get()).isNull();
        } finally {
            consumedFirstChunk.countDown();
            clientDisconnected.countDown();
            worker.stop(0);
        }
        var unavailable = http.postForEntity(gatePath + "/ask", new HttpEntity<>(ASK, headers), String.class);
        assertThat(unavailable.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(json.readTree(unavailable.getBody()).at("/error/code").asText()).isEqualTo("run_worker_unavailable");
        headers.setAccept(List.of(MediaType.APPLICATION_NDJSON));
        var unavailableStream = http.postForEntity(gatePath + "/ask/stream", new HttpEntity<>(ASK, headers), String.class);
        assertThat(unavailableStream.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(json.readTree(unavailableStream.getBody()).at("/error/code").asText()).isEqualTo("run_worker_unavailable");
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        var history = http.exchange(gatePath + "/chat", HttpMethod.GET, new HttpEntity<>(headers), String.class);
        assertThat(history.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(json.readTree(history.getBody()).at("/data").isArray()).isTrue();
    }

    private HttpHeaders logIn() throws Exception {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        var login = http.postForEntity("/api/auth/login", new HttpEntity<>("""
                {"username":"test","password":"test"}
                """, headers), String.class);
        assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
        headers.setBearerAuth(json.readTree(login.getBody()).at("/data/token").asText());
        return headers;
    }
}
