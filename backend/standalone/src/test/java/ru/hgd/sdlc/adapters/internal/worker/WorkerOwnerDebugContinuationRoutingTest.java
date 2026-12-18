package ru.hgd.sdlc.adapters.internal.worker;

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
import ru.hgd.sdlc.adapters.rest.runtime.DebugContinuationController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.in.ExecutionDebugContinuationQueryUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionDebugContinuationUseCase;
import ru.hgd.sdlc.application.execution.port.out.DebugContinuationRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.result.DebugContinuationOperation;
import ru.hgd.sdlc.application.execution.result.DebugContinuationOptionsResult;
import ru.hgd.sdlc.application.execution.service.DebugContinuationReceipts;
import ru.hgd.sdlc.application.execution.service.DebugContinuationRequest;
import ru.hgd.sdlc.application.execution.service.FrozenDebugContinuation;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.RoutedDebugContinuation;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.DebugContinuationEntity;
import ru.hgd.sdlc.domain.execution.DebugContinuationStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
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
import java.util.function.BooleanSupplier;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class WorkerOwnerDebugContinuationRoutingTest {
    private static final String AUTHORIZATION = "Bearer debug-test-token";
    private static final String OPTIONS = "/api/runs/{runId}/debug-continuation/options";
    private static final String PUBLIC_OPERATION = "/api/runs/{runId}/debug-continuations";

    @Test
    void forwardsOwnerOptionsAndWritesWhileCurrentRemainsReadableOffline() throws Exception {
        var mapper = new ObjectMapper();
        UUID runId = UUID.randomUUID();
        UUID checkpoint = UUID.randomUUID();
        UUID operationId = UUID.randomUUID();
        String requestKey = "explicit-debug-key";
        var run = RunEntity.builder().id(runId).resourceVersion(6).status(RunStatus.FAILED).build();
        var identity = new Identity("worker-0", UUID.randomUUID());
        var fence = new RunWork(runId, identity.workerId(), identity.incarnationId(), 6, "ai", checkpoint);
        var owner = new OwnedRun(fence, RunStatus.FAILED);
        var actor = mock(User.class);
        var operation = new DebugContinuationOperation(operationId, checkpoint, DebugContinuationStatus.NEEDS_DISPATCH, null);
        var persisted = DebugContinuationEntity.builder().id(operationId).runId(runId).checkpointNodeExecutionId(checkpoint)
                .status(DebugContinuationStatus.NEEDS_DISPATCH).build();
        var queue = mock(RunWorkerQueueRepository.class);
        when(queue.findOwner(runId)).thenReturn(Optional.of(identity.workerId()));
        when(queue.findOwnedRun(identity, runId)).thenReturn(Optional.of(owner));
        var registry = mock(WorkerRegistryRepository.class);
        var session = mock(WorkerRegistrationSession.class);
        when(session.identity()).thenReturn(identity);
        when(session.canAccessOwnedWorkspace()).thenReturn(true);
        var dispatcher = mock(OwnedRunDispatcher.class);
        var activities = spy(new RunActivityRegistry());
        var workerBeans = new StaticListableBeanFactory(Map.of("registration", session, "activities", activities,
                "dispatcher", dispatcher));
        var access = new WorkerRunAccess(workerBeans.getBeanProvider(WorkerRegistrationSession.class), queue,
                mock(ExecutionGateInstanceRepository.class));
        var workerAuthorization = mock(AuthorizationService.class);
        doCallRealMethod().when(workerAuthorization).requireRunOperateSnapshot(any(), any());
        when(workerAuthorization.requireRunOperate(runId, actor)).thenReturn(run);
        var workerActions = mock(ExecutionDebugContinuationUseCase.class);
        when(workerActions.continueOwned(fence, RunStatus.FAILED, requestKey, checkpoint, 12, 6, actor)).thenReturn(operation);
        when(workerActions.retryOwned(fence, RunStatus.FAILED, operationId, actor)).thenReturn(operation);
        var workerQueries = mock(ExecutionDebugContinuationQueryUseCase.class);
        when(workerQueries.optionsForOperation(runId, "ai", actor)).thenReturn(new DebugContinuationOptionsResult(true, null, List.of(), 12L, 6,
                List.of(new DebugContinuationOptionsResult.Attempt(checkpoint, 4, "FAILED", null, "parent", true, null))));
        var worker = mvc(new WorkerDebugContinuationController(access, workerAuthorization, workerQueries, workerActions,
                workerBeans.getBeanProvider(RunActivityRegistry.class), workerBeans.getBeanProvider(OwnedRunDispatcher.class)));
        var offline = new AtomicBoolean();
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
                for (String name : response.getHeaderNames()) {
                    exchange.getResponseHeaders().set(name, response.getHeader(name));
                }
                byte[] bytes = response.getContentAsByteArray();
                exchange.sendResponseHeaders(response.getStatus(), bytes.length == 0 ? -1 : bytes.length);
                exchange.getResponseBody().write(bytes);
            } catch (Exception failure) {
                throw new IOException("Debug worker test request failed", failure);
            } finally {
                SecurityContextHolder.clearContext();
            }
        });
        server.start();
        try {
            when(registry.findRoutes()).thenReturn(List.of(new Route(identity,
                    URI.create("http://127.0.0.1:" + server.getAddress().getPort()), State.READY)));
            var client = new WorkerDebugContinuationClient(new WorkerHttpClient(queue, new WorkerRouteDirectory(registry), mapper));
            var apiAuthorization = mock(AuthorizationService.class);
            doCallRealMethod().when(apiAuthorization).requireRunOperateSnapshot(any(), any());
            when(apiAuthorization.requireRunOperate(runId, actor)).thenReturn(run);
            var repository = mock(DebugContinuationRepository.class);
            when(repository.findByIdAndRunId(operationId, runId)).thenReturn(Optional.of(persisted));
            when(repository.findLatestByRunId(runId)).thenReturn(Optional.of(persisted));
            var json = new JsonPayloads(mapper);
            var apiActions = new RoutedDebugContinuation(apiAuthorization, repository, json, client,
                    new DebugContinuationReceipts(repository));
            var api = mvc(new DebugContinuationController(apiAuthorization, apiActions,
                    (selectedRunId, nodeId, credential, user) -> client.options(selectedRunId, nodeId, credential)));
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(actor, null, List.of()));

            api.perform(get(OPTIONS, runId).param("node_id", "ai").header("Authorization", AUTHORIZATION))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.attempts[0].node_execution_id").value(checkpoint.toString()));
            api.perform(post(PUBLIC_OPERATION, runId).header("Authorization", AUTHORIZATION).header("Idempotency-Key", requestKey)
                    .contentType("application/json").content("""
                            {"checkpoint_node_execution_id":"%s","expected_draft_resource_version":12,"expected_run_resource_version":6}
                            """.formatted(checkpoint)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.operation_id").value(operationId.toString()));
            api.perform(post(PUBLIC_OPERATION + "/{operationId}/retry", runId, operationId).header("Authorization", AUTHORIZATION))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("NEEDS_DISPATCH"));
            verify(activities, times(2)).enterWhenIdle(runId);

            var cancelled = new OwnedRun(fence, RunStatus.CANCELLED);
            when(queue.findOwnedRun(identity, runId)).thenReturn(Optional.of(cancelled));
            when(workerActions.retryOwned(fence, RunStatus.CANCELLED, operationId, actor)).thenReturn(operation);
            activities.requestStop(runId);
            api.perform(post(PUBLIC_OPERATION + "/{operationId}/retry", runId, operationId).header("Authorization", AUTHORIZATION))
                    .andExpect(status().isOk());
            verify(activities).enterAfterCancellation(eq(runId), any(BooleanSupplier.class));
            verify(dispatcher, times(3)).wake(identity, runId);

            doThrow(new ForbiddenException("Catalog permission revoked")).when(workerAuthorization).requireCatalogEdit(actor);
            api.perform(post(PUBLIC_OPERATION + "/{operationId}/retry", runId, operationId).header("Authorization", AUTHORIZATION))
                    .andExpect(status().isForbidden());
            verify(workerActions).retryOwned(fence, RunStatus.FAILED, operationId, actor);
            verify(workerActions).retryOwned(fence, RunStatus.CANCELLED, operationId, actor);

            when(session.identity()).thenReturn(new Identity(identity.workerId(), UUID.randomUUID()));
            api.perform(get(OPTIONS, runId).param("node_id", "ai").header("Authorization", AUTHORIZATION))
                    .andExpect(status().isServiceUnavailable());
            verify(workerQueries).optionsForOperation(runId, "ai", actor);

            offline.set(true);
            api.perform(get(OPTIONS, runId).param("node_id", "ai").header("Authorization", AUTHORIZATION))
                    .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.error.code").value("run_worker_unavailable"));
            api.perform(get(PUBLIC_OPERATION + "/current", runId).header("Authorization", AUTHORIZATION))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.operation_id").value(operationId.toString()));

            persisted.setFrozenPayloadJson(json.toJson(new FrozenDebugContinuation(null, null,
                    DebugContinuationRequest.body(json, checkpoint, 12, 6))));
            when(repository.findByRunIdAndRequestKey(runId, requestKey)).thenReturn(Optional.empty(), Optional.of(persisted));
            api.perform(post(PUBLIC_OPERATION, runId).header("Authorization", AUTHORIZATION).header("Idempotency-Key", requestKey)
                    .contentType("application/json").content("""
                            {"checkpoint_node_execution_id":"%s","expected_draft_resource_version":12,"expected_run_resource_version":6}
                            """.formatted(checkpoint)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.operation_id").value(operationId.toString()));

            var committed = DebugContinuationEntity.builder().id(operationId).runId(runId).checkpointNodeExecutionId(checkpoint)
                    .status(DebugContinuationStatus.COMMITTED).build();
            when(repository.findByIdAndRunId(operationId, runId)).thenReturn(Optional.of(persisted), Optional.of(committed));
            api.perform(post(PUBLIC_OPERATION + "/{operationId}/retry", runId, operationId).header("Authorization", AUTHORIZATION))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("COMMITTED"));
        } finally {
            SecurityContextHolder.clearContext();
            server.stop(0);
        }
    }

    private MockMvc mvc(Object controller) {
        return MockMvcBuilders.standaloneSetup(controller)
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new ApiResponseBodyAdvice(), new GlobalExceptionHandler()).build();
    }
}
