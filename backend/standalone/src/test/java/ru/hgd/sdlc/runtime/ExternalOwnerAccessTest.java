package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import ru.hgd.sdlc.adapters.internal.worker.WorkerHttpClient;
import ru.hgd.sdlc.adapters.internal.worker.WorkerOwnerReadFilter;
import ru.hgd.sdlc.adapters.internal.worker.WorkerOwnerReadProof;
import ru.hgd.sdlc.application.auth.port.in.WorkerSessionQuery;
import ru.hgd.sdlc.application.authz.port.in.AuthorizationViews;
import ru.hgd.sdlc.application.execution.port.in.RunOwnerQueries;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.result.NodeLogResult;
import ru.hgd.sdlc.application.execution.result.NodeLogSource;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;
import ru.hgd.sdlc.domain.auth.ApiKeyPrincipal;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import ru.hgd.sdlc.application.execution.command.CreateGateReviewCommentCommand;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunAccess;
import ru.hgd.sdlc.application.execution.port.in.GateRunLookup;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.adapters.internal.worker.WorkerGateContextController;
import ru.hgd.sdlc.application.execution.service.GateReviewCommentService;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ExternalOwnerAccessTest {
    private final UUID run = UUID.randomUUID();
    private final UUID project = UUID.randomUUID();
    private final UUID item = UUID.randomUUID();
    private final UUID actor = UUID.randomUUID();
    private final Identity owner = new Identity("W1", UUID.randomUUID());
    private final RunOwnerQueries queue = mock(RunOwnerQueries.class);
    private final WorkerRegistryRepository registry = mock(WorkerRegistryRepository.class);
    private final ObjectMapper mapper = new ObjectMapper();

    private final WorkerSessionQuery sessions = mock(WorkerSessionQuery.class);
    private final AuthorizationViews access = mock(AuthorizationViews.class);
    private final User user = User.builder().id(actor).username("runner").enabled(true).build();
    private final String secret = Base64.getEncoder().encodeToString(new byte[32]);
    private final WorkerOwnerReadProof proof = new WorkerOwnerReadProof(secret, sessions, access);
    private final String path = "/internal/worker/runs/" + run + "/node-log";

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private ApiKeyEntity authenticate(ApiKeyActor type) {
        Instant now = Instant.now();
        var key = new ApiKeyEntity(UUID.randomUUID(), "fixture", "fixture", "fixture-hash",
                now.plusSeconds(60), now, "issuer", Set.of(project.toString()), type);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new ApiKeyPrincipal(key), null, List.of()));
        return key;
    }

    @Test
    void externalCallerMustNotForwardKeyOrMixItWithTheSessionCredential() throws Exception {
        var calls = new AtomicInteger();
        var worker = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        worker.createContext("/internal/worker/runs/", exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                exchange.sendResponseHeaders(403, -1);
            }
        });
        worker.start();
        try {
            var endpoint = URI.create("http://127.0.0.1:" + worker.getAddress().getPort());
            when(queue.findOwner(run)).thenReturn(Optional.of(owner.workerId()));
            when(registry.findRoutes()).thenReturn(List.of(new Route(owner, endpoint, State.READY)));
            var http = new WorkerHttpClient(queue, new WorkerRouteDirectory(registry), mapper, proof);
            authenticate(new ApiKeyActor(ApiKeyActor.Type.USER, actor));
            for (String credential : List.of("ApiKey fixture-only", "Bearer fixture-only")) {
                assertThatThrownBy(() -> http.readNodeLog(run, item, 0, NodeLogSource.STDOUT, credential))
                        .isInstanceOf(AccessDeniedException.class);
            }
            assertThat(calls.get()).isZero();
        } finally {
            worker.stop(0);
        }
    }

    private ApiKeyEntity activeUserKey() {
        var key = authenticate(new ApiKeyActor(ApiKeyActor.Type.USER, actor));
        var view = mock(RunView.class);
        when(view.projectId()).thenReturn(project);
        when(access.requireRunViewSnapshot(run, user)).thenReturn(view);
        when(sessions.authenticateOwnerRead(key.getId(), actor))
                .thenReturn(new WorkerSessionQuery.KeyUser(user, key.getAllowedProjectIds()));
        return key;
    }

    private int dispatch(String auth, String uri, byte[] requestBody, AtomicInteger reads) throws Exception {
        SecurityContextHolder.clearContext();
        var request = new MockHttpServletRequest("POST", uri);
        request.addHeader("Authorization", auth);
        request.setContent(requestBody);
        var response = new MockHttpServletResponse();
        new WorkerOwnerReadFilter(proof).doFilter(request, response, (incoming, outgoing) -> {
            assertThat(SecurityContextHolder.getContext().getAuthentication().getPrincipal()).isSameAs(user);
            assertThat(incoming.getInputStream().readAllBytes()).isEqualTo(requestBody);
            reads.incrementAndGet();
        });
        return response.getStatus();
    }

    @Test
    void signedUserKeyConfirmsOnlyTheOwnedGateThroughTheWorkerBoundary() throws Exception {
        var key = activeUserKey();
        var session = mock(WorkerRegistrationSession.class);
        when(session.identity()).thenReturn(owner);
        when(session.canAccessOwnedWorkspace()).thenReturn(true);
        var registrations = new StaticListableBeanFactory(Map.of("owner", session));
        var owned = mock(RunWorkerQueueRepository.class);
        var work = new RunWork(run, owner.workerId(), owner.incarnationId(), 1L, "review", null);
        when(owned.findOwnedRun(owner, run)).thenReturn(Optional.of(
                new RunWorkerQueueRepository.OwnedRun(work, RunStatus.WAITING_GATE)));
        var gates = mock(GateRunLookup.class);
        when(gates.findRunIdByGateId(item)).thenReturn(Optional.of(run));
        var workerAccess = new WorkerRunAccess(registrations.getBeanProvider(WorkerRegistrationSession.class), owned, gates);
        var review = mock(GateReviewCommentService.class);
        var selection = new CreateGateReviewCommentCommand(1L, null, "main", "README.md", "HEAD",
                "a".repeat(40), "b".repeat(40), new CreateGateReviewCommentCommand.SelectionRange(1, 1, 1, 5),
                "line", "note", UUID.randomUUID());
        when(review.confirmContext(item, selection, user)).thenReturn("d".repeat(64));
        var mvc = MockMvcBuilders.standaloneSetup(new WorkerGateContextController(workerAccess, review))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .addFilters(new WorkerOwnerReadFilter(proof)).build();
        var worker = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var calls = new AtomicInteger();
        worker.createContext(path.replace("node-log", "confirm-gate-context"), exchange -> {
            try (exchange) {
                try {
                    var auth = exchange.getRequestHeaders().getFirst("Authorization");
                    var body = exchange.getRequestBody().readAllBytes();
                    assertThat(auth).startsWith("OwnerRead ").doesNotContain("ApiKey", "fixture", "issuer");
                    assertThat(new String(body, StandardCharsets.UTF_8)).doesNotContain("fixture", "issuer", "Authorization");
                    var response = mvc.perform(post(exchange.getRequestURI()).contentType("application/json")
                            .header("Authorization", auth).content(body)).andReturn().getResponse();
                    byte[] data = response.getContentAsByteArray();
                    exchange.sendResponseHeaders(response.getStatus(), data.length);
                    exchange.getResponseBody().write(data);
                    calls.incrementAndGet();
                } catch (Exception | AssertionError failure) {
                    exchange.sendResponseHeaders(500, -1);
                } finally {
                    SecurityContextHolder.clearContext();
                }
            }
        });
        worker.start();
        try {
            var endpoint = URI.create("http://127.0.0.1:" + worker.getAddress().getPort());
            when(queue.findOwner(run)).thenReturn(Optional.of(owner.workerId()));
            when(registry.findRoutes()).thenReturn(List.of(new Route(owner, endpoint, State.READY)));
            var http = new WorkerHttpClient(queue, new WorkerRouteDirectory(registry), mapper, proof);
            assertThat(http.confirmComment(run, item, selection, null)).isEqualTo("d".repeat(64));
            verify(sessions, times(2)).authenticateOwnerRead(key.getId(), actor);
            verify(access, times(2)).requireRunViewSnapshot(run, user);
            verify(review).confirmContext(item, selection, user);
            when(sessions.authenticateOwnerRead(key.getId(), actor)).thenReturn(null);
            assertThatThrownBy(() -> http.confirmComment(run, item, selection, null))
                    .isInstanceOf(AccessDeniedException.class);
            assertThat(calls.get()).isOne();
            verifyNoMoreInteractions(review);
        } finally {
            worker.stop(0);
        }
    }

    @Test
    void mixedProofAndBearerCannotBeTreatedAsUiAccess() throws Exception {
        var principal = new ApiKeyPrincipal(activeUserKey());
        byte[] body = mapper.writeValueAsBytes(Map.of("item_id", item));
        String signed = proof.sign(principal, path, body);
        var request = new MockHttpServletRequest("POST", path);
        request.addHeader("Authorization", "Bearer ui-session-fixture");
        request.addHeader("Authorization", signed);
        request.setContent(body);
        var result = new MockHttpServletResponse();
        SecurityContextHolder.clearContext();
        new WorkerOwnerReadFilter(proof).doFilter(request, result, (incoming, outgoing) ->
                org.junit.jupiter.api.Assertions.fail("Mixed credentials reached a Worker controller"));
        assertThat(result.getStatus()).isEqualTo(403);
    }

    @Test
    void workerBindsOperationScopeItemAndIncarnationAndRechecksLiveAccess() throws Exception {
        var key = activeUserKey();
        var principal = new ApiKeyPrincipal(key);
        byte[] body = mapper.writeValueAsBytes(Map.of("worker_id", owner.workerId(),
                "incarnation_id", owner.incarnationId(), "item_id", item, "source", "stdout"));
        var proofHeader = proof.sign(principal, path, body);
        var reads = new AtomicInteger();
        assertThat(dispatch(proofHeader, path, body, reads)).isEqualTo(200);
        assertThat(dispatch(proofHeader, path.replace(run.toString(), UUID.randomUUID().toString()), body, reads)).isEqualTo(403);
        assertThat(dispatch(proofHeader, path.replace("node-log", "gate-diff"), body, reads)).isEqualTo(403);
        assertThat(dispatch(proofHeader.replace(actor.toString(), UUID.randomUUID().toString()), path, body, reads)).isEqualTo(403);
        assertThat(dispatch("OwnerRead " + actor, path, body, reads)).isEqualTo(403);
        for (String id : List.of(item.toString(), owner.workerId(), owner.incarnationId().toString(), "stdout")) {
            var changed = new String(body, StandardCharsets.UTF_8)
                    .replace(id, UUID.randomUUID().toString()).getBytes(StandardCharsets.UTF_8);
            assertThat(dispatch(proofHeader, path, changed, reads)).isEqualTo(403);
        }
        when(sessions.authenticateOwnerRead(key.getId(), actor))
                .thenReturn(new WorkerSessionQuery.KeyUser(user, Set.of(UUID.randomUUID().toString())))
                .thenReturn(null);
        assertThat(dispatch(proofHeader, path, body, reads)).isEqualTo(403);
        assertThat(dispatch(proofHeader, path, body, reads)).isEqualTo(403);
        assertThat(reads.get()).isOne();
        when(sessions.authenticateOwnerRead(key.getId(), actor))
                .thenReturn(new WorkerSessionQuery.KeyUser(user, key.getAllowedProjectIds()));
        user.setEnabled(false);
        assertThat(dispatch(proofHeader, path, body, reads)).isEqualTo(403);
        user.setEnabled(true);
        when(access.requireRunViewSnapshot(run, user)).thenThrow(new ForbiddenException("Role changed"));
        assertThat(dispatch(proofHeader, path, body, reads)).isEqualTo(403);
        assertThat(reads.get()).isOne();
        assertThatThrownBy(() -> new WorkerOwnerReadProof("", sessions, access).sign(principal, path, body))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void apiWithoutWorkspaceRoutesOnlyUserReadsAndRefreshesStaleOwnerOnce() throws Exception {
        var key = activeUserKey();
        var next = new Identity("W2", UUID.randomUUID());
        var calls = new AtomicInteger();
        var proofAtOwner = new AtomicReference<String>();
        var worker = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        worker.createContext(path, exchange -> {
            try (exchange) {
                int count = calls.incrementAndGet();
                var identity = count == 1 ? owner : next;
                var body = exchange.getRequestBody().readAllBytes();
                String auth = exchange.getRequestHeaders().getFirst("Authorization");
                assertThat(auth).startsWith("OwnerRead ").doesNotContain("ApiKey", "Bearer", "fixture", "issuer");
                assertThat(new String(body, StandardCharsets.UTF_8))
                        .doesNotContain("fixture", "issuer", "Authorization");
                var json = mapper.readTree(body);
                assertThat(json.path("worker_id").asText()).isEqualTo(identity.workerId());
                assertThat(json.path("incarnation_id").asText()).isEqualTo(identity.incarnationId().toString());
                assertThat(json.path("item_id").asText()).isEqualTo(item.toString());
                assertThat(json.path("offset").asLong()).isEqualTo(27);
                assertThat(json.path("source").asText()).isEqualTo("STDERR");
                if (count == 1) {
                    proofAtOwner.set(auth);
                    exchange.getResponseHeaders().set("X-HGSDLC-Worker-Route", "stale");
                    exchange.sendResponseHeaders(503, -1);
                } else {
                    assertThat(auth).isNotEqualTo(proofAtOwner.get());
                    byte[] data = mapper.writeValueAsBytes(
                            new NodeLogResult("tail", 32, false));
                    exchange.sendResponseHeaders(200, data.length);
                    exchange.getResponseBody().write(data);
                }
            }
        });
        worker.start();
        try {
            var endpoint = URI.create("http://127.0.0.1:" + worker.getAddress().getPort());
            when(queue.findOwner(run)).thenReturn(Optional.of(owner.workerId())).thenReturn(Optional.of(next.workerId()));
            when(registry.findRoutes()).thenReturn(List.of(new Route(owner, endpoint, State.READY)))
                    .thenReturn(List.of(new Route(next, endpoint, State.READY)));
            var http = new WorkerHttpClient(queue, new WorkerRouteDirectory(registry), mapper, proof);
            assertThat(http.readNodeLog(run, item, 27, NodeLogSource.STDERR, null).content()).isEqualTo("tail");
            verify(sessions, times(2)).authenticateOwnerRead(key.getId(), actor);
            verify(access, times(2)).requireRunViewSnapshot(run, user);
            when(sessions.authenticateOwnerRead(key.getId(), actor)).thenReturn(null);
            assertThatThrownBy(() -> http.readNodeLog(run, item, 27, NodeLogSource.STDERR, null))
                    .isInstanceOf(AccessDeniedException.class);
            authenticate(ApiKeyActor.system());
            assertThatThrownBy(() -> http.readNodeLog(run, item, 27, NodeLogSource.STDERR, null))
                    .isInstanceOf(AccessDeniedException.class);
            assertThat(calls.get()).isEqualTo(2);
        } finally {
            worker.stop(0);
        }
    }
}
