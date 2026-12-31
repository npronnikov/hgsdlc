package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import ru.hgd.sdlc.adapters.internal.worker.WorkerHttpClient;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunAccess;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunOwnerDataController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunLifecycleController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerGateContextController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunWorkspaceReadController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunWorkspaceWriteController;
import ru.hgd.sdlc.adapters.http.ApiResponseBodyAdvice;
import ru.hgd.sdlc.adapters.http.GlobalExceptionHandler;
import ru.hgd.sdlc.adapters.rest.runtime.RunOwnerDataController;
import ru.hgd.sdlc.adapters.rest.runtime.RunWorkspaceReadController;
import ru.hgd.sdlc.adapters.rest.runtime.RunWorkspaceWriteController;
import ru.hgd.sdlc.adapters.rest.runtime.TakeoverController;
import ru.hgd.sdlc.adapters.rest.runtime.GateReviewController;
import ru.hgd.sdlc.adapters.rest.runtime.GateReviewRestMapper;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.command.CreateGateReviewCommentCommand;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.result.TakeoverResult;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.LocalRunCodeReader;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerWorkspaceReader;
import ru.hgd.sdlc.application.execution.port.out.RunPrObservationReader;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerWorkspaceWriter;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.result.RunCodeTreeResult;
import ru.hgd.sdlc.application.execution.result.RunRawFileResult;
import ru.hgd.sdlc.application.execution.result.RunPrStateView;
import ru.hgd.sdlc.application.execution.result.ArtifactContentResult;
import ru.hgd.sdlc.application.execution.service.RuntimeViewMapper;
import ru.hgd.sdlc.application.execution.result.GateDiffResult;
import ru.hgd.sdlc.application.execution.result.NodeLogResult;
import ru.hgd.sdlc.application.execution.result.SaveRunFileResult;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.application.execution.service.GateArtifactSelection;
import ru.hgd.sdlc.application.execution.service.RunOwnerDataQueryService;
import ru.hgd.sdlc.application.execution.service.RunWorkspaceQueryService;
import ru.hgd.sdlc.application.execution.service.TakeoverReplyRecovery;
import ru.hgd.sdlc.application.execution.support.HumanApprovalContract;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.service.RunPrStateService;
import ru.hgd.sdlc.application.execution.service.RunCodeEditService;
import ru.hgd.sdlc.application.execution.service.RunFileEditService;
import ru.hgd.sdlc.application.execution.support.GateAssigneePolicy;
import ru.hgd.sdlc.application.execution.service.RoutedTakeover;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.WorkerRunControlService;
import ru.hgd.sdlc.application.execution.service.OwnedRunCrashRecovery;
import ru.hgd.sdlc.application.execution.service.OwnedRunManualRetry;
import ru.hgd.sdlc.application.execution.service.OwnedRunPublicationRetry;
import ru.hgd.sdlc.application.execution.service.GateReviewCommentService;
import ru.hgd.sdlc.application.execution.service.GateReviewQueryService;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.RunResumePolicy;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class WorkerOwnerReadRoutingTest {
    @Mock AuthorizationService authorization;
    @Mock LocalRunCodeReader localFiles;
    @Mock ExecutionRunRepository runs;
    @Mock RunPrStateService localPrStates;
    @Mock RunPrObservationReader observations;
    @Mock RunCodeEditService localEdits;
    @Mock GateAssigneePolicy assignees;
    @Mock ExecutionGateInstanceRepository gates;
    @Mock GateReviewCommentService gateComments;
    @Mock OwnedRunCrashRecovery crashRecovery;
    @InjectMocks GateReviewQueryService reviews;

    private RunOwnerDataQueryService ownerDataQueries(Optional<RunOwnerWorkspaceReader> client, String role) {
        return new RunOwnerDataQueryService(authorization, runs, gates, new HumanApprovalContract(new JsonPayloads(new ObjectMapper())),
                Optional.empty(), Optional.of(localPrStates), Optional.empty(), Optional.empty(), Optional.empty(),
                mock(GateArtifactSelection.class), client, observations, role);
    }

    private MockMvc ownerDataMvc(RunOwnerDataQueryService queries) {
        return MockMvcBuilders.standaloneSetup(new RunOwnerDataController(queries))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new ApiResponseBodyAdvice(), new GlobalExceptionHandler()).build();
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void reportsAnExplicitlyUnsupportedStreamBeforeCommittingAnyBytes() throws Exception {
        var runId = UUID.randomUUID();
        var actor = mock(User.class);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(actor, null, List.of()));
        var remote = mock(RunOwnerWorkspaceReader.class);
        var mvc = ownerDataMvc(ownerDataQueries(Optional.of(remote), "api"));
        mvc.perform(get("/api/runs/{runId}/nodes/{attemptId}/log", runId, UUID.randomUUID())
                        .param("stream", "true").header("Authorization", "Bearer client-test-token"))
                .andExpect(status().isNotImplemented())
                .andExpect(content().string(""));
        verify(authorization).requireRunView(runId, actor);
        verify(remote).tryStreamNodeLog(eq(runId), any(), eq(0L), any(), eq("Bearer client-test-token"), any());
        verifyNoMoreInteractions(remote);
    }

    @Test
    void refusesStreamingBeforeCallingTheWorkerAfterReadAccessIsRevoked() throws Exception {
        var runId = UUID.randomUUID();
        var actor = mock(User.class);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(actor, null, List.of()));
        var remote = mock(RunOwnerWorkspaceReader.class);
        var mvc = ownerDataMvc(ownerDataQueries(Optional.of(remote), "api"));
        when(authorization.requireRunView(runId, actor)).thenThrow(new AccessDeniedException("Run access revoked"));
        mvc.perform(get("/api/runs/{runId}/nodes/{attemptId}/log", runId, UUID.randomUUID())
                        .param("stream", "true").header("Authorization", "Bearer client-test-token"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(remote);
    }

    @Test
    void apiWithNoRemoteWorkspaceReaderReturnsUnavailableWithoutReadingLocalFiles() throws Exception {
        var runId = UUID.randomUUID();
        var actor = mock(User.class);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(actor, null, List.of()));
        lenient().when(localFiles.listTree(runId, "main")).thenReturn(new RunCodeTreeResult(true, "main", List.of()));
        var controller = new RunWorkspaceReadController(new RunWorkspaceQueryService(
                authorization, Optional.of(localFiles), Optional.empty(), "api"));
        var mvc = MockMvcBuilders.standaloneSetup(controller)
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new ApiResponseBodyAdvice(), new GlobalExceptionHandler()).build();

        mvc.perform(get("/api/runs/{runId}/tree", runId).param("path", "main"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("run_worker_unavailable"));
        verify(authorization).requireRunView(runId, actor);
        verifyNoInteractions(localFiles);
    }

    @Test
    void apiWithNoRemoteGateContextReturnsUnavailableWithoutReadingLocalDiff() {
        var gateId = UUID.randomUUID();
        var actor = mock(User.class);
        var selection = mock(CreateGateReviewCommentCommand.class);
        when(gateComments.requireContextRun(gateId, actor)).thenReturn(UUID.randomUUID());

        try (var context = new AnnotationConfigApplicationContext()) {
            TestPropertyValues.of("hgsdlc.application.role=api").applyTo(context);
            context.refresh();
            context.getAutowireCapableBeanFactory().autowireBean(reviews);

            assertThrows(RunWorkerUnavailableException.class,
                    () -> reviews.confirmCommentContext(gateId, selection, actor, "Bearer client-test-token"));
            verify(gateComments).requireContextRun(gateId, actor);
            verify(gateComments, never()).confirmContext(gateId, selection, actor);
        }
    }

    @Test
    void livePrStatesUseAssignedWorkerAndRecheckAccessBeforeLocalScmFetch() throws Exception {
        var queue = mock(RunWorkerQueueRepository.class);
        var registry = mock(WorkerRegistryRepository.class);
        var runId = UUID.randomUUID();
        var identity = new Identity("worker-0", UUID.randomUUID());
        var actor = mock(User.class);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(actor, null, List.of()));
        var localState = new RunPrStateView("main", "https://scm.example/pull/42", 42, false, false, null, false);
        var workerStates = List.of(new RunPrStateView("main", "https://scm.example/pull/42", 42, true, false, "merged-sha", false),
                new RunPrStateView("docs", "https://scm.example/pull/43", 43, null, null, null, true));
        var run = RunEntity.builder().id(runId).build();
        when(runs.findById(runId)).thenReturn(Optional.of(run));
        when(localPrStates.fetchPrStates(runId)).thenReturn(List.of(localState));
        var mapper = new ObjectMapper();
        var worker = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        worker.createContext("/internal/worker/runs/" + runId + "/pr-states", exchange -> {
            try (exchange) {
                assertEquals("POST", exchange.getRequestMethod());
                assertEquals("Bearer client-test-token", exchange.getRequestHeaders().getFirst("Authorization"));
                var body = mapper.readTree(exchange.getRequestBody());
                assertEquals(identity.workerId(), body.path("worker_id").asText());
                assertEquals(identity.incarnationId().toString(), body.path("incarnation_id").asText());
                byte[] response = mapper.writeValueAsBytes(workerStates);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        worker.start();
        var request = get("/api/runs/{runId}/pr-states", runId).header("Authorization", "Bearer client-test-token");
        var client = new WorkerHttpClient(queue, new WorkerRouteDirectory(registry), mapper);
        var mvc = ownerDataMvc(ownerDataQueries(Optional.of(client), "api"));
        try {
            var endpoint = URI.create("http://127.0.0.1:" + worker.getAddress().getPort());
            when(queue.findOwner(runId)).thenReturn(Optional.of(identity.workerId()));
            when(registry.findRoutes()).thenReturn(List.of(new Route(identity, endpoint, State.READY)));
            mvc.perform(request).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data[0].merged").value(true)).andExpect(jsonPath("$.data[0].merge_commit_sha").value("merged-sha"))
                    .andExpect(jsonPath("$.data[1].alias").value("docs")).andExpect(jsonPath("$.data[1].unavailable").value(true));
            verify(localPrStates, never()).fetchPrStates(runId);
        } finally {
            worker.stop(0);
        }
        mvc.perform(request).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("run_worker_unavailable"));
        ownerDataMvc(ownerDataQueries(Optional.empty(), "standalone")).perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.data[0].merged").value(false));

        var session = mock(WorkerRegistrationSession.class);
        when(session.identity()).thenReturn(identity);
        when(session.canAccessOwnedWorkspace()).thenReturn(true);
        var fence = new RunWork(runId, identity.workerId(), identity.incarnationId(), 1L, "prepare", null);
        when(queue.findOwnedRun(identity, runId)).thenReturn(Optional.of(new RunWorkerQueueRepository.OwnedRun(fence, RunStatus.AWAITING_MERGE)));
        var beans = new StaticListableBeanFactory(Map.of("registration", session));
        var access = new WorkerRunAccess(beans.getBeanProvider(WorkerRegistrationSession.class), queue, gates);
        var workerController = new WorkerRunOwnerDataController(access, ownerDataQueries(Optional.empty(), "worker"));
        var workerMvc = MockMvcBuilders.standaloneSetup(workerController)
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        when(authorization.requireRunView(runId, actor)).thenThrow(new AccessDeniedException("Run access revoked"))
                .thenReturn(run);
        String requestBody = """
                {"worker_id":"worker-0","incarnation_id":"%s"}
                """.formatted(identity.incarnationId());
        var workerRequest = post("/internal/worker/runs/{runId}/pr-states", runId)
                .contentType("application/json").content(requestBody);
        workerMvc.perform(workerRequest).andExpect(status().isForbidden());
        verify(localPrStates, times(1)).fetchPrStates(runId);
        workerMvc.perform(workerRequest).andExpect(status().isOk()).andExpect(jsonPath("$[0].merged").value(false));
        verify(localPrStates, times(2)).fetchPrStates(runId);
    }

    @Test
    void storedPrObservationRemainsReadableWithoutTheOwnerAndRequiresCurrentAccess() throws Exception {
        UUID runId = UUID.randomUUID();
        var actor = mock(User.class);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(actor, null, List.of()));
        var owner = mock(RunOwnerWorkspaceReader.class);
        var observed = new RunPrStateView("main", "https://scm.example/pull/42", 42, true, false, "merge-sha", false);
        when(observations.find(runId)).thenReturn(Optional.of(List.of(observed))).thenReturn(Optional.of(List.of()));
        var mvc = ownerDataMvc(ownerDataQueries(Optional.of(owner), "api"));
        var request = get("/api/runs/{runId}/pr-states", runId).header("Authorization", "Bearer client-test-token");
        mvc.perform(request).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].merged").value(true)).andExpect(jsonPath("$.data[0].merge_commit_sha").value("merge-sha"));
        mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        when(authorization.requireRunView(runId, actor)).thenThrow(new AccessDeniedException("Run access revoked"));
        mvc.perform(request).andExpect(status().isForbidden());
        verify(observations, times(2)).find(runId);
        verifyNoInteractions(owner, localPrStates);
    }

    @Test
    void runtimeReadsWorkspaceAtTheAssignedWorkerAndRefreshesAStaleIncarnationWithoutRetry() throws Exception {
        var queue = mock(RunWorkerQueueRepository.class);
        var registry = mock(WorkerRegistryRepository.class);
        UUID runId = UUID.randomUUID();
        UUID attemptId = UUID.randomUUID();
        UUID artifactId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        var current = new Identity("worker-0", UUID.randomUUID());
        var replacement = new Identity(current.workerId(), UUID.randomUUID());
        var calls = new AtomicInteger();
        var mapper = new ObjectMapper();
        var worker = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        byte[] image = {0, 10, (byte) 255};
        worker.createContext("/internal/worker/runs/" + runId, exchange -> {
            try (exchange) {
                int call = calls.incrementAndGet();
                var request = mapper.readTree(exchange.getRequestBody());
                var identity = call == 1 ? current : replacement;
                assertEquals("POST", exchange.getRequestMethod());
                assertEquals("Bearer client-test-token", exchange.getRequestHeaders().getFirst("Authorization"));
                assertEquals(identity.workerId(), request.path("worker_id").asText());
                assertEquals(identity.incarnationId().toString(), request.path("incarnation_id").asText());
                String path = request.path("path").asText();
                String operation = exchange.getRequestURI().getPath().substring(exchange.getRequestURI().getPath().lastIndexOf('/') + 1);
                if (call == 1) {
                    exchange.getResponseHeaders().set("X-HGSDLC-Worker-Route", "stale");
                    exchange.sendResponseHeaders(503, -1);
                } else if ("tree".equals(operation)) {
                    assertEquals("main/sources", path);
                    byte[] response = """
                            {"workspaceReady":true,"path":"main/sources","nodes":[]}
                            """.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, response.length);
                    exchange.getResponseBody().write(response);
                } else if ("file-raw".equals(operation)) {
                    boolean found = "main/icon.png".equals(path);
                    byte[] response = found
                            ? mapper.writeValueAsBytes(new RunRawFileResult(runId, path, image, "image/png", image.length, false))
                            : "{\"error\":{\"code\":\"not_found\",\"message\":\"File not found\"}}".getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(found ? 200 : 404, response.length);
                    exchange.getResponseBody().write(response);
                } else if ("save-file".equals(operation)) {
                    assertEquals("main/sources/order.txt", path);
                    assertEquals("replacement", request.path("content").asText());
                    boolean currentBase = "previous-hash".equals(request.path("base_hash").asText());
                    byte[] response = currentBase ? mapper.writeValueAsBytes(new SaveRunFileResult("updated-hash"))
                            : "{\"error\":{\"code\":\"conflict\",\"message\":\"stale: file changed on disk\"}}"
                                    .getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(currentBase ? 200 : 409, response.length);
                    exchange.getResponseBody().write(response);
                } else if ("gate-diff".equals(operation)) {
                    assertEquals(gateId.toString(), request.path("item_id").asText());
                    assertEquals("main/review.txt", path);
                    assertEquals("shown-head", request.path("review_head_sha").asText());
                    var diff = new GateDiffResult(gateId, runId, path, "patch from owner", "base", "updated");
                    byte[] response = mapper.writeValueAsBytes(diff);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, response.length);
                    exchange.getResponseBody().write(response);
                } else if ("confirm-gate-context".equals(operation)) {
                    assertEquals(gateId.toString(), request.path("gate_id").asText());
                    var selection = request.path("selection");
                    if (selection.has("visualContext")) {
                        assertEquals("index.html", selection.path("filePath").asText());
                        assertEquals("heading", selection.path("visualContext").path("element_id").asText());
                        assertEquals("a".repeat(64), selection.path("visualContext").path("file_sha256").asText());
                        assertTrue(selection.path("range").isNull());
                    } else {
                        assertEquals("review", selection.path("selectedText").asText());
                    }
                    byte[] response = "{\"context_signature\":\"confirmed-on-worker\"}".getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, response.length);
                    exchange.getResponseBody().write(response);
                } else if ("node-log-stream".equals(operation)) {
                    assertEquals(attemptId.toString(), request.path("item_id").asText());
                    assertEquals(47L, request.path("offset").asLong());
                    assertEquals("STDERR", request.path("source").asText());
                    exchange.getResponseHeaders().set("Content-Type", "application/x-ndjson");
                    exchange.sendResponseHeaders(200, 0);
                    var output = exchange.getResponseBody();
                    output.write("""
                            {"type":"data","content":"tail","offset":51,"running":false}
                            """.getBytes(StandardCharsets.UTF_8));
                    output.flush();
                    output.write("""
                            {"type":"end","content":"","offset":51,"running":false}
                            """.getBytes(StandardCharsets.UTF_8));
                } else {
                    Object body;
                    if ("node-log".equals(operation)) {
                        assertEquals(attemptId.toString(), request.path("item_id").asText());
                        assertEquals(47L, request.path("offset").asLong());
                        assertEquals("STDERR", request.path("source").asText());
                        body = new NodeLogResult("tail", 51, true);
                    } else {
                        assertEquals("artifact", operation);
                        assertEquals(artifactId.toString(), request.path("item_id").asText());
                        var artifact = ArtifactVersionEntity.builder().id(artifactId).runId(runId)
                                .artifactKey("report").path("/worker/workspace/report.txt").build();
                        body = new ArtifactContentResult(RuntimeViewMapper.artifact(artifact), "worker report");
                    }
                    byte[] response = mapper.writeValueAsBytes(body);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, response.length);
                    exchange.getResponseBody().write(response);
                }
            }
        });
        worker.start();
        try {
            var endpoint = URI.create("http://127.0.0.1:" + worker.getAddress().getPort());
            when(queue.findOwner(runId)).thenReturn(Optional.of(current.workerId()));
            when(registry.findRoutes()).thenReturn(List.of(new Route(current, endpoint, State.READY)))
                    .thenReturn(List.of(new Route(replacement, endpoint, State.DRAINING)));
            var client = new WorkerHttpClient(queue, new WorkerRouteDirectory(registry), mapper);
            ReflectionTestUtils.setField(reviews, "ownerGateContext", client);
            var workspaceReadController = new RunWorkspaceReadController(new RunWorkspaceQueryService(
                    authorization, Optional.of(localFiles), Optional.of(client), "api"));
            var workspaceWriteController = new RunWorkspaceWriteController(new RunFileEditService(
                    authorization, gates, assignees, Optional.of(localEdits), Optional.of(client), "api"));
            var ownerDataController = new RunOwnerDataController(ownerDataQueries(Optional.of(client), "api"));
            var mvc = MockMvcBuilders.standaloneSetup(workspaceReadController, workspaceWriteController,
                            ownerDataController,
                            new GateReviewController(reviews, new GateReviewRestMapper(mapper)))
                    .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                    .setControllerAdvice(new ApiResponseBodyAdvice(), new GlobalExceptionHandler()).build();
            var actor = mock(User.class);
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(actor, null, List.of()));
            when(authorization.requireGateRespond(gateId, actor)).thenReturn(GateInstanceEntity.builder().id(gateId).runId(runId).build());
            when(gateComments.requireContextRun(gateId, actor)).thenReturn(runId);
            var request = get("/api/runs/{runId}/tree", runId).param("path", "main/sources")
                    .header("Authorization", "Bearer client-test-token");

            mvc.perform(request).andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.error.code").value("run_worker_unavailable"));
            assertEquals(1, calls.get());
            mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.data.workspace_ready").value(true))
                    .andExpect(jsonPath("$.data.path").value("main/sources"));
            assertEquals(2, calls.get());
            mvc.perform(get("/api/runs/{runId}/file/raw", runId).param("path", "main/icon.png")
                            .header("Authorization", "Bearer client-test-token"))
                    .andExpect(status().isOk()).andExpect(content().contentType("image/png")).andExpect(content().bytes(image));
            verify(registry, times(2)).findRoutes();
            mvc.perform(get("/api/runs/{runId}/file/raw", runId).param("path", "main/missing.png")
                            .header("Authorization", "Bearer client-test-token"))
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.error.code").value("not_found"));
            mvc.perform(get("/api/runs/{runId}/nodes/{attemptId}/log", runId, attemptId)
                            .param("offset", "47").param("source", "stderr").header("Authorization", "Bearer client-test-token"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.content").value("tail"))
                    .andExpect(jsonPath("$.data.offset").value(51)).andExpect(jsonPath("$.data.running").value(true));
            var stream = mvc.perform(get("/api/runs/{runId}/nodes/{attemptId}/log", runId, attemptId)
                            .param("offset", "47").param("source", "stderr").param("stream", "true")
                            .header("Authorization", "Bearer client-test-token"))
                    .andExpect(status().isOk()).andExpect(content().contentType("application/x-ndjson"))
                    .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
            assertEquals("""
                    {"type":"data","content":"tail","offset":51,"running":false}
                    {"type":"end","content":"","offset":51,"running":false}
                    """, stream);
            mvc.perform(get("/api/runs/{runId}/artifacts/{artifactVersionId}/content", runId, artifactId)
                            .header("Authorization", "Bearer client-test-token"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.content").value("worker report"))
                    .andExpect(jsonPath("$.data.artifact_version_id").value(artifactId.toString()));
            String edit = "{\"content\":\"replacement\",\"base_hash\":\"%s\"}";
            mvc.perform(put("/api/runs/{runId}/file", runId).param("path", "main/sources/order.txt")
                            .header("Authorization", "Bearer client-test-token").contentType("application/json")
                            .content(edit.formatted("previous-hash")))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.hash").value("updated-hash"));
            mvc.perform(put("/api/runs/{runId}/file", runId).param("path", "main/sources/order.txt")
                            .header("Authorization", "Bearer client-test-token").contentType("application/json")
                            .content(edit.formatted("stale-hash")))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.error.message").value("stale: file changed on disk"));
            mvc.perform(get("/api/gates/{gateId}/diff", gateId).param("path", "main/review.txt")
                            .param("review_head_sha", "shown-head").header("Authorization", "Bearer client-test-token"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.patch").value("patch from owner"));
            mvc.perform(post("/api/runtime/gates/{gateId}/review-comments/context", gateId)
                            .header("Authorization", "Bearer client-test-token").contentType("application/json").content("""
                            {"repository_alias":"main","file_path":"review.txt","diff_side":"HEAD",
                             "base_sha":"base","head_sha":"head","selected_text":"review",
                             "range":{"start_line":1,"start_column":1,"end_line":1,"end_column":7}}
                            """))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.context_signature").value("confirmed-on-worker"));
            mvc.perform(post("/api/runtime/gates/{gateId}/review-comments/context", gateId)
                            .header("Authorization", "Bearer client-test-token").contentType("application/json").content("""
                            {"repository_alias":"main","file_path":"index.html","diff_side":"HEAD",
                             "base_sha":"base","head_sha":"head","visual_context":{"file_sha256":"%s","element_id":"heading",
                             "point":{"x":0.5,"y":0.5},"viewport":{"width":1440,"height":900},"quote":"Review"}}
                            """.formatted("a".repeat(64))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.context_signature").value("confirmed-on-worker"));
            assertEquals(12, calls.get());
            verify(authorization, times(7)).requireRunView(runId, actor);
            verify(authorization, times(2)).requireRunOperate(runId, actor);
            verify(registry, times(3)).findRoutes();
            verify(gateComments, never()).confirmContext(eq(gateId), any(), eq(actor));
            verifyNoInteractions(localFiles, localEdits);
        } finally {
            worker.stop(0);
        }
    }

    @Test
    void workerChecksLocalIncarnationAssignmentAndCurrentUserAccessBeforeReadingItsFiles() throws Exception {
        var queue = mock(RunWorkerQueueRepository.class);
        var session = mock(WorkerRegistrationSession.class);
        var current = new Identity("worker-0", UUID.randomUUID());
        when(session.identity()).thenReturn(current);
        when(session.canAccessOwnedWorkspace()).thenReturn(true);
        var writers = new RunActivityRegistry();
        var dispatcher = mock(OwnedRunDispatcher.class);
        var registry = new StaticListableBeanFactory(Map.of("registration", session, "writers", writers, "dispatcher", dispatcher));
        var access = new WorkerRunAccess(registry.getBeanProvider(WorkerRegistrationSession.class), queue, gates);
        var endpoint = new WorkerGateContextController(access, gateComments);
        var lifecycleEndpoint = new WorkerRunLifecycleController(access, new WorkerRunControlService(new RunResumePolicy(authorization),
                registry.getBeanProvider(RunActivityRegistry.class),
                registry.getBeanProvider(OwnedRunDispatcher.class), crashRecovery, mock(OwnedRunManualRetry.class),
                mock(OwnedRunPublicationRetry.class)));
        var workspaceReadController = new WorkerRunWorkspaceReadController(access, new RunWorkspaceQueryService(
                authorization, Optional.of(localFiles), Optional.empty(), "worker"));
        var ownerDataController = new WorkerRunOwnerDataController(access, ownerDataQueries(Optional.empty(), "worker"));
        var mvc = MockMvcBuilders.standaloneSetup(endpoint, lifecycleEndpoint, workspaceReadController, ownerDataController)
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        UUID runId = UUID.randomUUID();
        String uri = "/internal/worker/runs/" + runId + "/tree";
        var actor = mock(User.class);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(actor, null, List.of()));
        String request = """
                {"worker_id":"worker-0","incarnation_id":"%s","path":"main/sources"}
                """;

        mvc.perform(post(uri).contentType("application/json").content(request.formatted(UUID.randomUUID())))
                .andExpect(status().isServiceUnavailable()).andExpect(header().string("X-HGSDLC-Worker-Route", "stale"));
        verifyNoInteractions(queue, localFiles);
        mvc.perform(post(uri).contentType("application/json").content(request.formatted(current.incarnationId())))
                .andExpect(status().isServiceUnavailable()).andExpect(header().string("X-HGSDLC-Worker-Route", "stale"));
        verifyNoInteractions(localFiles);

        var fence = new RunWork(runId, current.workerId(), current.incarnationId(), 1L, "prepare", null);
        when(queue.findOwnedRun(current, runId)).thenReturn(Optional.of(new RunWorkerQueueRepository.OwnedRun(fence, RunStatus.QUEUED)));
        UUID foreignGate = UUID.randomUUID();
        when(gates.findRunIdByGateId(foreignGate)).thenReturn(Optional.of(UUID.randomUUID()));
        mvc.perform(post("/internal/worker/runs/{runId}/gate-diff", runId).contentType("application/json").content("""
                        {"worker_id":"worker-0","incarnation_id":"%s","item_id":"%s","path":"main/sources/secret.txt"}
                        """.formatted(current.incarnationId(), foreignGate)))
                .andExpect(status().isNotFound());
        verifyNoInteractions(localFiles, authorization);
        when(localFiles.listTree(runId, "main/sources")).thenReturn(new RunCodeTreeResult(true, "main/sources", List.of()));
        mvc.perform(post(uri).contentType("application/json").content(request.formatted(current.incarnationId())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.path").value("main/sources"));
        UUID ownedGate = UUID.randomUUID();
        when(gates.findRunIdByGateId(ownedGate)).thenReturn(Optional.of(runId));
        when(authorization.requireGateRespond(ownedGate, actor)).thenThrow(new AccessDeniedException("Gate access revoked"));
        mvc.perform(post("/internal/worker/runs/{runId}/gate-diff", runId).contentType("application/json").content("""
                        {"worker_id":"worker-0","incarnation_id":"%s","item_id":"%s","path":"main/sources/secret.txt"}
                        """.formatted(current.incarnationId(), ownedGate)))
                .andExpect(status().isForbidden());

        when(gateComments.confirmContext(eq(ownedGate), any(), eq(actor))).thenReturn("worker-proof");
        String context = """
                {"worker_id":"worker-0","incarnation_id":"%s","gate_id":"%s",
                 "selection":{"selectedText":"review"}}
                """;
        mvc.perform(post("/internal/worker/runs/{runId}/confirm-gate-context", runId)
                        .contentType("application/json").content(context.formatted(current.incarnationId(), ownedGate)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.context_signature").value("worker-proof"));
        mvc.perform(post("/internal/worker/runs/{runId}/confirm-gate-context", runId)
                        .contentType("application/json").content(context.formatted(current.incarnationId(), foreignGate)))
                .andExpect(status().isNotFound());
        when(authorization.requireRunView(runId, actor)).thenThrow(new AccessDeniedException("Access revoked"));
        mvc.perform(post(uri).contentType("application/json").content(request.formatted(current.incarnationId())))
                .andExpect(status().isForbidden());
        verify(localFiles, times(1)).listTree(runId, "main/sources");

        when(queue.findOwnedRun(current, runId)).thenReturn(Optional.of(new RunWorkerQueueRepository.OwnedRun(fence, RunStatus.CRASHED)));
        String recovery = """
                {"worker_id":"worker-0","incarnation_id":"%s","expected_run_version":%d}
                """;
        mvc.perform(post("/internal/worker/runs/{runId}/recover", runId)
                        .contentType("application/json").content(recovery.formatted(current.incarnationId(), 0)))
                .andExpect(status().isConflict());
        verifyNoInteractions(crashRecovery);
        when(crashRecovery.recover(fence, actor, writers)).thenReturn(true);
        mvc.perform(post("/internal/worker/runs/{runId}/recover", runId)
                        .contentType("application/json").content(recovery.formatted(current.incarnationId(), 1)))
                .andExpect(status().isNoContent());
        when(queue.findOwnedRun(current, runId)).thenReturn(Optional.of(new RunWorkerQueueRepository.OwnedRun(fence, RunStatus.CREATED)));
        when(authorization.requireRunOperate(runId, actor)).thenReturn(RunEntity.builder().id(runId).resourceVersion(1L).build());
        when(dispatcher.wake(current, runId)).thenReturn(true);
        mvc.perform(post("/internal/worker/runs/{runId}/resume", runId)
                        .contentType("application/json").content(recovery.formatted(current.incarnationId(), 1)))
                .andExpect(status().isNoContent());
        verify(authorization).requireRunOperate(runId, actor);
        verify(dispatcher).wake(current, runId);
    }

    @Test
    void takeoverUsesTheOwnersWorkspaceAndDoesNotRunAtTheApiWhenTheOwnerIsOffline() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        var owner = new Identity("worker-0", UUID.randomUUID());
        var actor = mock(User.class);
        var queue = mock(RunWorkerQueueRepository.class);
        var registry = mock(WorkerRegistryRepository.class);
        var mapper = new ObjectMapper();
        var gate = GateInstanceEntity.builder().id(gateId).runId(runId).status(GateStatus.TAKEOVER_IN_PROGRESS).resourceVersion(4).build();
        var calls = new AtomicInteger();
        var worker = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        worker.createContext("/internal/worker/runs/" + runId + "/takeover-start", exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                var body = mapper.readTree(exchange.getRequestBody());
                assertEquals("Bearer takeover-token", exchange.getRequestHeaders().getFirst("Authorization"));
                assertEquals(owner.incarnationId().toString(), body.path("incarnation_id").asText());
                assertEquals(gateId.toString(), body.path("gate_id").asText());
                assertEquals(3L, body.path("command").path("expectedGateVersion").asLong());
                UUID.fromString(body.path("command").path("ownerRequestId").asText());
                byte[] result = mapper.writeValueAsBytes(new TakeoverResult(
                        gateId, gate.getStatus(), gate.getResourceVersion(), RunStatus.HUMAN_TAKEOVER));
                exchange.sendResponseHeaders(200, result.length);
                exchange.getResponseBody().write(result);
            }
        });
        worker.start();
        when(queue.findOwner(runId)).thenReturn(Optional.of(owner.workerId()));
        when(registry.findRoutes()).thenReturn(List.of(new Route(owner,
                URI.create("http://127.0.0.1:" + worker.getAddress().getPort()), State.READY)));
        when(authorization.requireGateRespond(gateId, actor)).thenReturn(gate);
        var commands = new RoutedTakeover(authorization,
                new WorkerHttpClient(queue, new WorkerRouteDirectory(registry), mapper),
                new TakeoverReplyRecovery(authorization, new JsonPayloads(mapper)));
        var controller = new TakeoverController(commands);
        var mvc = MockMvcBuilders.standaloneSetup(controller)
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new ApiResponseBodyAdvice(), new GlobalExceptionHandler()).build();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(actor, null, List.of()));
        var request = post("/api/gates/{gateId}/takeover/start", gateId).header("Authorization", "Bearer takeover-token")
                .contentType("application/json").content("""
                        {"expected_gate_version":3,"takeover_mode":"local"}
                        """);
        try {
            mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.data.next_run_status").value("human_takeover"));
            assertEquals(1, calls.get());
        } finally {
            worker.stop(0);
        }
        mvc.perform(request).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("run_worker_unavailable"));
        verifyNoInteractions(localFiles, localEdits);
    }

    @Test
    void apiWithNoRemoteWorkspaceWriterReturnsUnavailableWithoutWritingLocalFiles() {
        var edits = new RunFileEditService(authorization, gates, assignees,
                Optional.of(localEdits), Optional.empty(), "api");
        var actor = mock(User.class);
        var runId = UUID.randomUUID();

        assertThrows(RunWorkerUnavailableException.class,
                () -> edits.saveRunFile(runId, "file.txt", "update", "old", actor, "Bearer token"));

        verify(authorization).requireRunOperate(runId, actor);
        verifyNoInteractions(localEdits);
    }

    @Test
    void apiChecksApprovalAssigneeBeforeContactingWorker() {
        var owner = mock(RunOwnerWorkspaceWriter.class);
        var edits = new RunFileEditService(authorization, gates, assignees,
                Optional.of(localEdits), Optional.of(owner), "api");
        var actor = mock(User.class);
        var runId = UUID.randomUUID();
        var gate = GateInstanceEntity.builder().runId(runId).gateKind(GateKind.HUMAN_APPROVAL).build();
        when(gates.findFirstByRunIdAndStatusInOrderByOpenedAtDesc(runId, List.of(
                GateStatus.AWAITING_ASSIGNEE_DECISION,
                GateStatus.REVIEW_IN_PROGRESS,
                GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION,
                GateStatus.TAKEOVER_IN_PROGRESS))).thenReturn(Optional.of(gate));
        doThrow(new ForbiddenException("Actor role is not allowed as gate assignee"))
                .when(assignees).requireAssignee(gate, actor);

        assertThrows(ForbiddenException.class,
                () -> edits.saveRunFile(runId, "file.txt", "update", "old", actor, "Bearer token"));

        var calls = inOrder(authorization, assignees);
        calls.verify(authorization).requireRunOperate(runId, actor);
        calls.verify(assignees).requireAssignee(gate, actor);
        verifyNoInteractions(owner, localEdits);
    }

    @Test
    void workerFileEditHoldsAWriterPermitUntilTheLocalWriteExits() throws Exception {
        var queue = mock(RunWorkerQueueRepository.class);
        var session = mock(WorkerRegistrationSession.class);
        var writers = new RunActivityRegistry();
        UUID runId = UUID.randomUUID();
        var owner = new Identity("worker-0", UUID.randomUUID());
        when(session.identity()).thenReturn(owner);
        when(session.canAccessOwnedWorkspace()).thenReturn(true);
        var fence = new RunWork(runId, owner.workerId(), owner.incarnationId(), 1L, "prepare", null);
        when(queue.findOwnedRun(owner, runId)).thenReturn(Optional.of(new RunWorkerQueueRepository.OwnedRun(fence, RunStatus.WAITING_GATE)));
        var registry = new StaticListableBeanFactory(Map.of("registration", session, "writers", writers));
        var access = new WorkerRunAccess(registry.getBeanProvider(WorkerRegistrationSession.class), queue, gates);
        var edits = new RunFileEditService(authorization, gates, assignees, Optional.of(localEdits), Optional.empty(), "worker");
        var endpoint = new WorkerRunWorkspaceWriteController(access, edits,
                registry.getBeanProvider(RunActivityRegistry.class));
        var mvc = MockMvcBuilders.standaloneSetup(endpoint)
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        String uri = "/internal/worker/runs/" + runId + "/save-file";
        String edit = """
                {"worker_id":"worker-0","incarnation_id":"%s","path":"main/order.txt","content":"update","base_hash":"old"}
                """.formatted(owner.incarnationId());
        var actor = mock(User.class);
        var writing = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(localEdits.saveFile(runId, "main/order.txt", "update", "old")).thenAnswer(invocation -> {
            writing.countDown();
            try {
                assertTrue(release.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException stopped) {
                interrupted.countDown();
                assertTrue(release.await(5, TimeUnit.SECONDS));
            }
            return new SaveRunFileResult("updated");
        });
        try (var executor = Executors.newSingleThreadExecutor()) {
            var admitted = executor.submit(() -> {
                SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(actor, null, List.of()));
                try {
                    return mvc.perform(post(uri).contentType("application/json").content(edit)).andReturn().getResponse().getStatus();
                } finally {
                    SecurityContextHolder.clearContext();
                }
            });
            try {
                assertTrue(writing.await(5, TimeUnit.SECONDS));
                var stop = writers.requestStop(runId);
                assertTrue(interrupted.await(5, TimeUnit.SECONDS));
                assertFalse(stop.awaitWriters(Duration.ZERO));
                release.countDown();
                assertEquals(200, admitted.get(5, TimeUnit.SECONDS));
                assertTrue(stop.awaitWriters(Duration.ZERO));
            } finally {
                release.countDown();
            }
        }
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(actor, null, List.of()));
        mvc.perform(post(uri).contentType("application/json").content(edit)).andExpect(status().isConflict());
        verify(localEdits).saveFile(runId, "main/order.txt", "update", "old");
    }
}
