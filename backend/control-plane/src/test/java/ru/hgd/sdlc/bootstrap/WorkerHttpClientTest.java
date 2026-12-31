package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import ru.hgd.sdlc.adapters.internal.worker.WorkerHttpClient;
import ru.hgd.sdlc.application.auth.port.in.WorkerSessionQuery;
import ru.hgd.sdlc.application.authz.port.in.AuthorizationViews;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerAdapter;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.RunWorkerWakeRouter;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.auth.User;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WorkerHttpClientTest {
    private static final String CREDENTIAL = "Bearer transport-test";
    private final ObjectMapper json = new ObjectMapper().registerModule(new JavaTimeModule());
    private final UUID runId = UUID.randomUUID();
    private final Identity owner = new Identity("owner", UUID.randomUUID());
    private HttpServer server;
    private AnnotationConfigApplicationContext context;
    private WorkerHttpClient client;

    @BeforeEach
    void startListener() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        URI endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        var queue = mock(RunWorkerQueueRepository.class);
        when(queue.findOwner(runId)).thenReturn(Optional.of(owner.workerId()));
        var registry = mock(WorkerRegistryRepository.class);
        when(registry.findRoutes()).thenReturn(List.of(new Route(owner, endpoint, State.READY)));
        context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources()
                .addFirst(new MapPropertySource("api-role", Map.of("hgsdlc.application.role", "api")));
        context.registerBean(ObjectMapper.class, () -> json);
        context.registerBean(RunWorkerQueueRepository.class, () -> queue);
        context.registerBean(WorkerRegistryRepository.class, () -> registry);
        context.registerBean(SettingsRepository.class, () -> mock(SettingsRepository.class));
        context.registerBean(WorkerSessionQuery.class, () -> mock(WorkerSessionQuery.class));
        context.registerBean(AuthorizationViews.class, () -> mock(AuthorizationViews.class));
        context.register(WorkerOwnerReadConfiguration.class);
        context.refresh();
        client = context.getBean(WorkerHttpClient.class);
    }

    @AfterEach
    void stopListener() {
        if (context != null) {
            context.close();
        }
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void readsWorkspaceTreeWithOriginalCredentialAndOwnerIdentity() throws IOException {
        var request = respond("/internal/worker/runs/" + runId + "/tree", """
                {"workspaceReady":true,"path":"app","nodes":[]}
                """);

        var tree = client.readTree(runId, "app", CREDENTIAL);

        assertTrue(tree.workspaceReady());
        assertEquals("app", tree.path());
        assertEquals(List.of(), tree.nodes());
        assertRequest(request, """
                {"worker_id":"owner","incarnation_id":"%s","path":"app","item_id":null,
                 "offset":null,"source":null,"review_head_sha":null}
                """.formatted(owner.incarnationId()));
    }

    @Test
    void inspectsBenchmarkSourceWithItsHistoricalResponseShape() throws IOException {
        var request = respond("/internal/worker/runs/" + runId + "/benchmark-source", """
                {"checkedAt":"1970-01-01T00:00:00Z","status":"HEALTHY","reason":null,
                 "manifest":{"repositories":["app"]}}
                """);

        var health = client.inspectSource(runId, owner, 4294967296L, List.of("app", "docs"), CREDENTIAL);

        assertEquals(Instant.EPOCH, health.checkedAt());
        assertEquals("HEALTHY", health.status());
        assertNull(health.reason());
        assertEquals(Map.of("repositories", List.of("app")), health.manifest());
        assertRequest(request, """
                {"worker_id":"owner","incarnation_id":"%s","source_version":4294967296,
                 "aliases":["app","docs"]}
                """.formatted(owner.incarnationId()));
    }

    @Test
    void readsBenchmarkJudgeLogWithLongOffset() throws IOException {
        UUID caseId = UUID.randomUUID();
        UUID evaluationId = UUID.randomUUID();
        var request = respond("/internal/worker/benchmarks/" + runId + "/cases/" + caseId
                + "/evaluations/" + evaluationId + "/log", """
                {"content":"out","offset":4294967299,"size":4294967300,"running":true}
                """);

        var log = client.readLog(owner.workerId(), runId, caseId, evaluationId, "stdout", 4294967296L, CREDENTIAL);

        assertEquals("out", log.content());
        assertEquals(4294967299L, log.offset());
        assertEquals(4294967300L, log.size());
        assertTrue(log.running());
        assertRequest(request, """
                {"workerId":"owner","incarnationId":"%s","source":"stdout","offset":4294967296}
                """.formatted(owner.incarnationId()));
    }

    @Test
    void apiWakeForwardsTheUserCredentialAndWorkerIdentity() throws IOException {
        var request = respond("/internal/worker/runs/" + runId + "/wake", 202, "");
        var authentication = UsernamePasswordAuthenticationToken.authenticated(
                new User(), CREDENTIAL.substring("Bearer ".length()), List.of());

        assertEquals(Set.of("apiRunWakeAdapter"), context.getBeansOfType(RunWorkerAdapter.class).keySet());
        assertInstanceOf(RunWorkerWakeRouter.class, context.getBean(RunWorkerAdapter.class));
        SecurityContextHolder.getContext().setAuthentication(authentication);
        try {
            context.getBean(RunWorkerAdapter.class).wake(runId);
        } finally {
            SecurityContextHolder.clearContext();
        }

        assertRequest(request, """
                {"worker_id":"owner","incarnation_id":"%s"}
                """.formatted(owner.incarnationId()));
    }

    @Test
    void apiWakeLeavesTheRunForPollingWithoutAUserCredential() {
        var request = respond("/internal/worker/runs/" + runId + "/wake", 202, "");

        context.getBean(RunWorkerAdapter.class).wake(runId);

        assertNull(request.get());
    }

    private AtomicReference<Request> respond(String path, String responseBody) {
        return respond(path, 200, responseBody);
    }

    private AtomicReference<Request> respond(String path, int status, String responseBody) {
        var request = new AtomicReference<Request>();
        server.createContext("/", exchange -> {
            try (exchange) {
                var headers = exchange.getRequestHeaders();
                request.set(new Request(exchange.getRequestMethod(),
                        headers.getFirst("Authorization"), headers.getFirst("Content-Type"),
                        headers.getFirst("X-HGSDLC-Worker-Protocol-Version"),
                        json.readTree(exchange.getRequestBody())));
                byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(path.equals(exchange.getRequestURI().toString()) ? status : 404, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        return request;
    }

    private void assertRequest(AtomicReference<Request> captured, String body) throws IOException {
        assertRequest(captured, CREDENTIAL, body);
    }

    private void assertRequest(AtomicReference<Request> captured, String authorization, String body) throws IOException {
        var request = captured.get();
        assertNotNull(request);
        assertEquals("POST", request.method());
        assertEquals(authorization, request.authorization());
        assertEquals("application/json", request.contentType());
        assertEquals("1", request.protocolVersion());
        assertEquals(json.readTree(body), request.body());
    }

    private record Request(String method, String authorization, String contentType,
            String protocolVersion, JsonNode body) {}
}
