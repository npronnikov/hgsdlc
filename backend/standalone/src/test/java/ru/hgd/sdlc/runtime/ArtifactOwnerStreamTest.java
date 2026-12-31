package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ContentDisposition;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import ru.hgd.sdlc.adapters.internal.worker.WorkerHttpClient;
import ru.hgd.sdlc.adapters.internal.worker.WorkerOwnerReadProof;
import ru.hgd.sdlc.application.auth.port.in.WorkerSessionQuery;
import ru.hgd.sdlc.application.authz.port.in.AuthorizationViews;
import ru.hgd.sdlc.application.authz.port.in.RunAccess;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.RunOwnerQueries;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.LocalArtifactDownloadReader;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerWorkspaceReader;
import ru.hgd.sdlc.application.execution.port.out.RunPrObservationReader;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.result.ArtifactDownload;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.application.execution.service.GateArtifactSelection;
import ru.hgd.sdlc.application.execution.service.RunOwnerDataQueryService;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.application.execution.support.HumanApprovalContract;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;
import ru.hgd.sdlc.domain.auth.ApiKeyPrincipal;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class ArtifactOwnerStreamTest {
    private final UUID run = UUID.randomUUID();
    private final UUID gate = UUID.randomUUID();
    private final UUID version = UUID.randomUUID();
    private final UUID project = UUID.randomUUID();
    private final User actor = User.builder().id(UUID.randomUUID()).enabled(true).username("staff").build();
    private final RunOwnerQueries queue = mock(RunOwnerQueries.class);
    private final WorkerRegistryRepository registry = mock(WorkerRegistryRepository.class);
    private final WorkerSessionQuery sessions = mock(WorkerSessionQuery.class);
    private final AuthorizationViews permissions = mock(AuthorizationViews.class);
    private final RunAccess access = mock(RunAccess.class);
    private final ExecutionGateInstanceRepository gates = mock(ExecutionGateInstanceRepository.class);
    private final GateArtifactSelection selections = mock(GateArtifactSelection.class);
    private final Identity first = new Identity("W1", UUID.randomUUID());
    private final Identity second = new Identity("W2", UUID.randomUUID());
    private final AtomicInteger calls = new AtomicInteger();
    private final ObjectMapper json = new ObjectMapper();
    private final String path = "/internal/worker/runs/" + run + "/artifact-download";
    private final String filename = "отчёт 1.bin";
    private final byte[] bytes = new byte[512_001];
    private final WorkerOwnerReadProof proof = new WorkerOwnerReadProof(
            Base64.getEncoder().encodeToString(new byte[32]), sessions, permissions);
    private final WorkerHttpClient client = new WorkerHttpClient(queue, new WorkerRouteDirectory(registry), json, proof);
    private final List<HttpServer> workers = new java.util.ArrayList<>();

    @AfterEach
    void close() {
        workers.forEach(server -> server.stop(0));
        SecurityContextHolder.clearContext();
    }

    private Route worker(Identity identity, HttpHandler handler) throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(path, request -> {
            try (request) {
                calls.incrementAndGet();
                var body = json.readTree(request.getRequestBody());
                assertThat(body.path("worker_id").asText()).isEqualTo(identity.workerId());
                assertThat(body.path("incarnation_id").asText()).isEqualTo(identity.incarnationId().toString());
                assertThat(body.path("artifact_version_id").asText()).isEqualTo(version.toString());
                assertThat(body.path("gate_id").asText()).isEqualTo(gate.toString());
                assertThat(body.path("expected_gate_version").asLong()).isEqualTo(2);
                handler.handle(request);
            }
        });
        server.start();
        workers.add(server);
        return new Route(identity, URI.create("http://127.0.0.1:" + server.getAddress().getPort()), State.READY);
    }

    private void headers(HttpExchange request, String name, long size) throws IOException {
        var headers = request.getResponseHeaders();
        headers.set("Content-Type", "application/octet-stream");
        headers.set("Content-Disposition", ContentDisposition.attachment().filename(name, StandardCharsets.UTF_8).build().toString());
        headers.set("Set-Cookie", "fixture=untrusted");
        headers.set("Authorization", "untrusted");
        request.sendResponseHeaders(200, size);
    }

    private void login(ApiKeyActor type) {
        var now = Instant.now();
        var key = new ApiKeyEntity(UUID.randomUUID(), "issuer-key", "fixture", "fixture",
                now.plusSeconds(60), now, "issuer", Set.of(project.toString()), type);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new ApiKeyPrincipal(key), null, List.of()));
        var snapshot = mock(RunView.class);
        when(snapshot.projectId()).thenReturn(project);
        when(permissions.requireRunViewSnapshot(run, actor)).thenReturn(snapshot);
        when(sessions.authenticateOwnerRead(key.getId(), actor.getId()))
                .thenReturn(new WorkerSessionQuery.KeyUser(actor, key.getAllowedProjectIds()));
    }

    private ArtifactDownload open(String authorization) {
        return client.openArtifactDownload(run, gate, version, 2, authorization);
    }

    @Test
    void splitAccuratelyDeliversBytesOnlyFromW1ForBrowserAndUserKey() throws Exception {
        new java.util.Random(2026).nextBytes(bytes);
        var auth = new AtomicReference<String>();
        var w1 = worker(first, exchange -> {
            auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            headers(exchange, filename, bytes.length);
            exchange.getResponseBody().write(bytes);
        });
        var w2 = worker(second, request -> request.sendResponseHeaders(404, -1));
        when(registry.findRoutes()).thenReturn(List.of(w1, w2));
        when(queue.findOwner(run)).thenReturn(Optional.of("W1"));
        login(ApiKeyActor.system());
        assertThatThrownBy(() -> open(null)).isInstanceOf(AccessDeniedException.class);
        assertThat(calls.get()).isZero();

        login(new ApiKeyActor(ApiKeyActor.Type.USER, actor.getId()));
        try (var stream = open(null)) {
            assertThat(auth.get()).startsWith("OwnerRead ");
            checkBytes(stream);
        }
        SecurityContextHolder.clearContext();
        try (var stream = open("Bearer test-session")) {
            assertThat(auth.get()).isEqualTo("Bearer test-session");
            checkBytes(stream);
        }
        assertThat(calls.get()).isEqualTo(2);
    }

    private void checkBytes(ArtifactDownload download) throws Exception {
        assertThat(download.filename()).isEqualTo(filename);
        assertThat(download.size()).isEqualTo(bytes.length);
        var digest = MessageDigest.getInstance("SHA-256");
        assertThat(digest.digest(download.stream().readAllBytes())).isEqualTo(digest.digest(bytes));
    }

    @Test
    void onlyAnExplicitStaleOwnerMayRerouteAndRecheckAccess() throws Exception {
        var w1 = worker(first, exchange -> {
            exchange.getResponseHeaders().set("X-HGSDLC-Worker-Route", "stale");
            exchange.sendResponseHeaders(503, -1);
        });
        var w2 = worker(second, exchange -> {
            headers(exchange, filename, bytes.length);
            exchange.getResponseBody().write(bytes);
        });
        when(queue.findOwner(run)).thenReturn(Optional.of("W1")).thenReturn(Optional.of("W2"));
        when(registry.findRoutes()).thenReturn(List.of(w1)).thenReturn(List.of(w2));
        login(new ApiKeyActor(ApiKeyActor.Type.USER, actor.getId()));
        try (var download = open(null)) {
            checkBytes(download);
        }
        verify(permissions, atLeast(2)).requireRunViewSnapshot(run, actor);
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void upstreamTruncationIsNeverStitchedWithAnotherOwner() throws Exception {
        var w1 = worker(first, exchange -> {
            headers(exchange, filename, bytes.length);
            exchange.getResponseBody().write(bytes, 0, 65536);
            exchange.getResponseBody().flush();
        });
        when(registry.findRoutes()).thenReturn(List.of(w1));
        when(queue.findOwner(run)).thenReturn(Optional.of("W1"));
        try (var download = open("Bearer test-session")) {
            assertThatThrownBy(() -> download.stream().readAllBytes()).isInstanceOf(IOException.class);
        }
        assertThat(calls.get()).isOne();
    }

    @Test
    void unsafeFilenameAndErrorStatusNeverBecomeSuccess() throws Exception {
        var w1 = worker(first, exchange -> {
            switch (calls.get()) {
                case 1 -> headers(exchange, "../outside", bytes.length);
                case 2 -> exchange.sendResponseHeaders(404, -1);
                case 3 -> {
                    exchange.getResponseHeaders().set("X-HGSDLC-Artifact-Error", "ARTIFACT_VERSION_MISMATCH");
                    exchange.sendResponseHeaders(409, -1);
                }
                default -> exchange.sendResponseHeaders(503, -1);
            }
        });
        when(registry.findRoutes()).thenReturn(List.of(w1));
        when(queue.findOwner(run)).thenReturn(Optional.of("W1"));
        assertThatThrownBy(() -> open("Bearer ui")).isInstanceOf(RunWorkerUnavailableException.class);
        assertThatThrownBy(() -> open("Bearer ui")).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> open("Bearer ui")).isInstanceOf(ArtifactDownload.Failure.class)
                .hasMessage("ARTIFACT_VERSION_MISMATCH");
        assertThatThrownBy(() -> open("Bearer ui")).isInstanceOf(RunWorkerUnavailableException.class);
        assertThat(calls.get()).isEqualTo(4);
    }

    @Test
    void browserCancellationClosesTheRemoteResponseBeforeEof() throws Exception {
        var cancelled = new CountDownLatch(1);
        var w1 = worker(first, exchange -> {
            headers(exchange, filename, 256L * 1024 * 1024);
            try {
                for (int i = 0; i < 4096; i++) exchange.getResponseBody().write(bytes, 0, 65536);
            } catch (IOException disconnected) {
                cancelled.countDown();
            }
        });
        when(registry.findRoutes()).thenReturn(List.of(w1));
        when(queue.findOwner(run)).thenReturn(Optional.of("W1"));
        try (var body = open("Bearer ui")) {
            assertThat(body.stream().readNBytes(11)).hasSize(11);
        }
        assertThat(cancelled.await(8, TimeUnit.SECONDS)).isTrue();
        assertThat(calls.get()).isOne();
    }

    private RunOwnerDataQueryService queries(Optional<RunOwnerWorkspaceReader> owner, LocalArtifactDownloadReader local) {
        when(gates.findById(gate)).thenReturn(Optional.of(GateInstanceEntity.builder().id(gate).runId(run).build()));
        return new RunOwnerDataQueryService(access, mock(ExecutionRunRepository.class), gates, mock(HumanApprovalContract.class),
                Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.ofNullable(local),
                selections, owner, mock(RunPrObservationReader.class), owner.isPresent() ? "api" : "standalone");
    }

    @Test
    void gateClosureWhileWaitingForTheOwnerClosesTheStreamBeforeExposingIt() throws Exception {
        var owner = mock(RunOwnerWorkspaceReader.class);
        var input = mock(InputStream.class);
        var selected = mock(GateArtifactSelection.Selection.class);
        when(selected.size()).thenReturn((long) bytes.length);
        when(selected.filename()).thenReturn(filename);
        when(selections.require(run, gate, version, 2L)).thenReturn(selected)
                .thenThrow(new ArtifactDownload.Failure(ArtifactDownload.Reason.GATE_VERSION_CONFLICT));
        when(owner.openArtifactDownload(run, gate, version, 2L, null))
                .thenReturn(new ArtifactDownload(filename, bytes.length, input));
        var api = queries(Optional.of(owner), null);
        assertThatThrownBy(() -> api.openArtifactDownload(run, gate, version, 2, actor, null))
                .isInstanceOf(ArtifactDownload.Failure.class).hasMessage("GATE_VERSION_CONFLICT");
        verify(input).close();
        verify(input, never()).read(any(byte[].class), anyInt(), anyInt());
        verify(access, times(2)).requireRunView(run, actor);
    }

    @Test
    void standaloneDoesNotRouteOrReadFilesOutsideTheCurrentGate() throws Exception {
        var local = mock(LocalArtifactDownloadReader.class);
        var selected = mock(GateArtifactSelection.Selection.class);
        when(selected.size()).thenReturn((long) bytes.length);
        when(selected.filename()).thenReturn(filename);
        when(selections.require(run, gate, version, 2L)).thenReturn(selected);
        when(local.openDownload(run, gate, version, 2L))
                .thenAnswer(call -> new ArtifactDownload(filename, bytes.length, new ByteArrayInputStream(bytes)));
        var standalone = queries(Optional.empty(), local);
        try (var download = standalone.openArtifactDownload(run, gate, version, 2L, actor, null)) {
            checkBytes(download);
        }
        when(selections.require(run, gate, version, 2L)).thenThrow(new NotFoundException("Previous gate"));
        assertThatThrownBy(() -> standalone.openArtifactDownload(run, gate, version, 2L, actor, null))
                .isInstanceOf(NotFoundException.class);
        verify(local).openDownload(run, gate, version, 2L);
        verifyNoInteractions(queue);
    }
}
