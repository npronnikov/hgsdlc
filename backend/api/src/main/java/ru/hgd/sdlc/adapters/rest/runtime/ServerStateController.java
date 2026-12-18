package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricQueryService;
import ru.hgd.sdlc.application.serverstate.service.WorkerLiveObservability;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.Sample;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.Worker;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.WorkerLoad;
import ru.hgd.sdlc.application.scheduling.SchedulerDiagnosticsQuery;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api")
public class ServerStateController {
    private final AuthorizationService authorizationService;
    private final ServerMetricQueryService serverMetricQueryService;
    private final Optional<WorkerLiveObservability> workerLive;
    private final Optional<SchedulerDiagnosticsQuery> scheduler;

    public ServerStateController(AuthorizationService authorizationService,
            ServerMetricQueryService serverMetricQueryService, Optional<WorkerLiveObservability> workerLive,
            Optional<SchedulerDiagnosticsQuery> scheduler) {
        this.authorizationService = authorizationService;
        this.serverMetricQueryService = serverMetricQueryService;
        this.workerLive = workerLive;
        this.scheduler = scheduler;
    }

    @GetMapping("/runtime/server-state/workers")
    public ServerStateWorkersResponse getServerStateWorkers(@AuthenticationPrincipal User user) {
        authorizationService.requireSettingsView(user);
        boolean platformOperator = authorizationService.isPlatformOperator(user);
        Map<String, WorkerLoad> loads = platformOperator
                ? workerLive.map(WorkerLiveObservability::loads).orElseGet(Map::of) : Map.of();
        boolean workerScoped = serverMetricQueryService.workerScoped();
        return new ServerStateWorkersResponse(workerScoped, scheduler.isPresent(),
                workerScoped ? serverMetricQueryService.findExecutionSettingsRevision().orElse(null) : null,
                serverMetricQueryService.findWorkers().stream()
                        .map(worker -> ServerStateWorkerResponse.from(worker, loads.get(worker.workerId()), platformOperator))
                        .toList());
    }

    @GetMapping("/runtime/server-state/metrics")
    public ServerStateMetricsResponse getServerStateMetrics(
            @RequestParam("from") Instant from,
            @RequestParam("to") Instant to,
            @RequestParam(name = "worker_id", required = false) String workerId,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireSettingsView(user);
        var history = serverMetricQueryService.findSamples(workerId, from, to);
        return new ServerStateMetricsResponse(
                history.samples().stream().map(ServerStateController::toMetricSample).toList(),
                history.workerId(),
                history.latest() == null ? null : toMetricSample(history.latest()));
    }

    private static ServerStateMetricSampleResponse toMetricSample(Sample sample) {
        return new ServerStateMetricSampleResponse(sample.capturedAt(), sample.cpuPercent(),
                sample.memUsedBytes(), sample.memTotalBytes(), sample.incarnationId());
    }

    public record ServerStateWorkersResponse(
            @JsonProperty("selection_required") boolean selectionRequired,
            @JsonProperty("scheduler_embedded") boolean schedulerEmbedded,
            @JsonProperty("execution_settings_revision") @JsonInclude(JsonInclude.Include.NON_NULL) Long executionSettingsRevision,
            @JsonProperty("workers") List<ServerStateWorkerResponse> workers
    ) {}

    public record ServerStateWorkerResponse(
            @JsonProperty("worker_id") String workerId,
            @JsonProperty("incarnation_id") UUID incarnationId,
            @JsonProperty("online") boolean online,
            @JsonProperty("state") String state,
            @JsonProperty("shutdown_state") @JsonInclude(JsonInclude.Include.NON_NULL) String shutdownState,
            @JsonProperty("workspace_root") String workspaceRoot,
            @JsonProperty("settings_applied_revision") long settingsAppliedRevision,
            @JsonProperty("last_heartbeat_at") Instant lastHeartbeatAt,
            @JsonProperty("schedule_leader") boolean scheduleLeader,
            @JsonProperty("queued_runs") @JsonInclude(JsonInclude.Include.NON_NULL) Long queuedRuns,
            @JsonProperty("running_runs") @JsonInclude(JsonInclude.Include.NON_NULL) Long runningRuns,
            @JsonProperty("configured_capacity") @JsonInclude(JsonInclude.Include.NON_NULL) Integer configuredCapacity,
            @JsonProperty("recovery_problem") @JsonInclude(JsonInclude.Include.NON_NULL)
            WorkerRecoveryProblemResponse recoveryProblem,
            @JsonProperty("recovery_confirmations") @JsonInclude(JsonInclude.Include.NON_EMPTY)
            List<WorkerRecoveryConfirmationResponse> recoveryConfirmations
    ) {
        private static ServerStateWorkerResponse from(Worker worker, WorkerLoad load, boolean platformOperator) {
            var problem = worker.recoveryProblem();
            var recoveryProblem = problem == null ? null : new WorkerRecoveryProblemResponse(problem.code(),
                    problem.volumeId(), problem.predecessors(), platformOperator ? problem.confirmablePredecessors() : Set.of());
            List<WorkerRecoveryConfirmationResponse> confirmations = platformOperator
                    ? worker.recoveryConfirmations().stream()
                            .map(value -> new WorkerRecoveryConfirmationResponse(value.predecessorIncarnationId(),
                                    value.volumeId(), value.comment(), value.actorName(), value.confirmedAt())).toList()
                    : List.of();
            return new ServerStateWorkerResponse(worker.workerId(), worker.incarnationId(), worker.online(),
                    worker.state(), worker.shutdownState(), worker.workspaceRoot(), worker.settingsAppliedRevision(),
                    worker.lastHeartbeatAt(), worker.scheduleLeader(),
                    load == null ? null : load.queuedRuns(), load == null ? null : load.runningRuns(),
                    load == null ? null : load.configuredCapacity(), recoveryProblem, confirmations);
        }
    }

    public record WorkerRecoveryProblemResponse(
            String code,
            @JsonProperty("volume_id") UUID volumeId,
            @JsonProperty("predecessors") Set<UUID> predecessors,
            @JsonProperty("confirmable_predecessors") @JsonInclude(JsonInclude.Include.NON_EMPTY)
            Set<UUID> confirmablePredecessors
    ) {}

    public record WorkerRecoveryConfirmationResponse(
            @JsonProperty("predecessor_incarnation_id") UUID predecessorIncarnationId,
            @JsonProperty("volume_id") UUID volumeId,
            String comment,
            @JsonProperty("actor_name") String actorName,
            @JsonProperty("confirmed_at") Instant confirmedAt
    ) {}

    public record ServerStateMetricsResponse(
            @JsonProperty("samples") List<ServerStateMetricSampleResponse> samples,
            @JsonProperty("worker_id") @JsonInclude(JsonInclude.Include.NON_NULL) String workerId,
            @JsonProperty("latest") @JsonInclude(JsonInclude.Include.NON_NULL) ServerStateMetricSampleResponse latest
    ) {}

    public record ServerStateMetricSampleResponse(
            @JsonProperty("captured_at") Instant capturedAt,
            @JsonProperty("cpu_percent") Double cpuPercent,
            @JsonProperty("mem_used_bytes") long memUsedBytes,
            @JsonProperty("mem_total_bytes") long memTotalBytes,
            @JsonProperty("incarnation_id") @JsonInclude(JsonInclude.Include.NON_NULL) UUID incarnationId
    ) {}
}
