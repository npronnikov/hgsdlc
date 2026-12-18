package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import ru.hgd.sdlc.adapters.http.ApiResponseBodyAdvice;
import ru.hgd.sdlc.adapters.internal.worker.WorkerHttpClient;
import ru.hgd.sdlc.adapters.http.GlobalExceptionHandler;
import ru.hgd.sdlc.adapters.rest.runtime.RunContinuationController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.port.in.ExecutionRunReadUseCase;
import ru.hgd.sdlc.application.execution.port.in.RunFailureSnapshotAvailability;
import ru.hgd.sdlc.application.execution.port.in.RunContinuationUseCase;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.application.execution.service.RuntimeViewMapper;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.RunLifecycleService;
import ru.hgd.sdlc.application.execution.service.RuntimeCommandService;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.net.InetSocketAddress;
import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class WorkerOwnerRetryRoutingTest {
    @ParameterizedTest
    @CsvSource({"retry, FAILED, FAILED, false", "retry, FAILED, QUEUED, true", "recover, CRASHED, QUEUED, true",
            "resume, CREATED, QUEUED, true", "resume, CREATED, STOPPING, false",
            "publish/retry, PUBLISH_FAILED, WAITING_PUBLISH, true", "publish/retry, PUBLISH_FAILED, CANCELLED, false"})
    void runtimeChecksTheDurableRunStateAfterItsOwnerLosesTheHttpReply(String action, RunStatus previous,
            RunStatus latest, boolean committed) throws Exception {
        UUID runId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        var stored = new AtomicReference<>(RunEntity.builder().id(runId).projectId(projectId)
                .resourceVersion(5).status(previous).build());
        var calls = new AtomicInteger();
        var mapper = new ObjectMapper();
        var identity = new Identity("worker-0", UUID.randomUUID());
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String workerAction = "publish/retry".equals(action) ? "retry-publish" : action;
        server.createContext("/internal/worker/runs/" + runId + "/" + workerAction, exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                var request = mapper.readTree(exchange.getRequestBody());
                assertEquals("POST", exchange.getRequestMethod());
                assertEquals("Bearer retry-test-token", exchange.getRequestHeaders().getFirst("Authorization"));
                assertEquals(identity.incarnationId().toString(), request.path("incarnation_id").asText());
                assertEquals(5L, request.path("expected_run_version").asLong());
                if (latest != previous) {
                    stored.set(RunEntity.builder().id(runId).projectId(projectId).resourceVersion(7).status(latest).build());
                }
            }
        });
        server.start();
        var authorization = mock(AuthorizationService.class);
        var actor = mock(User.class);
        var local = mock(RunLifecycleService.class);
        var commands = new RuntimeCommandService(local, null, null, null, null, null, null, authorization, null);
        var queue = mock(RunWorkerQueueRepository.class);
        var registry = mock(WorkerRegistryRepository.class);
        when(queue.findOwner(runId)).thenReturn(Optional.of(identity.workerId()));
        when(registry.findRoutes()).thenReturn(List.of(new Route(identity,
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()), State.READY)));
        ReflectionTestUtils.invokeMethod(commands, "setOwnerLifecycle", new WorkerHttpClient(queue, new WorkerRouteDirectory(registry), mapper));
        doCallRealMethod().when(authorization).requireRunOperateSnapshot(any(), any());
        when(authorization.requireRunOperate(runId, actor)).thenAnswer(invocation -> stored.get());
        when(authorization.resolveProjectTeamRef(projectId)).thenReturn(new AuthorizationService.ProjectTeamRef(null, null));
        try {
            RunContinuationUseCase continuationCommands = new RunContinuationUseCase() {
                @Override public RunView resumeRun(UUID runId, User user, String credential) {
                    return RuntimeViewMapper.run(commands.resumeRun(runId, user, credential));
                }
                @Override public RunView retryRunAndDispatch(UUID runId, User user, String credential) {
                    return RuntimeViewMapper.run(commands.retryRunAndDispatch(runId, user, credential));
                }
                @Override public RunView recoverCrashedRun(UUID runId, User user, String credential) {
                    return RuntimeViewMapper.run(commands.recoverCrashedRun(runId, user, credential));
                }
                @Override public RunView retryPublish(UUID runId, User user, String credential) {
                    return RuntimeViewMapper.run(commands.retryPublish(runId, user, credential));
                }
            };
            var continuation = new RunContinuationController(continuationCommands, mock(ExecutionRunReadUseCase.class),
                    mapper, authorization, mock(RunFailureSnapshotAvailability.class));
            var mvc = MockMvcBuilders.standaloneSetup(continuation)
                    .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                    .setControllerAdvice(new ApiResponseBodyAdvice(), new GlobalExceptionHandler()).build();
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(actor, null, List.of()));
            var response = mvc.perform(post("/api/runs/{runId}/" + action, runId).header("Authorization", "Bearer retry-test-token"));
            if (committed) {
                response.andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value(latest.name().toLowerCase(java.util.Locale.ROOT)));
            } else {
                response.andExpect(status().isServiceUnavailable())
                        .andExpect(jsonPath("$.error.code").value("run_worker_unavailable"));
            }
            assertEquals(1, calls.get());
            verifyNoInteractions(local);
        } finally {
            SecurityContextHolder.clearContext();
            server.stop(0);
        }
    }
}
