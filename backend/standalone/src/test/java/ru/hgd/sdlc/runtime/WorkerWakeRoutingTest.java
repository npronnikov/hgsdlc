package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import ru.hgd.sdlc.adapters.internal.worker.WorkerHttpClient;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.port.out.WorkerWakeSender;
import ru.hgd.sdlc.application.execution.service.RunWorkerApplicationService;
import ru.hgd.sdlc.application.execution.service.RunWorkerWakeRouter;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.domain.auth.User;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class WorkerWakeRoutingTest {
    @Test
    void staleReplyRefreshesTheDirectoryWithoutRepeatingThePost() throws Exception {
        var queue = mock(RunWorkerQueueRepository.class);
        var registry = mock(WorkerRegistryRepository.class);
        var runId = UUID.randomUUID();
        var original = new Identity("worker-0", UUID.randomUUID());
        var replacement = new Identity("worker-0", UUID.randomUUID());
        var calls = new AtomicInteger();
        var firstRequest = new AtomicReference<Arrival>();
        var nextRequest = new AtomicReference<Arrival>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/worker/runs/", exchange -> {
            try (exchange) {
                int call = calls.incrementAndGet();
                var arrival = new Arrival(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                        new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                (call == 1 ? firstRequest : nextRequest).set(arrival);
                exchange.sendResponseHeaders(call == 1 ? 409 : 202, -1);
            }
        });
        server.start();
        try {
            var endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            when(queue.findOwner(runId)).thenAnswer(invocation -> {
                assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
                return Optional.of(original.workerId());
            });
            when(registry.findRoutes())
                    .thenReturn(List.of(new Route(original, endpoint, State.READY)))
                    .thenReturn(List.of(new Route(replacement, endpoint, State.DRAINING)));
            var mapper = new ObjectMapper();
            var routes = new WorkerRouteDirectory(registry);
            var router = new RunWorkerWakeRouter(queue, routes, new WorkerHttpClient(queue, routes, mapper));
            var service = new RunWorkerApplicationService(router);
            SecurityContextHolder.getContext().setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated(new User(), "worker-test", List.of()));

            service.wakeAfterCommit(runId);
            assertEquals(1, calls.get());
            assertArrival(firstRequest.get(), original, runId, mapper);
            assertEquals(replacement, routes.lookup(original.workerId()).orElseThrow().identity());

            service.wakeAfterCommit(runId);
            assertEquals(2, calls.get());
            assertArrival(nextRequest.get(), replacement, runId, mapper);
        } finally {
            SecurityContextHolder.clearContext();
            server.stop(0);
        }
    }

    @Test
    void missingOrStartingOwnerDoesNotSendWake() {
        var queue = mock(RunWorkerQueueRepository.class);
        var registry = mock(WorkerRegistryRepository.class);
        var runId = UUID.randomUUID();
        var started = new Identity("worker-0", UUID.randomUUID());
        when(queue.findOwner(runId)).thenReturn(Optional.of(started.workerId()));
        when(registry.findRoutes()).thenReturn(
                List.of(new Route(started, URI.create("http://worker-0:8080"), State.STARTING)));
        var sender = mock(WorkerWakeSender.class);
        var router = new RunWorkerWakeRouter(queue, new WorkerRouteDirectory(registry), sender);

        router.wake(UUID.randomUUID());
        router.wake(runId);

        verifyNoInteractions(sender);
        verify(registry).findRoutes();
    }

    private void assertArrival(Arrival actual, Identity identity, UUID runId, ObjectMapper mapper) throws Exception {
        assertEquals("POST", actual.method());
        assertEquals("/internal/worker/runs/" + runId + "/wake", actual.path());
        var payload = mapper.readTree(actual.body());
        assertEquals(identity.workerId(), payload.path("worker_id").asText());
        assertEquals(identity.incarnationId().toString(), payload.path("incarnation_id").asText());
    }

    private record Arrival(String method, String path, String body) {}
}
