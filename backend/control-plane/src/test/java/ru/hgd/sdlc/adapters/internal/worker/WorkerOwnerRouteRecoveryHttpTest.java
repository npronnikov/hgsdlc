package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.application.execution.command.GateAskCommand;
import ru.hgd.sdlc.application.execution.exception.GateWorkerCallException;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.result.GateAskResult;
import ru.hgd.sdlc.application.execution.result.GateAskStreamEvent;
import ru.hgd.sdlc.application.execution.result.NodeLogSource;
import ru.hgd.sdlc.application.execution.result.RunFileContentResult;
import ru.hgd.sdlc.application.execution.result.SaveRunFileResult;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.application.settings.port.out.GateConversationTimeoutSettings;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@Timeout(15)
class WorkerOwnerRouteRecoveryHttpTest {
    private static final String AUTH = "Bearer worker-owner-fixture";
    private static final GateAskCommand ASK = new GateAskCommand("Explain", null, null, null);
    private static final String OWNER_NOT_FOUND = """
            {"status":"error","error":{"code":"not_found","message":"Missing from the owned Run"}}
            """;
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void gateResponseTimeoutUsesDedicatedOrExplicitSessionBudget() {
        var settings = mock(GateConversationTimeoutSettings.class);
        when(settings.getAssistantTurnTimeoutSeconds()).thenReturn(180);
        when(settings.getAiTimeoutSeconds()).thenReturn(600);
        assertThat(WorkerGateConversationClient.responseHeaderTimeout(settings, null)).isEqualTo(Duration.ofSeconds(630));
        assertThat(WorkerGateConversationClient.responseHeaderTimeout(settings, "  ")).isEqualTo(Duration.ofSeconds(630));
        assertThat(WorkerGateConversationClient.responseHeaderTimeout(settings, "session")).isEqualTo(Duration.ofSeconds(2070));
        when(settings.getAssistantTurnTimeoutSeconds()).thenReturn(600);
        assertThat(WorkerGateConversationClient.responseHeaderTimeout(settings, null)).isEqualTo(Duration.ofSeconds(1170));
    }

    @Test
    void retiredAddressRefreshesEachReplicaAndDoesNotReplayItsPost() throws Exception {
        try (var first = new Worker("worker-0"); var second = new Worker("worker-1")) {
            var registry = new Registry(first, second);
            var apiA = registry.replica();
            var apiB = registry.replica();
            assertRead(apiA, first);
            assertRead(apiB, first);

            first.replaceAtNewAddress();
            registry.publish(first, second);
            assertThatThrownBy(() -> apiA.workspace.saveFile(first.runId, "file.txt", "a", "base", AUTH))
                    .isInstanceOf(RunWorkerUnavailableException.class);
            assertThatThrownBy(() -> apiB.gate.ask(first.runId, first.gateId, ASK, AUTH))
                    .isInstanceOf(RunWorkerUnavailableException.class);
            assertThat(first.effects).isEmpty();
            verify(registry.store, times(4)).findRoutes();

            assertThat(apiA.workspace.saveFile(first.runId, "file.txt", "a", "base", AUTH).contentHash())
                    .isEqualTo(first.identity.get().incarnationId().toString());
            assertThat(apiB.gate.ask(first.runId, first.gateId, ASK, AUTH).answer())
                    .isEqualTo(first.identity.get().incarnationId().toString());
            assertThat(first.effects).containsExactly("save-file", "ask");

            assertRead(apiA, second);
            assertRead(apiB, second);
            assertThat(second.effects).isEmpty();
            assertThat(first.rejected).isEmpty();
            assertThat(second.rejected).isEmpty();
            verify(registry.store, times(4)).findRoutes();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void silentListenerTimesOutBeforeHeadersAndRefreshesWithoutReplayingGateAsk(boolean stream) throws Exception {
        var received = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var receivedRequests = new AtomicInteger();
        var silent = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        silent.createContext("/internal/worker/runs/", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                receivedRequests.incrementAndGet();
                received.countDown();
                release.await(10, SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        silent.start();
        try (var first = new Worker("worker-0"); var second = new Worker("worker-1");
                var calls = Executors.newVirtualThreadPerTaskExecutor()) {
            var registry = new Registry(first, second);
            var silentEndpoint = URI.create("http://127.0.0.1:" + silent.getAddress().getPort());
            registry.registered.set(List.of(new Route(first.identity.get(), silentEndpoint, State.READY), second.route()));
            var api = registry.replica(Duration.ofSeconds(1));
            assertRead(api, second);
            var events = new ArrayList<GateAskStreamEvent>();

            var request = calls.submit(() -> assertThatThrownBy(() -> {
                if (stream) {
                    api.gate.streamAsk(first.runId, first.gateId, ASK, AUTH, events::add);
                } else {
                    api.gate.ask(first.runId, first.gateId, ASK, AUTH);
                }
            }).isInstanceOf(RunWorkerUnavailableException.class));
            try {
                assertThat(received.await(3, SECONDS)).isTrue();
                registry.publish(first, second);
                request.get(5, SECONDS);
                assertThat(events).isEmpty();
                assertThat(receivedRequests.get()).isEqualTo(1);
                assertThat(first.effects).isEmpty();
                verify(registry.store, times(2)).findRoutes();
            } finally {
                release.countDown();
            }

            assertThat(api.gate.ask(first.runId, first.gateId, ASK, AUTH).answer())
                    .isEqualTo(first.identity.get().incarnationId().toString());
            assertThat(first.effects).containsExactly("ask");
            assertThat(second.effects).isEmpty();
        } finally {
            silent.stop(0);
        }
    }

    @Test
    void onlyAnExplicitUnsupportedStatusAllowsLogDowngrade() throws Exception {
        try (var first = new Worker("worker-0"); var second = new Worker("worker-1")) {
            var api = new Registry(first, second).replica();
            var target = new ByteArrayOutputStream();
            first.ownerFailure = new HttpFailure(501, "unsupported");
            assertThat(api.workspace.tryStreamNodeLog(first.runId, first.gateId, 0,
                    NodeLogSource.STDOUT, AUTH, target)).isFalse();
            first.ownerFailure = new HttpFailure(404, OWNER_NOT_FOUND);
            assertThatThrownBy(() -> api.workspace.tryStreamNodeLog(first.runId, first.gateId, 0,
                    NodeLogSource.STDOUT, AUTH, target)).isInstanceOf(NotFoundException.class);
            assertThat(target.size()).isZero();
            assertThat(first.failedOwnerRequests).containsExactly("node-log-stream", "node-log-stream");
        }
    }

    @Test
    void gateAskKeepsStreamingAfterTheResponseHeaderDeadline() throws Exception {
        var receivedFirstEvent = new CountDownLatch(1);
        var finishStream = new CountDownLatch(1);
        var events = new ConcurrentLinkedQueue<GateAskStreamEvent>();
        try (var first = new Worker("worker-0"); var second = new Worker("worker-1");
                var calls = Executors.newVirtualThreadPerTaskExecutor()) {
            first.finishStream = finishStream;
            var registry = new Registry(first, second);
            var api = registry.replica(Duration.ofSeconds(1));
            assertRead(api, first);
            var request = calls.submit(() -> api.gate.streamAsk(first.runId, first.gateId, ASK, AUTH, event -> {
                events.add(event);
                receivedFirstEvent.countDown();
            }));
            try {
                assertThat(receivedFirstEvent.await(3, SECONDS)).isTrue();
                assertThat(events).containsExactly(new GateAskStreamEvent("message", "first chunk"));
                assertThatThrownBy(() -> request.get(2, SECONDS)).isInstanceOf(TimeoutException.class);
            } finally {
                finishStream.countDown();
            }
            request.get(3, SECONDS);
            assertThat(events).containsExactly(new GateAskStreamEvent("message", "first chunk"),
                    new GateAskStreamEvent("message", "second chunk"));
            assertThat(first.effects).containsExactly("ask/stream");
            verify(registry.store).findRoutes();
        }
    }

    @Test
    void staleIdentityAndTruncatedResponsesNeverDuplicateWritesOrGateEvents() throws Exception {
        try (var first = new Worker("worker-0"); var second = new Worker("worker-1")) {
            var registry = new Registry(first, second);
            var apiA = registry.replica();
            var apiB = registry.replica();
            assertRead(apiA, first);
            assertRead(apiB, first);

            first.replaceIncarnation();
            registry.publish(first, second);
            var events = new ArrayList<GateAskStreamEvent>();
            assertThatThrownBy(() -> apiA.workspace.saveFile(first.runId, "file.txt", "a", "base", AUTH))
                    .isInstanceOf(RunWorkerUnavailableException.class);
            assertThatThrownBy(() -> apiB.gate.streamAsk(first.runId, first.gateId, ASK, AUTH, events::add))
                    .isInstanceOf(RunWorkerUnavailableException.class);
            assertThat(first.effects).isEmpty();
            assertThat(first.rejected).containsExactly("save-file", "ask/stream");
            assertThat(events).isEmpty();
            verify(registry.store, times(4)).findRoutes();

            first.truncate = true;
            assertThatThrownBy(() -> apiA.workspace.saveFile(first.runId, "file.txt", "a", "base", AUTH))
                    .isInstanceOf(RunWorkerUnavailableException.class);
            assertThatThrownBy(() -> apiB.gate.streamAsk(first.runId, first.gateId, ASK, AUTH, events::add))
                    .isInstanceOf(RunWorkerUnavailableException.class);
            assertThat(first.effects).containsExactly("save-file", "ask/stream");
            assertThat(events).containsExactly(new GateAskStreamEvent("message", "first chunk"));
            assertRead(apiB, second);
            assertThat(second.effects).isEmpty();
            verify(registry.store, times(6)).findRoutes();
        }
    }

    @Test
    void staleAddressAtAnotherWorkerCannotApplyEitherOwnersWrites() throws Exception {
        try (var first = new Worker("worker-0"); var second = new Worker("worker-1")) {
            var registry = new Registry(first, second);
            var firstAtSecond = new Route(first.identity.get(), second.route().endpoint(), State.READY);
            registry.registered.set(List.of(firstAtSecond, second.route()));
            var apiA = registry.replica();
            var apiB = registry.replica();
            assertRead(apiA, second);
            assertRead(apiB, second);
            registry.publish(first, second);

            assertThatThrownBy(() -> apiA.workspace.saveFile(first.runId, "file.txt", "a", "base", AUTH))
                    .isInstanceOf(RunWorkerUnavailableException.class);
            assertThatThrownBy(() -> apiB.gate.ask(first.runId, first.gateId, ASK, AUTH))
                    .isInstanceOf(RunWorkerUnavailableException.class);
            assertThat(second.rejected).containsExactly("save-file", "ask");
            assertThat(first.effects).isEmpty();
            assertThat(second.effects).isEmpty();
            assertRead(apiA, first);
            assertRead(apiB, first);
            assertRead(apiA, second);
            assertRead(apiB, second);
            verify(registry.store, times(4)).findRoutes();
        }
    }

    @ParameterizedTest
    @CsvSource({"502, false", "504, false", "404, false", "404, true"})
    void gatewayAndWrongListenerResponsesRefreshBothReplicasWithoutReplay(int status, boolean workerError)
            throws Exception {
        try (var first = new Worker("worker-0"); var second = new Worker("worker-1")) {
            var registry = new Registry(first, second);
            var firstAtSecond = new Route(first.identity.get(), second.route().endpoint(), State.READY);
            registry.registered.set(List.of(firstAtSecond, second.route()));
            var apiA = registry.replica();
            var apiB = registry.replica();
            assertRead(apiA, second);
            assertRead(apiB, second);
            second.wrongListenerFailure = new HttpFailure(status, workerError ? OWNER_NOT_FOUND : "<html>gateway</html>");
            registry.publish(first, second);

            var events = new ArrayList<GateAskStreamEvent>();
            assertThatThrownBy(() -> apiA.workspace.saveFile(first.runId, "file.txt", "a", "base", AUTH))
                    .isInstanceOf(RunWorkerUnavailableException.class);
            assertThatThrownBy(() -> apiB.gate.streamAsk(first.runId, first.gateId, ASK, AUTH, events::add))
                    .isInstanceOf(RunWorkerUnavailableException.class);
            assertThat(second.rejected).containsExactly("save-file", "ask/stream");
            assertThat(first.effects).isEmpty();
            assertThat(second.effects).isEmpty();
            assertThat(events).isEmpty();
            verify(registry.store, times(4)).findRoutes();

            apiA.workspace.saveFile(first.runId, "file.txt", "a", "base", AUTH);
            apiB.gate.streamAsk(first.runId, first.gateId, ASK, AUTH, events::add);
            assertThat(first.effects).containsExactly("save-file", "ask/stream");
            assertThat(events).containsExactly(new GateAskStreamEvent("message", "first chunk"));
            assertRead(apiA, second);
            assertRead(apiB, second);
            verify(registry.store, times(4)).findRoutes();
        }
    }

    @ParameterizedTest
    @CsvSource({"READY, READY", "READY, DRAINING", "DRAINING, READY"})
    void reachableRoutePreservesWorkerNotFoundForWorkspaceAndGate(State cachedState, State publishedState) throws Exception {
        try (var first = new Worker("worker-0"); var second = new Worker("worker-1")) {
            var registry = new Registry(first, second);
            registry.registered.set(List.of(first.route(cachedState), second.route(cachedState)));
            var apiA = registry.replica();
            var apiB = registry.replica();
            assertRead(apiA, first);
            assertRead(apiB, second);
            first.ownerFailure = new HttpFailure(404, OWNER_NOT_FOUND);
            second.ownerFailure = new HttpFailure(404, OWNER_NOT_FOUND);
            registry.registered.set(List.of(first.route(publishedState), second.route(publishedState)));

            var events = new ArrayList<GateAskStreamEvent>();
            assertAll(
                    () -> assertThatThrownBy(() -> apiA.workspace.readFile(first.runId, "absent.txt", AUTH))
                            .isInstanceOf(NotFoundException.class).hasMessage("Missing from the owned Run"),
                    () -> assertThatThrownBy(() -> apiB.gate.streamAsk(second.runId, second.gateId, ASK, AUTH, events::add))
                            .isInstanceOfSatisfying(GateWorkerCallException.class, failure -> {
                                assertThat(failure.status()).isEqualTo(404);
                                assertThat(failure.code()).isEqualTo("not_found");
                                assertThat(failure).hasMessage("Missing from the owned Run");
                            }));
            assertThat(events).isEmpty();
            assertThat(first.failedOwnerRequests).containsExactly("file");
            assertThat(second.failedOwnerRequests).containsExactly("ask/stream");
            assertThat(first.effects).isEmpty();
            assertThat(second.effects).isEmpty();
            verify(registry.store, times(4)).findRoutes();
        }
    }

    private static void assertRead(ApiReplica api, Worker worker) {
        var file = api.workspace.readFile(worker.runId, "file.txt", AUTH);
        assertThat(file.content()).isEqualTo(worker.identity.get().incarnationId().toString());
    }

    private record ApiReplica(WorkerHttpClient workspace, WorkerGateConversationClient gate) {}

    private record HttpFailure(int status, String body) {
        void send(HttpExchange exchange) throws IOException {
            byte[] response = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, response.length);
            exchange.getResponseBody().write(response);
        }
    }

    private static final class Registry {
        private final WorkerRegistryRepository store = mock(WorkerRegistryRepository.class);
        private final RunWorkerQueueRepository queue = mock(RunWorkerQueueRepository.class);
        private final AtomicReference<List<Route>> registered = new AtomicReference<>();

        Registry(Worker first, Worker second) {
            when(queue.findOwner(first.runId)).thenReturn(Optional.of(first.identity.get().workerId()));
            when(queue.findOwner(second.runId)).thenReturn(Optional.of(second.identity.get().workerId()));
            when(store.findRoutes()).thenAnswer(call -> registered.get());
            publish(first, second);
        }

        void publish(Worker first, Worker second) {
            registered.set(List.of(first.route(), second.route()));
        }

        ApiReplica replica() {
            return replica(Duration.ofSeconds(10));
        }

        ApiReplica replica(Duration responseHeaderTimeout) {
            var routes = new WorkerRouteDirectory(store);
            return new ApiReplica(new WorkerHttpClient(queue, routes, JSON),
                    new WorkerGateConversationClient(queue, routes, JSON, sessionId -> responseHeaderTimeout));
        }
    }

    private static final class Worker implements AutoCloseable {
        private final UUID runId = UUID.randomUUID();
        private final UUID gateId = UUID.randomUUID();
        private final AtomicReference<Identity> identity;
        private final ConcurrentLinkedQueue<String> effects = new ConcurrentLinkedQueue<>();
        private final ConcurrentLinkedQueue<String> rejected = new ConcurrentLinkedQueue<>();
        private final ConcurrentLinkedQueue<String> failedOwnerRequests = new ConcurrentLinkedQueue<>();
        private volatile boolean truncate;
        private volatile CountDownLatch finishStream;
        private volatile HttpFailure wrongListenerFailure;
        private volatile HttpFailure ownerFailure;
        private HttpServer server;

        Worker(String workerId) throws IOException {
            identity = new AtomicReference<>(new Identity(workerId, UUID.randomUUID()));
            server = start();
        }

        void replaceAtNewAddress() throws IOException {
            var previous = server;
            replaceIncarnation();
            server = start();
            previous.stop(0);
        }

        void replaceIncarnation() {
            identity.updateAndGet(old -> new Identity(old.workerId(), UUID.randomUUID()));
        }

        Route route() {
            return route(State.READY);
        }

        Route route(State state) {
            return new Route(identity.get(), URI.create("http://127.0.0.1:" + server.getAddress().getPort()), state);
        }

        private HttpServer start() throws IOException {
            var listener = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            listener.createContext("/internal/worker/runs/", this::respond);
            listener.start();
            return listener;
        }

        private void respond(HttpExchange exchange) throws IOException {
            try (exchange) {
                var body = JSON.readTree(exchange.getRequestBody());
                var path = exchange.getRequestURI().getPath().split("/", 8);
                var operation = path[path.length - 1];
                var current = identity.get();
                String incarnation = current.incarnationId().toString();
                boolean gateOperation = path.length == 8;
                if (!"POST".equals(exchange.getRequestMethod())
                        || !AUTH.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    exchange.sendResponseHeaders(401, -1);
                    return;
                }
                if (!runId.toString().equals(path[4]) || (gateOperation && !gateId.toString().equals(path[6]))
                        || !current.workerId().equals(body.path("worker_id").asText())
                        || !incarnation.equals(body.path("incarnation_id").asText())) {
                    rejected.add(operation);
                    if (wrongListenerFailure != null) {
                        wrongListenerFailure.send(exchange);
                        return;
                    }
                    exchange.getResponseHeaders().set(WorkerRunWorkspaceRequest.ROUTE_STATUS, WorkerRunWorkspaceRequest.STALE);
                    exchange.sendResponseHeaders(503, -1);
                    return;
                }
                if (ownerFailure != null) {
                    failedOwnerRequests.add(operation);
                    ownerFailure.send(exchange);
                    return;
                }
                byte[] response = switch (operation) {
                    case "file" -> JSON.writeValueAsBytes(new RunFileContentResult(
                            runId, "file.txt", incarnation, 36, false, false, "text", "base"));
                    case "save-file" -> JSON.writeValueAsBytes(new SaveRunFileResult(incarnation));
                    case "ask" -> JSON.writeValueAsBytes(new GateAskResult(incarnation));
                    case "ask/stream" -> "{\"type\":\"message\",\"data\":\"first chunk\"}\n".getBytes(StandardCharsets.UTF_8);
                    default -> throw new IllegalStateException("Unexpected operation: " + operation);
                };
                boolean mutation = !"file".equals(operation);
                if (mutation) {
                    effects.add(operation);
                }
                var stream = finishStream;
                boolean chunked = stream != null && "ask/stream".equals(operation);
                exchange.sendResponseHeaders(200, chunked ? 0 : response.length + (mutation && truncate ? 10 : 0));
                var output = exchange.getResponseBody();
                output.write(response);
                output.flush();
                if (chunked && stream.await(10, SECONDS)) {
                    output.write("{\"type\":\"message\",\"data\":\"second chunk\"}\n".getBytes(StandardCharsets.UTF_8));
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
