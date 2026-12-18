package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import ru.hgd.sdlc.application.auth.exception.AuthException;
import ru.hgd.sdlc.application.execution.exception.GateWorkerCallException;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.port.out.WorkerWakeSender.Outcome;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.domain.auth.User;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WorkerHttpClientProtocolTest {
    private static final String VERSION_HEADER = "X-HGSDLC-Worker-Protocol-Version";
    private static final String AUTH = "Bearer worker-owner-fixture";

    private enum Client {
        WORKSPACE, GATE, ASSISTANT, OBSERVABILITY, WAKE
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void stampsTheProtocolVersionOnTheRequest(Client client) throws Exception {
        var received = new AtomicReference<List<String>>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/worker/", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                received.set(exchange.getRequestHeaders().get(VERSION_HEADER));
                if (client == Client.WAKE) {
                    exchange.sendResponseHeaders(202, -1);
                } else {
                    byte[] body = """
                            {"status":"error","error":{"code":"unauthorized","message":"Authentication is required"}}
                            """.getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(401, body.length);
                    exchange.getResponseBody().write(body);
                }
            }
        });
        server.start();
        try {
            var endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            invoke(client, endpoint);
            assertThat(received.get()).containsExactly("1");
        } finally {
            server.stop(0);
        }
    }

    private void invoke(Client client, URI endpoint) {
        var mapper = new ObjectMapper();
        var runId = UUID.randomUUID();
        var identity = new Identity("worker-0", UUID.randomUUID());
        var route = new Route(identity, endpoint, State.DRAINING);
        var owner = new Registration(identity, endpoint, "/workspace", "default", 1);
        var caller = new MockHttpServletRequest();
        caller.addHeader("Authorization", AUTH);
        var queue = mock(RunWorkerQueueRepository.class);
        when(queue.findOwner(runId)).thenReturn(Optional.of(identity.workerId()));
        var registry = mock(WorkerRegistryRepository.class);
        when(registry.findRoutes()).thenReturn(List.of(route));
        var routes = new WorkerRouteDirectory(registry);
        switch (client) {
            case WORKSPACE -> assertThatThrownBy(() ->
                    new WorkerHttpClient(queue, routes, mapper).readTree(runId, null, AUTH))
                    .isInstanceOf(AuthException.class);
            case GATE -> assertThatThrownBy(() -> new WorkerGateConversationClient(queue, routes, mapper,
                    session -> Duration.ofSeconds(2)).models(runId, UUID.randomUUID(), null, AUTH))
                    .isInstanceOf(GateWorkerCallException.class);
            case ASSISTANT -> assertThatThrownBy(() ->
                    new WorkerAssistantConversationClient(mapper, caller).models(
                            new ru.hgd.sdlc.application.assistant.port.in.AssistantConversationAccess.OwnerAddress(
                                    new ru.hgd.sdlc.application.assistant.port.in.AssistantConversationAccess.OwnerIdentity(
                                            owner.identity().workerId(), owner.identity().incarnationId()), owner.endpoint()), UUID.randomUUID()))
                    .isInstanceOf(AuthException.class);
            case OBSERVABILITY -> {
                var transport = new WorkerObservabilityHttpClient(mapper);
                try {
                    assertThatThrownBy(() -> transport.disk(route, AUTH)).isInstanceOf(AuthException.class);
                } finally {
                    transport.close();
                }
            }
            case WAKE -> {
                SecurityContextHolder.getContext().setAuthentication(
                        UsernamePasswordAuthenticationToken.authenticated(new User(), "worker-owner-fixture", List.of()));
                try {
                    assertThat(new WorkerHttpClient(queue, routes, mapper).send(route, runId))
                            .isEqualTo(Outcome.DELIVERED);
                } finally {
                    SecurityContextHolder.clearContext();
                }
            }
        }
    }
}
