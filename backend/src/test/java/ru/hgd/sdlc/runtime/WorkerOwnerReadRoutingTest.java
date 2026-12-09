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
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunWorkspaceClient;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunWorkspaceController;
import ru.hgd.sdlc.adapters.rest.ApiResponseBodyAdvice;
import ru.hgd.sdlc.adapters.rest.GlobalExceptionHandler;
import ru.hgd.sdlc.adapters.rest.runtime.RuntimeController;
import ru.hgd.sdlc.adapters.rest.runtime.RuntimeRestMapper;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.result.RunCodeTreeResult;
import ru.hgd.sdlc.application.execution.result.RunRawFileResult;
import ru.hgd.sdlc.application.execution.result.ArtifactContentResult;
import ru.hgd.sdlc.application.execution.result.NodeLogResult;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.application.execution.service.RunCodeViewService;
import ru.hgd.sdlc.application.execution.service.RuntimeQueryService;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class WorkerOwnerReadRoutingTest {
    @Mock AuthorizationService authorization;
    @Mock RunCodeViewService localFiles;
    @InjectMocks RuntimeQueryService queries;

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void runtimeReadsWorkspaceAtTheAssignedWorkerAndRefreshesAStaleIncarnationWithoutRetry() throws Exception {
        var queue = mock(RunWorkerQueueRepository.class);
        var registry = mock(WorkerRegistryRepository.class);
        UUID runId = UUID.randomUUID();
        UUID attemptId = UUID.randomUUID();
        UUID artifactId = UUID.randomUUID();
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
                        body = new ArtifactContentResult(artifact, "worker report");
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
            var controller = new RuntimeController(null, queries, new RuntimeRestMapper(mapper), authorization,
                    mapper, null, null, null, null, null);
            ReflectionTestUtils.setField(queries, "ownerWorkspaceReader", new WorkerRunWorkspaceClient(queue, new WorkerRouteDirectory(registry), mapper));
            var mvc = MockMvcBuilders.standaloneSetup(controller)
                    .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                    .setControllerAdvice(new ApiResponseBodyAdvice(), new GlobalExceptionHandler()).build();
            var actor = mock(User.class);
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(actor, null, List.of()));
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
            mvc.perform(get("/api/runs/{runId}/file/raw", runId).param("path", "main/missing.png")
                            .header("Authorization", "Bearer client-test-token"))
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.error.code").value("not_found"));
            mvc.perform(get("/api/runs/{runId}/nodes/{attemptId}/log", runId, attemptId)
                            .param("offset", "47").param("source", "stderr").header("Authorization", "Bearer client-test-token"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.content").value("tail"))
                    .andExpect(jsonPath("$.data.offset").value(51)).andExpect(jsonPath("$.data.running").value(true));
            mvc.perform(get("/api/runs/{runId}/artifacts/{artifactVersionId}/content", runId, artifactId)
                            .header("Authorization", "Bearer client-test-token"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.content").value("worker report"))
                    .andExpect(jsonPath("$.data.artifact_version_id").value(artifactId.toString()));
            assertEquals(6, calls.get());
            verify(authorization, times(6)).requireRunView(runId, actor);
            verify(registry, times(2)).findRoutes();
            verifyNoInteractions(localFiles);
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
        when(session.canServeOwnedReads()).thenReturn(true);
        var registry = new StaticListableBeanFactory(Map.of("registration", session));
        var endpoint = new WorkerRunWorkspaceController(registry.getBeanProvider(WorkerRegistrationSession.class), queue, queries);
        var mvc = MockMvcBuilders.standaloneSetup(endpoint)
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
        when(localFiles.listTree(runId, "main/sources")).thenReturn(new RunCodeTreeResult(true, "main/sources", List.of()));
        mvc.perform(post(uri).contentType("application/json").content(request.formatted(current.incarnationId())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.path").value("main/sources"));
        when(authorization.requireRunView(runId, actor)).thenThrow(new AccessDeniedException("Access revoked"));
        mvc.perform(post(uri).contentType("application/json").content(request.formatted(current.incarnationId())))
                .andExpect(status().isForbidden());
        verify(localFiles, times(1)).listTree(runId, "main/sources");
    }
}
