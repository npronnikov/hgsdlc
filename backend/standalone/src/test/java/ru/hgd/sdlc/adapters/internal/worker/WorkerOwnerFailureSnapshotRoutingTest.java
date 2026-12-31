package ru.hgd.sdlc.adapters.internal.worker;

import ru.hgd.sdlc.application.execution.service.RuntimeViewMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import ru.hgd.sdlc.adapters.http.ApiResponseBodyAdvice;
import ru.hgd.sdlc.adapters.http.GlobalExceptionHandler;
import ru.hgd.sdlc.adapters.rest.runtime.FailureSnapshotController;
import ru.hgd.sdlc.adapters.rest.runtime.RuntimeController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.FailureSnapshotRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.result.CaptureFailureSnapshotOutcome;
import ru.hgd.sdlc.application.execution.result.FailureSnapshotResult;
import ru.hgd.sdlc.application.execution.service.FailureSnapshotService;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.port.in.ExecutionRunReadUseCase;
import ru.hgd.sdlc.application.execution.service.RoutedRunFailureSnapshotAvailability;
import ru.hgd.sdlc.application.execution.service.RoutedFailureSnapshots;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.FailureSnapshotOperationEntity;
import ru.hgd.sdlc.domain.execution.FailureSnapshotStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class WorkerOwnerFailureSnapshotRoutingTest {
    private static final String AUTHORIZATION = "Bearer snapshot-test-token";
    private static final String PUBLIC_RUN = "/api/runs/{runId}";
    private static final String PUBLIC_SNAPSHOT = PUBLIC_RUN + "/failure-snapshots";

    @Test
    void liveSnapshotOperationsUseTheAssignedWorkerAndKeepDbHistoryAvailable() throws Exception {
        var mapper = new ObjectMapper();
        UUID runId = UUID.randomUUID();
        var run = RunEntity.builder().id(runId).projectId(UUID.randomUUID()).status(RunStatus.FAILED)
                .publishMode(RunPublishMode.BRANCH).build();
        var identity = new Identity("worker-0", UUID.randomUUID());
        var owner = new OwnedRun(new RunWork(runId, identity.workerId(), identity.incarnationId(), 1, null, null), RunStatus.FAILED);
        var requestKey = UUID.randomUUID().toString();
        var operationId = UUID.randomUUID();
        var outcome = new FailureSnapshotResult(operationId, "failure/" + runId, FailureSnapshotStatus.PARTIAL, List.of());
        var operation = FailureSnapshotOperationEntity.builder().id(operationId).runId(runId).requestKey(requestKey)
                .branchName(outcome.branch()).status(outcome.status()).repositoryStatesJson("{}").build();
        var queue = mock(RunWorkerQueueRepository.class);
        when(queue.findOwner(runId)).thenReturn(Optional.of(identity.workerId()));
        when(queue.findOwnedRun(identity, runId)).thenReturn(Optional.of(owner));
        var registry = mock(WorkerRegistryRepository.class);
        var session = mock(WorkerRegistrationSession.class);
        when(session.identity()).thenReturn(identity);
        when(session.canAccessOwnedWorkspace()).thenReturn(true);
        var workers = new StaticListableBeanFactory(Map.of("registration", session, "activities", new RunActivityRegistry()));
        var access = new WorkerRunAccess(workers.getBeanProvider(WorkerRegistrationSession.class), queue,
                mock(ExecutionGateInstanceRepository.class));
        var workerAuthorization = mock(AuthorizationService.class);
        doCallRealMethod().when(workerAuthorization).requireRunOperateSnapshot(any(), any());
        doCallRealMethod().when(workerAuthorization).requireRunViewSnapshot(any(), any());
        var workerSnapshots = mock(FailureSnapshotService.class);
        when(workerSnapshots.availabilityOwned(runId)).thenReturn(true);
        when(workerSnapshots.captureOwned(owner, requestKey, null, "operator")).thenReturn(CaptureFailureSnapshotOutcome.processed(outcome));
        when(workerSnapshots.retryPushOwned(owner, operationId, "operator")).thenReturn(outcome);
        var worker = mvc(new WorkerFailureSnapshotController(access, workerAuthorization, workerSnapshots,
                workers.getBeanProvider(RunActivityRegistry.class)));
        var offline = new AtomicBoolean();
        var actor = mock(User.class);
        when(actor.getUsername()).thenReturn("operator");
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/worker/runs/", exchange -> {
            try (exchange) {
                if (offline.get()) {
                    exchange.sendResponseHeaders(503, -1);
                    return;
                }
                if (AUTHORIZATION.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(actor, null, List.of()));
                }
                var request = post(exchange.getRequestURI()).contentType(exchange.getRequestHeaders().getFirst("Content-Type"))
                        .content(exchange.getRequestBody().readAllBytes());
                var key = exchange.getRequestHeaders().getFirst("Idempotency-Key");
                if (key != null) {
                    request.header("Idempotency-Key", key);
                }
                var response = worker.perform(request).andReturn().getResponse();
                byte[] bytes = response.getContentAsByteArray();
                exchange.sendResponseHeaders(response.getStatus(), bytes.length == 0 ? -1 : bytes.length);
                exchange.getResponseBody().write(bytes);
            } catch (Exception failure) {
                throw new IOException("Worker test request failed", failure);
            } finally {
                SecurityContextHolder.clearContext();
            }
        });
        server.start();
        try {
            var endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            when(registry.findRoutes()).thenReturn(List.of(new Route(identity, endpoint, State.READY)));
            var runs = mock(ExecutionRunRepository.class);
            when(runs.findById(runId)).thenReturn(Optional.of(run));
            var operations = mock(FailureSnapshotRepository.class);
            when(operations.findByRunIdAndRequestKey(runId, requestKey)).thenReturn(Optional.of(operation));
            when(operations.findByIdAndRunId(operationId, runId)).thenReturn(Optional.of(operation));
            var snapshotClient = new WorkerFailureSnapshotClient(
                    new WorkerHttpClient(queue, new WorkerRouteDirectory(registry), mapper));
            var snapshots = new RoutedFailureSnapshots(runs, operations, new JsonPayloads(mapper), snapshotClient);
            var apiAuthorization = mock(AuthorizationService.class);
            when(apiAuthorization.requireRunViewSnapshot(runId, actor)).thenReturn(RuntimeViewMapper.run(run));
            when(apiAuthorization.resolveProjectTeamRef(run.getProjectId())).thenReturn(AuthorizationService.ProjectTeamRef.empty());
            var repositories = List.of(RunRepositoryEntity.builder().alias("main")
                    .repoUrl("https://example.test/repo.git").build());
            var read = mock(ExecutionRunReadUseCase.class);
            when(read.findRunDetailView(runId)).thenReturn(RuntimeViewMapper.run(run));
            when(read.findCurrentGateView(runId)).thenReturn(Optional.empty());
            when(read.findRepositoryViews(runId)).thenReturn(repositories.stream().map(RuntimeViewMapper::repository).toList());
            var api = mvc(new FailureSnapshotController(snapshots, read, apiAuthorization),
                    new RuntimeController(read, mapper, apiAuthorization,
                            new RoutedRunFailureSnapshotAvailability(snapshotClient),
                            mock(ru.hgd.sdlc.application.execution.service.RunOwnerDataQueryService.class),
                            mock(ru.hgd.sdlc.application.execution.service.GateArtifactSelection.class)));
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(actor, null, List.of()));

            api.perform(get(PUBLIC_RUN, runId).header("Authorization", AUTHORIZATION)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.failure_snapshot_available").value(true));
            api.perform(post(PUBLIC_SNAPSHOT, runId).header("Authorization", AUTHORIZATION).header("Idempotency-Key", requestKey))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.snapshot.operation_id").value(operationId.toString()));
            String customKey = UUID.randomUUID().toString();
            when(workerSnapshots.captureOwned(owner, customKey, "feature/71", "operator"))
                    .thenReturn(CaptureFailureSnapshotOutcome.processed(
                            new FailureSnapshotResult(UUID.randomUUID(), "feature/71", FailureSnapshotStatus.SUCCEEDED, List.of())));
            api.perform(post(PUBLIC_SNAPSHOT, runId).param("branch", "feature/71")
                            .header("Authorization", AUTHORIZATION).header("Idempotency-Key", customKey))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.snapshot.branch").value("feature/71"));
            api.perform(post(PUBLIC_SNAPSHOT + "/{operationId}/retry-push", runId, operationId).header("Authorization", AUTHORIZATION))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.operation_id").value(operationId.toString()));
            doThrow(new ForbiddenException("Run access revoked")).when(workerAuthorization).requireRunOperate(runId, actor);
            api.perform(post(PUBLIC_SNAPSHOT + "/{operationId}/retry-push", runId, operationId).header("Authorization", AUTHORIZATION))
                    .andExpect(status().isForbidden());

            offline.set(true);
            api.perform(get(PUBLIC_RUN, runId).header("Authorization", AUTHORIZATION)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.failure_snapshot_available").value(nullValue()));
            api.perform(get(PUBLIC_SNAPSHOT + "/availability", runId).header("Authorization", AUTHORIZATION))
                    .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.error.code").value("run_worker_unavailable"));
            api.perform(get(PUBLIC_SNAPSHOT + "/by-request/{key}", runId, requestKey).header("Authorization", AUTHORIZATION))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.operation_id").value(operationId.toString()));
            verify(workerSnapshots).captureOwned(owner, requestKey, null, "operator");
            verify(workerSnapshots).retryPushOwned(owner, operationId, "operator");
            var completed = FailureSnapshotOperationEntity.builder().id(operationId).runId(runId).requestKey(requestKey)
                    .branchName(outcome.branch()).status(FailureSnapshotStatus.SUCCEEDED).repositoryStatesJson("{}").build();
            when(operations.findByRunIdAndRequestKey(runId, requestKey))
                    .thenReturn(Optional.of(operation))
                    .thenReturn(Optional.of(completed));
            api.perform(post(PUBLIC_SNAPSHOT, runId).header("Authorization", AUTHORIZATION)
                            .header("Idempotency-Key", requestKey))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.snapshot.status").value("succeeded"));
            api.perform(post(PUBLIC_SNAPSHOT, runId).param("branch", "other")
                            .header("Authorization", AUTHORIZATION).header("Idempotency-Key", requestKey))
                    .andExpect(status().isConflict());
            when(operations.findByIdAndRunId(operationId, runId))
                    .thenReturn(Optional.of(operation))
                    .thenReturn(Optional.of(completed));
            api.perform(post(PUBLIC_SNAPSHOT + "/{operationId}/retry-push", runId, operationId)
                            .header("Authorization", AUTHORIZATION))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("succeeded"));
        } finally {
            SecurityContextHolder.clearContext();
            server.stop(0);
        }
    }

    private MockMvc mvc(Object... controllers) {
        return MockMvcBuilders.standaloneSetup(controllers)
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new ApiResponseBodyAdvice(), new GlobalExceptionHandler()).build();
    }
}
