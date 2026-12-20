package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.result.AcpRuntimeStatusSnapshot;
import ru.hgd.sdlc.application.execution.port.in.RuntimeMonitoringQuery;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.serverstate.WorkerObservation;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/runtime")
public class RuntimeMonitoringController {
    private final AuthorizationService authorizationService;
    private final RuntimeMonitoringQuery monitoring;

    public RuntimeMonitoringController(AuthorizationService authorizationService, RuntimeMonitoringQuery monitoring) {
        this.authorizationService = authorizationService;
        this.monitoring = monitoring;
    }

    @GetMapping("/acp/processes")
    public AcpRuntimeStatusResponse getAcpProcessesStatus(
            @RequestParam(name = "worker_id", required = false) String workerId,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user) {
        authorizationService.requirePlatformOperator(user, "ACP runtime status is available only to platform operators");
        var status = monitoring.acp(workerId, authorization);
        return RuntimeMonitoringRestMapper.toAcpRuntimeStatusResponse(status.value(), WorkerMeasurement.from(status.worker()));
    }

    @GetMapping("/workspace-cleanup")
    public WorkspaceCleanupStatusResponse getWorkspaceCleanupStatus(
            @RequestParam(name = "worker_id", required = false) String workerId,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user) {
        authorizationService.requireSettingsView(user);
        var status = monitoring.workspaceCleanup(workerId, authorization);
        return RuntimeMonitoringRestMapper.toWorkspaceCleanupStatusResponse(status.log(), status.disk(),
                WorkerMeasurement.from(status.worker()));
    }

    @GetMapping("/workspace-cleanup/log")
    public List<WorkspaceCleanupLogEntryResponse> getWorkspaceCleanupLog(
            @RequestParam(name = "worker_id", required = false) String workerId, @AuthenticationPrincipal User user) {
        authorizationService.requireSettingsView(user);
        return monitoring.workspaceCleanupLog(workerId).stream()
                .map(RuntimeMonitoringRestMapper::toWorkspaceCleanupLogEntryResponse)
                .toList();
    }

    @GetMapping("/workspace-cleanup/queue")
    public List<WorkspaceCleanupQueueResponse> getWorkspaceCleanupQueue(@AuthenticationPrincipal User user) {
        authorizationService.requireSettingsView(user);
        return monitoring.workspaceCleanupQueue().stream()
                .map(RuntimeMonitoringRestMapper::toWorkspaceCleanupQueueResponse).toList();
    }

    public record WorkspaceCleanupQueueResponse(
            @JsonProperty("worker_id") String workerId,
            @JsonProperty("kind") String kind,
            @JsonProperty("pending") long pending,
            @JsonProperty("failed") long failed,
            @JsonProperty("unknown_age") long unknownAge,
            @JsonProperty("oldest_enqueued_at") Instant oldestEnqueuedAt,
            @JsonProperty("errors") List<String> errors
    ) {}

    public record AcpRuntimeStatusResponse(
            @JsonProperty("max_live_processes") int maxLiveProcesses,
            @JsonProperty("live_processes") int liveProcesses,
            @JsonProperty("by_agent") Map<String, Integer> byAgent,
            @JsonProperty("processes") List<AcpRuntimeProcessResponse> processes,
            @JsonProperty("assistant_live_sessions") int assistantLiveSessions,
            @JsonProperty("benchmark_live_sessions") int benchmarkLiveSessions,
            @JsonProperty("configured_threads") @JsonInclude(JsonInclude.Include.NON_NULL) Integer configuredThreads,
            @JsonProperty("pool") @JsonInclude(JsonInclude.Include.NON_NULL) AcpPoolResponse pool,
            @JsonUnwrapped WorkerMeasurement measurement
    ) {}

    public record AcpPoolResponse(
            @JsonProperty("occupied") int occupied,
            @JsonProperty("run_slots") int runSlots,
            @JsonProperty("assistant_slots") int assistantSlots,
            @JsonProperty("assistant_limit") int assistantLimit,
            @JsonProperty("benchmark_slots") int benchmarkSlots,
            @JsonProperty("benchmark_limit") int benchmarkLimit,
            @JsonProperty("model_probe_slots") int modelProbeSlots
    ) {
        static AcpPoolResponse from(AcpRuntimeStatusSnapshot.Pool pool) {
            return pool == null ? null : new AcpPoolResponse(pool.occupied(), pool.runSlots(), pool.assistantSlots(),
                    pool.assistantLimit(), pool.benchmarkSlots(), pool.benchmarkLimit(), pool.modelProbeSlots());
        }
    }

    public record AcpRuntimeProcessResponse(
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("coding_agent") String codingAgent,
            @JsonProperty("command") String command,
            @JsonProperty("status") String status
    ) {}

    public record WorkspaceCleanupStatusResponse(
            @JsonProperty("log") List<WorkspaceCleanupLogEntryResponse> log,
            @JsonProperty("disk") DiskSpaceResponse disk,
            @JsonUnwrapped WorkerMeasurement measurement
    ) {}

    public record WorkerMeasurement(
            @JsonProperty("worker_id") String workerId,
            @JsonProperty("incarnation_id") UUID incarnationId,
            @JsonProperty("captured_at") Instant capturedAt
    ) {
        static WorkerMeasurement from(WorkerObservation<?> observation) {
            return observation == null ? null
                    : new WorkerMeasurement(observation.workerId(), observation.incarnationId(), observation.capturedAt());
        }
    }

    public record WorkspaceCleanupLogEntryResponse(
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("run_status") String runStatus,
            @JsonProperty("size_bytes") long sizeBytes,
            @JsonProperty("reason") String reason,
            @JsonProperty("cleaned_at") Instant cleanedAt,
            @JsonProperty("triggered_by") String triggeredBy,
            @JsonProperty("worker_id") @JsonInclude(JsonInclude.Include.NON_NULL) String workerId
    ) {}

    public record DiskSpaceResponse(
            @JsonProperty("free_bytes") long freeBytes,
            @JsonProperty("total_bytes") long totalBytes
    ) {}

}
