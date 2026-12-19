package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import ru.hgd.sdlc.application.auth.exception.AuthException;
import ru.hgd.sdlc.application.execution.exception.GateWorkerCallException;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.WorkerRoutingQueries.WorkerIdentity;
import ru.hgd.sdlc.application.execution.port.in.WorkerRoutingQueries.WorkerRoute;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.port.out.WorkerWakeSender.Outcome;
import ru.hgd.sdlc.application.execution.result.DiskSpaceInfo;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.serverstate.WorkerObservation;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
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

    @Test
    void observabilityUsesTheAddressedIdentityAndRejectsMismatchedResponses() throws Exception {
        var identity = new WorkerIdentity("worker + / 0", UUID.randomUUID());
        var mapper = new ObjectMapper();
        var observation = new WorkerObservation<>(identity.workerId(), identity.incarnationId(), null,
                new DiskSpaceInfo(10, 20));
        var reply = new AtomicReference<>(observation);
        var status = new AtomicInteger(200);
        var headers = new AtomicReference<List<String>>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/worker/observability/disk", exchange -> {
            try (exchange) {
                var request = exchange.getRequestHeaders();
                headers.set(List.of(exchange.getRequestURI().getPath(), exchange.getRequestMethod(),
                        request.getFirst("Authorization"), request.getFirst("Accept"),
                        request.getFirst("X-HGSDLC-Worker-Id"), request.getFirst("X-HGSDLC-Worker-Incarnation")));
                byte[] body = mapper.writeValueAsBytes(reply.get());
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status.get(), body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        var transport = new WorkerObservabilityHttpClient(mapper);
        try {
            var route = new WorkerRoute(identity, URI.create("http://127.0.0.1:" + server.getAddress().getPort()));
            assertThat(transport.disk(route, AUTH)).isEqualTo(observation);
            assertThat(headers.get()).containsExactly("/internal/worker/observability/disk", "GET", AUTH,
                    "application/json", "worker+%2B+%2F+0", identity.incarnationId().toString());

            reply.set(new WorkerObservation<>(identity.workerId(), UUID.randomUUID(), null, observation.value()));
            assertThatThrownBy(() -> transport.disk(route, AUTH)).isInstanceOf(RunWorkerUnavailableException.class);
            reply.set(new WorkerObservation<>("other-worker", identity.incarnationId(), null, observation.value()));
            assertThatThrownBy(() -> transport.disk(route, AUTH)).isInstanceOf(RunWorkerUnavailableException.class);

            status.set(403);
            assertThatThrownBy(() -> transport.disk(route, AUTH)).isInstanceOf(ForbiddenException.class);
            status.set(503);
            assertThatThrownBy(() -> transport.disk(route, AUTH)).isInstanceOf(RunWorkerUnavailableException.class);
        } finally {
            transport.close();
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
                    assertThatThrownBy(() -> transport.disk(routes.findRoute(identity.workerId()).orElseThrow(), AUTH)).isInstanceOf(AuthException.class);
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
