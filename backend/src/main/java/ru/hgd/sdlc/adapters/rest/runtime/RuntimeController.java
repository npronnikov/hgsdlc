package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import ru.hgd.sdlc.adapters.rest.idempotency.Idempotent;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.command.CompleteTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.GateAskCommand;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCommandUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionDebugContinuationUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionDebugContinuationQueryUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionQueryUseCase;
import ru.hgd.sdlc.application.execution.command.RunModelPreflightCommand;
import ru.hgd.sdlc.application.execution.command.RunModelCatalogConfirmation;
import ru.hgd.sdlc.application.execution.result.*;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricSamplerService;
import ru.hgd.sdlc.application.serverstate.service.WorkerLiveObservability;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.application.execution.port.in.ExecutionGateReviewUseCase;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.Sample;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.Worker;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.WorkerLoad;
import ru.hgd.sdlc.domain.serverstate.WorkerObservation;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class RuntimeController {
    private final ExecutionCommandUseCase executionCommandUseCase;
    private final ExecutionQueryUseCase executionQueryUseCase;
    private final RuntimeRestMapper mapper;
    private final AuthorizationService authorizationService;
    private final ObjectMapper objectMapper;
    private final ServerMetricSamplerService serverMetricSamplerService;
    private final ExecutionGateReviewUseCase gateReviews;
    private final RunCreationFacade runCreationFacade;
    private final ExecutionDebugContinuationUseCase debugContinuations;
    private final ExecutionDebugContinuationQueryUseCase debugContinuationQueries;
    private WorkerLiveObservability workerLive;

    @Autowired(required = false)
    void setWorkerLive(WorkerLiveObservability workerLive) {
        this.workerLive = workerLive;
    }

    @GetMapping("/runtime/gates/{gateId}/permissions")
    public InputGatePermissionsResponse getInputGatePermissions(@PathVariable UUID gateId,
            @AuthenticationPrincipal User user) {
        var result = executionQueryUseCase.findInputGatePermissions(gateId, user);
        return new InputGatePermissionsResponse(result.gateId(), result.runId(),
                result.gateKind().name().toLowerCase(java.util.Locale.ROOT),
                result.phase().name().toLowerCase(java.util.Locale.ROOT), result.gateVersion(),
                new InputGatePermissionsResponse.Permissions(result.permissions().canViewCode(),
                        result.permissions().canSubmit(), result.permissions().canRework(), result.permissions().canComment()));
    }

    public record InputGatePermissionsResponse(@JsonProperty("gate_id") UUID gateId,
            @JsonProperty("run_id") UUID runId, @JsonProperty("gate_kind") String gateKind,
            @JsonProperty("phase") String phase, @JsonProperty("gate_version") long gateVersion,
            Permissions permissions) {
        public record Permissions(@JsonProperty("can_view_code") boolean canViewCode,
                @JsonProperty("can_submit") boolean canSubmit, @JsonProperty("can_rework") boolean canRework,
                @JsonProperty("can_comment") boolean canComment) {}
    }

    @PostMapping("/runs/model-preflight")
    public RunModelPreflightResponse preflightRunModels(
            @RequestBody RunModelPreflightRequest request,
            @AuthenticationPrincipal User user
    ) {
        if (request == null) {
            throw new ValidationException("Request body is required");
        }
        RunModelPreflightResult result = executionCommandUseCase.preflight(
                new RunModelPreflightCommand(request.projectId(), request.flowCanonicalName(),
                        request.selectedModel(), Boolean.TRUE.equals(request.debugMode())),
                user
        );
        return new RunModelPreflightResponse(
                result.availableModels().stream()
                        .map(model -> new RunModelResponse(model.modelId(), model.name(), model.description()))
                        .toList(),
                result.selectedModel(),
                result.defaultedNodeIds(),
                result.unavailableModelNodes().stream()
                        .map(node -> new UnavailableModelNodeResponse(
                                node.nodeId(), node.configuredModel(), node.effectiveModel()
                        ))
                        .toList(),
                result.catalog() == null ? null : new ModelCatalogVersionResponse(
                        RunModelCatalogConfirmation.SCHEMA_VERSION, result.catalog().profileKey(),
                        result.catalog().executionProfileKey(), result.catalog().profileRevision(),
                        result.catalog().catalogRevision())
        );
    }

    @PostMapping("/runs")
    @Idempotent(scope = "runs.create", runCreation = true)
    @ResponseStatus(HttpStatus.CREATED)
    public RunCreateResponse createRun(
            @RequestBody RunCreateRequest request,
            @AuthenticationPrincipal User user
    ) {
        RunLaunchSource launchSource = request != null && Boolean.TRUE.equals(request.debugMode())
                ? RunLaunchSource.FLOW_DEBUGGER
                : RunLaunchSource.RUN_CONSOLE;
        return runCreationFacade.create(request, request == null ? null : request.projectId(), launchSource, user);
    }

    @PostMapping("/projects/{projectId}/runs")
    @Idempotent(scope = "runs.project.create", runCreation = true)
    @ResponseStatus(HttpStatus.CREATED)
    public RunCreateResponse createProjectRun(
            @PathVariable UUID projectId,
            @RequestBody ProjectRunCreateRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireLaunchFromRunConsole(projectId, user);
        return runCreationFacade.create(toRunCreateRequest(projectId, request), projectId, RunLaunchSource.PRODUCT_UI, user);
    }

    @GetMapping("/runs/{runId}")
    public RunResponse getRun(@PathVariable UUID runId, @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        authorizationService.requireRunView(runId, user);
        RunEntity run = executionQueryUseCase.findRun(runId);
        GateInstanceEntity currentGate = executionQueryUseCase.findCurrentGate(runId).orElse(null);
        var team = authorizationService.resolveProjectTeamRef(run.getProjectId());
        List<RunRepositoryEntity> repositories = executionQueryUseCase.findRunRepositories(runId);
        return mapper.toRunResponseWithFlowSnapshot(
                run,
                currentGate,
                team.teamId(),
                team.teamName(),
                repositories,
                executionQueryUseCase.retryableNodeErrorCodes(),
                authorizationService.isPlatformOperator(user),
                executionQueryUseCase.failureSnapshotAvailabilityForResponse(run, repositories, authorization, true),
                executionQueryUseCase.findRunWorkerId(runId).orElse(null)
        );
    }

    @GetMapping("/runs/{runId}/launch-params")
    public RunLaunchParamsResponse getRunLaunchParams(@PathVariable UUID runId, @AuthenticationPrincipal User user) {
        authorizationService.requireRunOperate(runId, user);
        return mapper.toRunLaunchParamsResponse(executionQueryUseCase.findRunLaunchParams(runId));
    }

    @GetMapping("/runs/{runId}/debug-continuation/options")
    public DebugContinuationOptionsResponse getDebugContinuationOptions(@PathVariable UUID runId,
            @RequestParam(name = "node_id", required = false) String nodeId,
            @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        var result = debugContinuationQueries.options(requireDebugContinuationRights(runId, user), nodeId, authorization);
        return new DebugContinuationOptionsResponse(result.compatible(), result.reason(), result.changedPaths(),
                result.draftResourceVersion(), result.runResourceVersion(),
                result.attempts() == null ? null : result.attempts().stream()
                        .map(attempt -> new DebugContinuationAttemptResponse(attempt.nodeExecutionId(),
                                attempt.attemptNo(), attempt.status(), attempt.startedAt(),
                                attempt.preAttemptSha(), attempt.available(), attempt.reason()))
                        .toList());
    }

    @PostMapping("/runs/{runId}/debug-continuations")
    public DebugContinuationOperationResponse createDebugContinuation(@PathVariable UUID runId,
            @RequestHeader("Idempotency-Key") String requestKey,
            @RequestBody JsonNode request, @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        requireDebugContinuationRights(runId, user);
        if (request == null || !request.isObject() || request.size() != 3
                || !request.has("checkpoint_node_execution_id")
                || !request.has("expected_draft_resource_version")
                || !request.has("expected_run_resource_version")) {
            throw new ValidationException("INVALID_CONTINUATION_REQUEST");
        }
        JsonNode checkpoint = request.path("checkpoint_node_execution_id");
        JsonNode draftVersion = request.path("expected_draft_resource_version");
        JsonNode runVersion = request.path("expected_run_resource_version");
        if (!checkpoint.isTextual() || !draftVersion.isIntegralNumber() || !draftVersion.canConvertToLong()
                || !runVersion.isIntegralNumber() || !runVersion.canConvertToLong()) {
            throw new ValidationException("INVALID_CONTINUATION_REQUEST");
        }
        UUID checkpointId;
        try {
            checkpointId = UUID.fromString(checkpoint.asText());
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("INVALID_CONTINUATION_REQUEST");
        }
        try {
            return DebugContinuationOperationResponse.from(debugContinuations.continueRun(runId, requestKey,
                    checkpointId, draftVersion.longValue(), runVersion.longValue(), user, authorization));
        } catch (ValidationException ex) {
            throw new ConflictException(safeCompatibilityReason(ex.getMessage()));
        } catch (ConflictException ex) {
            throw new ConflictException(safeContinuationConflict(ex.getMessage()));
        }
    }

    @GetMapping("/runs/{runId}/debug-continuations/current")
    public DebugContinuationOperationResponse getCurrentDebugContinuation(@PathVariable UUID runId,
            @AuthenticationPrincipal User user) {
        requireDebugContinuationRights(runId, user);
        return DebugContinuationOperationResponse.from(DebugContinuationOperation.from(debugContinuations.current(runId, user)));
    }

    @PostMapping("/runs/{runId}/debug-continuations/{operationId}/retry")
    public DebugContinuationOperationResponse retryDebugContinuation(@PathVariable UUID runId,
            @PathVariable UUID operationId, @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        requireDebugContinuationRights(runId, user);
        try {
            return DebugContinuationOperationResponse.from(debugContinuations.retryRestore(runId, operationId, user, authorization));
        } catch (ConflictException ex) {
            throw new ConflictException(safeContinuationConflict(ex.getMessage()));
        }
    }

    private RunEntity requireDebugContinuationRights(UUID runId, User user) {
        RunEntity run = authorizationService.requireRunOperate(runId, user);
        authorizationService.requireCatalogEdit(user);
        return run;
    }

    private String safeCompatibilityReason(String message) {
        return switch (message == null ? "" : message) {
            case "FLOW_CHANGED_NEW_RUN_REQUIRED", "FLOW_DRAFT_VERSION_CHANGED",
                    "FLOW_DRAFT_NOT_EDITABLE", "DEBUG_FLOW_BASELINE_MISSING" -> message;
            default -> "FLOW_COMPATIBILITY_CHECK_FAILED";
        };
    }

    private String safeContinuationConflict(String message) {
        if (message != null && message.startsWith("WORKSPACE_MISSING")) return "WORKSPACE_MISSING";
        return switch (message == null ? "" : message) {
            case "RUN_VERSION_CHANGED", "RUN_NOT_ELIGIBLE", "RUN_ACTIVE", "WORKER_ACTIVE",
                    "PUBLISH_ALREADY_STARTED", "IDEMPOTENCY_KEY_REUSED", "INVALID_CONTINUATION_REQUEST",
                    "CONTINUATION_NOT_RETRYABLE", "DEBUG_CONTINUATION_PENDING" -> message;
            default -> "CHECKPOINT_INVALID";
        };
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DebugContinuationOptionsResponse(boolean compatible, String reason,
            @JsonProperty("changed_paths") List<String> changedPaths,
            @JsonProperty("draft_resource_version") Long draftResourceVersion,
            @JsonProperty("run_resource_version") long runResourceVersion,
            List<DebugContinuationAttemptResponse> attempts) {}

    public record DebugContinuationAttemptResponse(@JsonProperty("node_execution_id") UUID nodeExecutionId,
            @JsonProperty("attempt_no") int attemptNo, String status,
            @JsonProperty("started_at") Instant startedAt,
            @JsonProperty("pre_attempt_sha") String preAttemptSha,
            boolean available, String reason) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DebugContinuationOperationResponse(@JsonProperty("operation_id") UUID operationId,
            @JsonProperty("checkpoint_node_execution_id") UUID checkpointNodeExecutionId,
            String status, String error) {
        static DebugContinuationOperationResponse from(DebugContinuationOperation operation) {
            return operation == null ? null : new DebugContinuationOperationResponse(operation.operationId(),
                    operation.checkpointNodeExecutionId(), operation.status().name(), operation.error());
        }
    }

    @GetMapping("/runs")
    public List<RunResponse> listRuns(
            @RequestParam(name = "limit", defaultValue = "20") int limit,
            @RequestParam(name = "page", required = false) Integer page,
            @RequestParam(name = "size", required = false) Integer size,
            @RequestParam(name = "created_by", required = false) String createdBy,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "project_id", required = false) UUID projectId,
            @RequestParam(name = "search", required = false) String search,
            @RequestParam(name = "debug_mode", required = false) Boolean debugMode,
            @AuthenticationPrincipal User user
    ) {
        RunListFilter filter = toRunListFilter(createdBy, status, projectId, search, debugMode);
        int effectivePage = page == null ? 0 : Math.max(page, 0);
        // общий потолок 200 и для size, и для legacy-параметра limit
        int effectiveSize = size == null
                ? Math.min(Math.max(limit, 1), 200)
                : Math.min(Math.max(size, 1), 200);
        List<RunEntity> runs = authorizationService.listAccessibleRuns(user, filter, effectivePage, effectiveSize);
        return toRunResponses(runs, user);
    }

    @GetMapping("/runs/count")
    public RunListCountResponse countRuns(
            @RequestParam(name = "created_by", required = false) String createdBy,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "project_id", required = false) UUID projectId,
            @RequestParam(name = "search", required = false) String search,
            @RequestParam(name = "debug_mode", required = false) Boolean debugMode,
            @AuthenticationPrincipal User user
    ) {
        RunListFilter filter = toRunListFilter(createdBy, status, projectId, search, debugMode);
        RunListCounts counts = authorizationService.accessibleRunCounts(user, filter);
        Map<String, Long> byStatus = new java.util.LinkedHashMap<>();
        counts.byStatus().forEach((runStatus, count) -> byStatus.put(runStatus.name().toLowerCase(), count));
        return new RunListCountResponse(counts.total(), byStatus);
    }

    @GetMapping("/runs/creators")
    public List<String> listRunCreators(
            @RequestParam(name = "debug_mode", required = false) Boolean debugMode,
            @AuthenticationPrincipal User user
    ) {
        return authorizationService.listAccessibleRunCreators(user, debugMode);
    }

    private RunListFilter toRunListFilter(String createdBy, String status, UUID projectId,
                                          String search, Boolean debugMode) {
        Set<RunStatus> statuses = null;
        if (status != null && !status.isBlank()) {
            statuses = new java.util.LinkedHashSet<>();
            for (String raw : status.split(",")) {
                String normalized = TextUtil.trimToNull(raw);
                if (normalized == null) {
                    continue;
                }
                try {
                    statuses.add(RunStatus.valueOf(normalized.toUpperCase()));
                } catch (IllegalArgumentException ignored) {
                    // неизвестный статус в фильтре — игнорируем
                }
            }
        }
        return new RunListFilter(
                null,
                projectId,
                TextUtil.trimToNull(createdBy),
                statuses == null || statuses.isEmpty() ? null : statuses,
                TextUtil.trimToNull(search),
                debugMode
        );
    }

    @PostMapping("/runs/purge")
    public RunPurgeResponse purgeRuns(
            @RequestBody RunPurgeRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requirePlatformOperator(user, "Run purge is available only to platform operators");
        return mapper.toRunPurgeResponse(
                executionCommandUseCase.purgeRunsBefore(
                        mapper.toPurgeRunsBeforeCommand(request, user == null ? "system" : user.getUsername())
                )
        );
    }

    @GetMapping("/runtime/acp/processes")
    public AcpRuntimeStatusResponse getAcpProcessesStatus(
            @RequestParam(name = "worker_id", required = false) String workerId,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user) {
        authorizationService.requirePlatformOperator(user, "ACP runtime status is available only to platform operators");
        if (workerLive == null) {
            return mapper.toAcpRuntimeStatusResponse(executionQueryUseCase.getAcpProcessesStatus(), null);
        }
        var observation = workerLive.acp(workerId, authorization);
        return mapper.toAcpRuntimeStatusResponse(observation.value(), WorkerMeasurement.from(observation));
    }

    @GetMapping("/runtime/workspace-cleanup")
    public WorkspaceCleanupStatusResponse getWorkspaceCleanupStatus(
            @RequestParam(name = "worker_id", required = false) String workerId,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user) {
        authorizationService.requireSettingsView(user);
        var log = executionQueryUseCase.findWorkspaceCleanupLog();
        if (workerLive == null) {
            return mapper.toWorkspaceCleanupStatusResponse(log, executionQueryUseCase.getWorkspaceDiskSpace(), null);
        }
        if (workerId == null) {
            return mapper.toWorkspaceCleanupStatusResponse(log, null, null);
        }
        var observation = workerLive.disk(workerId, authorization);
        return mapper.toWorkspaceCleanupStatusResponse(log, observation.value(), WorkerMeasurement.from(observation));
    }

    @GetMapping("/runtime/server-state/workers")
    public ServerStateWorkersResponse getServerStateWorkers(@AuthenticationPrincipal User user) {
        authorizationService.requireSettingsView(user);
        Map<String, WorkerLoad> loads = workerLive != null && authorizationService.isPlatformOperator(user)
                ? workerLive.loads() : Map.of();
        boolean workerScoped = serverMetricSamplerService.workerScoped();
        return new ServerStateWorkersResponse(workerScoped,
                workerScoped ? executionQueryUseCase.findExecutionSettingsRevision().orElse(null) : null,
                serverMetricSamplerService.findWorkers().stream()
                        .map(worker -> ServerStateWorkerResponse.from(worker, loads.get(worker.workerId())))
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
        var history = serverMetricSamplerService.findSamples(workerId, from, to);
        return new ServerStateMetricsResponse(
                history.samples().stream().map(RuntimeController::toMetricSample).toList(),
                history.workerId(),
                history.latest() == null ? null : toMetricSample(history.latest()));
    }

    private static ServerStateMetricSampleResponse toMetricSample(Sample sample) {
        return new ServerStateMetricSampleResponse(sample.capturedAt(), sample.cpuPercent(),
                sample.memUsedBytes(), sample.memTotalBytes(), sample.incarnationId());
    }

    @GetMapping("/runs/debug")
    public List<RunResponse> listDebugRuns(
            @RequestParam String canonicalName,
            @RequestParam(name = "limit", defaultValue = "50") int limit,
            @AuthenticationPrincipal User user
    ) {
        return toRunResponses(executionQueryUseCase.findDebugRuns(canonicalName, limit, user), user);
    }

    @PostMapping("/runs/{runId}/resume")
    public RunResponse resumeRun(@PathVariable UUID runId, @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        RunEntity run = executionCommandUseCase.resumeRun(runId, user, authorization);
        GateInstanceEntity currentGate = executionQueryUseCase.findCurrentGate(runId).orElse(null);
        var team = authorizationService.resolveProjectTeamRef(run.getProjectId());
        List<RunRepositoryEntity> repositories = executionQueryUseCase.findRunRepositories(runId);
        return mapper.toRunResponse(run, currentGate, team.teamId(), team.teamName(), repositories, executionQueryUseCase.retryableNodeErrorCodes(), authorizationService.isPlatformOperator(user), executionQueryUseCase.failureSnapshotAvailabilityForResponse(run, repositories, null, false));
    }

    @PostMapping("/runs/{runId}/cancel")
    public ResponseEntity<RunResponse> cancelRun(@PathVariable UUID runId, @AuthenticationPrincipal User user) {
        authorizationService.requireRunOperate(runId, user);
        RunEntity run = executionCommandUseCase.cancelRun(runId, user);
        GateInstanceEntity currentGate = executionQueryUseCase.findCurrentGate(runId).orElse(null);
        var team = authorizationService.resolveProjectTeamRef(run.getProjectId());
        List<RunRepositoryEntity> repositories = executionQueryUseCase.findRunRepositories(runId);
        var response = mapper.toRunResponse(run, currentGate, team.teamId(), team.teamName(), repositories,
                executionQueryUseCase.retryableNodeErrorCodes(), authorizationService.isPlatformOperator(user),
                executionQueryUseCase.failureSnapshotAvailabilityForResponse(run, repositories, null, false));
        return ResponseEntity.status(run.getStatus() == RunStatus.STOPPING ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .body(response);
    }

    @PostMapping("/runs/{runId}/retry")
    public RunResponse retryRun(@PathVariable UUID runId, @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        RunEntity run = executionCommandUseCase.retryRunAndDispatch(runId, user, authorization);
        GateInstanceEntity currentGate = executionQueryUseCase.findCurrentGate(runId).orElse(null);
        var team = authorizationService.resolveProjectTeamRef(run.getProjectId());
        List<RunRepositoryEntity> repositories = executionQueryUseCase.findRunRepositories(runId);
        return mapper.toRunResponse(run, currentGate, team.teamId(), team.teamName(), repositories, executionQueryUseCase.retryableNodeErrorCodes(), authorizationService.isPlatformOperator(user), executionQueryUseCase.failureSnapshotAvailabilityForResponse(run, repositories, null, false));
    }

    @PostMapping("/runs/{runId}/recover")
    public RunResponse recoverRun(@PathVariable UUID runId, @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        RunEntity run = executionCommandUseCase.recoverCrashedRun(runId, user, authorization);
        GateInstanceEntity currentGate = executionQueryUseCase.findCurrentGate(runId).orElse(null);
        var team = authorizationService.resolveProjectTeamRef(run.getProjectId());
        List<RunRepositoryEntity> repositories = executionQueryUseCase.findRunRepositories(runId);
        return mapper.toRunResponse(run, currentGate, team.teamId(), team.teamName(), repositories, executionQueryUseCase.retryableNodeErrorCodes(), authorizationService.isPlatformOperator(user), executionQueryUseCase.failureSnapshotAvailabilityForResponse(run, repositories, null, false));
    }

    @PostMapping("/runs/{runId}/publish/retry")
    public RunResponse retryPublish(@PathVariable UUID runId, @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        RunEntity run = executionCommandUseCase.retryPublish(runId, user, authorization);
        GateInstanceEntity currentGate = executionQueryUseCase.findCurrentGate(runId).orElse(null);
        var team = authorizationService.resolveProjectTeamRef(run.getProjectId());
        List<RunRepositoryEntity> repositories = executionQueryUseCase.findRunRepositories(runId);
        return mapper.toRunResponse(run, currentGate, team.teamId(), team.teamName(), repositories, executionQueryUseCase.retryableNodeErrorCodes(), authorizationService.isPlatformOperator(user), executionQueryUseCase.failureSnapshotAvailabilityForResponse(run, repositories, null, false));
    }

    @PostMapping("/runs/{runId}/failure-snapshots")
    public CaptureFailureSnapshotResponse createFailureSnapshot(@PathVariable UUID runId,
            @RequestHeader("Idempotency-Key") String requestKey, @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        authorizationService.requireRunOperate(runId, user);
        var result = executionCommandUseCase.captureFailureSnapshot(runId, requestKey, user, authorization);
        return new CaptureFailureSnapshotResponse(result.kind().name().toLowerCase(java.util.Locale.ROOT),
                result.snapshot() == null ? null : FailureSnapshotResponse.from(result.snapshot()));
    }

    public record CaptureFailureSnapshotResponse(
            @JsonProperty("outcome") String outcome,
            @JsonProperty("snapshot") FailureSnapshotResponse snapshot
    ) {}

    @GetMapping("/runs/{runId}/failure-snapshots/availability")
    public FailureSnapshotAvailabilityResponse failureSnapshotAvailability(@PathVariable UUID runId,
            @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        RunEntity run = authorizationService.requireRunView(runId, user);
        return new FailureSnapshotAvailabilityResponse(executionQueryUseCase.isFailureSnapshotAvailable(run,
                executionQueryUseCase.findRunRepositories(runId), authorization));
    }

    public record FailureSnapshotAvailabilityResponse(boolean available) {}

    @GetMapping("/runs/{runId}/failure-snapshots/latest")
    public ResponseEntity<FailureSnapshotResponse> latestFailureSnapshot(@PathVariable UUID runId,
            @AuthenticationPrincipal User user) {
        authorizationService.requireRunView(runId, user);
        return executionQueryUseCase.findLatestFailureSnapshot(runId)
                .map(result -> ResponseEntity.ok(FailureSnapshotResponse.from(result)))
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @GetMapping("/runs/{runId}/failure-snapshots/by-request/{requestKey}")
    public ResponseEntity<FailureSnapshotResponse> failureSnapshotByRequest(@PathVariable UUID runId,
            @PathVariable String requestKey, @AuthenticationPrincipal User user) {
        authorizationService.requireRunView(runId, user);
        return executionQueryUseCase.findFailureSnapshotByRequest(runId, requestKey)
                .map(result -> ResponseEntity.ok(FailureSnapshotResponse.from(result)))
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping("/runs/{runId}/failure-snapshots/{operationId}/retry-push")
    public FailureSnapshotResponse retryFailureSnapshotPush(@PathVariable UUID runId,
            @PathVariable UUID operationId, @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        authorizationService.requireRunOperate(runId, user);
        return FailureSnapshotResponse.from(executionCommandUseCase.retryFailureSnapshotPush(runId, operationId, user, authorization));
    }

    public record FailureSnapshotResponse(
            @JsonProperty("operation_id") UUID operationId,
            @JsonProperty("branch") String branch,
            @JsonProperty("status") String status,
            @JsonProperty("repositories") List<Repository> repositories
    ) {
        static FailureSnapshotResponse from(FailureSnapshotResult result) {
            return new FailureSnapshotResponse(result.operationId(), result.branch(),
                    result.status().name().toLowerCase(java.util.Locale.ROOT),
                    result.repositories().stream().map(Repository::from).toList());
        }

        public record Repository(
                @JsonProperty("alias") String alias,
                @JsonProperty("snapshot_sha") String snapshotSha,
                @JsonProperty("remote_sha") String remoteSha,
                @JsonProperty("push_status") String pushStatus,
                @JsonProperty("error_code") String errorCode
        ) {
            static Repository from(FailureSnapshotResult.RepositoryResult result) {
                return new Repository(result.alias(), result.snapshotSha(), result.remoteSha(),
                        result.pushStatus() == null ? null
                                : result.pushStatus().toLowerCase(java.util.Locale.ROOT), result.errorCode());
            }
        }
    }

    /** Живое состояние PR-группы рана (merged/closed из SCM) для вкладки «Публикация». */
    @GetMapping("/runs/{runId}/pr-states")
    public List<PrStateResponse> listPrStates(@PathVariable UUID runId, @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        return executionQueryUseCase.findRunPrStates(runId, user, authorization).stream()
                .map(PrStateResponse::from)
                .toList();
    }

    public record PrStateResponse(
            @JsonProperty("alias") String alias,
            @JsonProperty("pr_url") String prUrl,
            @JsonProperty("pr_number") Integer prNumber,
            @JsonProperty("merged") Boolean merged,
            @JsonProperty("closed") Boolean closed,
            @JsonProperty("merge_commit_sha") String mergeCommitSha,
            @JsonProperty("unavailable") boolean unavailable
    ) {
        static PrStateResponse from(RunPrStateView view) {
            return new PrStateResponse(
                    view.alias(),
                    view.prUrl(),
                    view.prNumber(),
                    view.merged(),
                    view.closed(),
                    view.mergeCommitSha(),
                    view.unavailable()
            );
        }
    }

    @GetMapping("/runs/{runId}/nodes")
    public List<NodeExecutionResponse> listNodes(@PathVariable UUID runId, @AuthenticationPrincipal User user) {
        authorizationService.requireRunView(runId, user);
        return executionQueryUseCase.findNodeExecutions(runId).stream().map(mapper::toNodeExecutionResponse).toList();
    }

    @GetMapping("/runs/{runId}/artifacts")
    public List<ArtifactResponse> listArtifacts(@PathVariable UUID runId, @AuthenticationPrincipal User user) {
        authorizationService.requireRunView(runId, user);
        return executionQueryUseCase.findArtifacts(runId).stream().map(mapper::toArtifactResponse).toList();
    }

    @GetMapping("/runs/{runId}/artifacts/{artifactVersionId}/content")
    public ArtifactContentResponse getArtifactContent(
            @PathVariable UUID runId,
            @PathVariable UUID artifactVersionId,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user
    ) {
        ArtifactContentResult result = executionQueryUseCase.findArtifactContent(runId, artifactVersionId, user, authorization);
        return mapper.toArtifactContentResponse(result);
    }

    @GetMapping("/runs/{runId}/gates")
    public List<GateSummaryResponse> listGates(@PathVariable UUID runId, @AuthenticationPrincipal User user) {
        authorizationService.requireRunView(runId, user);
        return executionQueryUseCase.findGatesWithChatByRunId(runId).stream()
                .map(mapper::toGateSummaryResponse).toList();
    }

    @GetMapping("/runs/{runId}/gates/current")
    public GateSummaryResponse currentGate(@PathVariable UUID runId, @AuthenticationPrincipal User user) {
        authorizationService.requireRunView(runId, user);
        return executionQueryUseCase.findCurrentGate(runId)
                .map(mapper::toGateSummaryResponse)
                .orElse(null);
    }

    @GetMapping("/gates/inbox")
    public List<GateSummaryResponse> gateInbox(@AuthenticationPrincipal User user) {
        return executionQueryUseCase.findGateInbox(user).stream().map(mapper::toGateSummaryResponse).toList();
    }

    @GetMapping("/gates/{gateId}/commands/{commandId}")
    public ru.hgd.sdlc.application.execution.result.GateCommandStatusResult gateCommandStatus(
            @PathVariable UUID gateId, @PathVariable UUID commandId, @AuthenticationPrincipal User user) {
        return executionQueryUseCase.findGateCommandStatus(gateId, commandId, user);
    }

    @PostMapping("/gates/{gateId}/submit-input")
    public ResponseEntity<?> submitInput(
            @PathVariable UUID gateId,
            @RequestBody GateSubmitInputRequest request,
            @RequestHeader(name = "Idempotency-Key", required = false) String key,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireGateRespond(gateId, user);
        var command = mapper.toSubmitInputCommand(request);
        var accepted = executionCommandUseCase.acceptOwnedInput(gateId, command, key, user);
        if (accepted.isPresent()) {
            var response = accepted.get();
            return ResponseEntity.status(response.status()).body(response.body());
        }
        GateActionResult result = executionCommandUseCase.submitInput(gateId, command, user);
        executionCommandUseCase.dispatchProcessRunStep(result.run().getId(), result.run().getDebugContinuationEpoch());
        return ResponseEntity.ok(mapper.toGateActionResponse(result, "on_submit"));
    }

    @PostMapping({"/gates/{gateId}/approve", "/runtime/gates/{gateId}/approve"})
    public ResponseEntity<?> approveGate(
            @PathVariable UUID gateId,
            @RequestBody GateApproveRequest request,
            @RequestHeader(name = "Idempotency-Key", required = false) String key,
            @AuthenticationPrincipal User user
    ) {
        boolean approval = requireDecisionAccess(gateId, user);
        var command = mapper.toApproveGateCommand(request);
        if (approval) {
            var accepted = executionCommandUseCase.acceptOwnedApproval(gateId, command, key, user);
            if (accepted.isPresent()) {
                var response = accepted.get();
                return ResponseEntity.status(response.status()).body(response.body());
            }
        }
        GateActionResult result = approval
                ? executionCommandUseCase.approveGate(gateId, command, GateReviewController.requireUuid(key), user)
                : executionCommandUseCase.approveGate(gateId, command, user);
        if (!approval) executionCommandUseCase.dispatchProcessRunStep(result.run().getId(), result.run().getDebugContinuationEpoch());
        return ResponseEntity.ok(mapper.toGateActionResponse(result, "on_approve"));
    }

    @PostMapping({"/gates/{gateId}/request-rework", "/runtime/gates/{gateId}/request-rework"})
    public ResponseEntity<?> requestRework(
            @PathVariable UUID gateId,
            @RequestBody GateReworkRequest request,
            @RequestHeader(name = "Idempotency-Key", required = false) String key,
            @AuthenticationPrincipal User user
    ) {
        boolean approval = requireDecisionAccess(gateId, user);
        var command = mapper.toReworkGateCommand(request);
        var accepted = executionCommandUseCase.acceptOwnedRework(gateId, command, key, user);
        if (accepted.isPresent()) {
            var response = accepted.get();
            return ResponseEntity.status(response.status()).body(response.body());
        }
        GateActionResult result = approval
                ? executionCommandUseCase.requestRework(gateId, command, GateReviewController.requireUuid(key), user)
                : executionCommandUseCase.requestRework(gateId, command, user);
        if (!approval) executionCommandUseCase.dispatchProcessRunStep(result.run().getId(), result.run().getDebugContinuationEpoch());
        return ResponseEntity.ok(mapper.toGateActionResponse(result, "on_rework"));
    }

    private boolean requireDecisionAccess(UUID gateId, User user) {
        boolean approval = gateReviews.requireDecisionAccess(gateId, user);
        if (!approval) authorizationService.requireGateRespond(gateId, user);
        return approval;
    }

    @PostMapping("/gates/{gateId}/takeover/start")
    public GateActionResponse startTakeover(
            @PathVariable UUID gateId,
            @RequestBody GateTakeoverStartRequest request,
            @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization
    ) {
        return toTakeoverResponse(executionCommandUseCase.startTakeover(gateId,
                mapper.toStartTakeoverCommand(request), user, authorization), "takeover_start", null);
    }

    @PostMapping("/gates/{gateId}/takeover/continue")
    public GateActionResponse continueTakeover(
            @PathVariable UUID gateId,
            @RequestBody GateTakeoverContinueRequest request,
            @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization
    ) {
        CompleteTakeoverCommand command = mapper.toCompleteTakeoverCommand(request);
        return toTakeoverResponse(executionCommandUseCase.completeTakeover(gateId, command, user, authorization),
                command.completionMode().approvesGate() ? "on_approve" : null, command.completionMode().apiValue());
    }

    private static GateActionResponse toTakeoverResponse(TakeoverResult result,
            String transition, String completionMode) {
        return new GateActionResponse(result.gateId(), result.status().name().toLowerCase(java.util.Locale.ROOT),
                result.resourceVersion(), result.runStatus().name().toLowerCase(java.util.Locale.ROOT), transition, completionMode);
    }

    @GetMapping("/gates/{gateId}/changes")
    public GateChangesResponse gateChanges(
            @PathVariable UUID gateId,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user
    ) {
        GateChangesResult result = executionQueryUseCase.findGateChanges(gateId, user, authorization);
        return mapper.toGateChangesResponse(result);
    }

    @GetMapping("/gates/{gateId}/diff")
    public GateDiffResponse gateDiff(
            @PathVariable UUID gateId,
            @RequestParam("path") String path,
            @RequestParam(name = "review_head_sha", required = false) String reviewHeadSha,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user
    ) {
        GateDiffResult result = executionQueryUseCase.findGateDiff(gateId, path, reviewHeadSha, user, authorization);
        return mapper.toGateDiffResponse(result);
    }

    @GetMapping("/gates/{gateId}/chat")
    public List<ChatMessageResponse> getGateChat(
            @PathVariable UUID gateId,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireGateRespond(gateId, user);
        return executionCommandUseCase.getGateChatHistory(gateId).stream()
                .map(mapper::toChatMessageResponse)
                .toList();
    }

    @GetMapping("/gates/{gateId}/chat/models")
    public GateChatModelsResponse getGateChatModels(
            @PathVariable UUID gateId,
            @RequestParam(name = "session_id", required = false) String sessionId,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user
    ) {
        var gate = authorizationService.requireGateRespond(gateId, user);
        GateChatModelStateResult result = executionCommandUseCase.getGateChatModelState(gate.getRunId(), gateId, sessionId, authorization);
        return mapper.toGateChatModelsResponse(result);
    }

    @PostMapping("/gates/{gateId}/ask")
    public AskResponse askGate(
            @PathVariable UUID gateId,
            @RequestBody GateAskRequest request,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user
    ) {
        var gate = requireAssistantMutationAccess(gateId, user);
        GateAskResult result = executionCommandUseCase.askGate(gate.getRunId(), gateId, toGateAskCommand(request), authorization, user);
        return mapper.toAskResponse(result);
    }

    @PostMapping(value = "/gates/{gateId}/ask/stream", produces = "application/x-ndjson")
    public ResponseEntity<StreamingResponseBody> askGateStream(
            @PathVariable UUID gateId,
            @RequestBody GateAskRequest request,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user
    ) {
        var gate = requireAssistantMutationAccess(gateId, user);
        var command = toGateAskCommand(request);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_NDJSON).body(outputStream -> executionCommandUseCase.streamGateAsk(
                gate.getRunId(), gateId, command, authorization, user,
                event -> {
                    try {
                        outputStream.write(objectMapper.writeValueAsBytes(event));
                        outputStream.write('\n');
                        outputStream.flush();
                    } catch (java.io.IOException ex) {
                        throw new RuntimeException(ex);
                    }
                }
        ));
    }

    private GateInstanceEntity requireAssistantMutationAccess(UUID gateId, User user) {
        gateReviews.requireAssistantMutationAccess(gateId, user);
        return authorizationService.requireGateRespond(gateId, user);
    }

    private GateAskCommand toGateAskCommand(GateAskRequest request) {
        return new GateAskCommand(request.question(), request.selectedDiff(), request.model(), request.sessionId());
    }

    @GetMapping("/runs/{runId}/audit")
    public List<AuditEventResponse> listAudit(@PathVariable UUID runId, @AuthenticationPrincipal User user) {
        authorizationService.requireRunView(runId, user);
        return executionQueryUseCase.findAuditEvents(runId).stream().map(mapper::toAuditEventResponse).toList();
    }

    @GetMapping("/runs/{runId}/audit/count")
    public AuditCountResponse countAudit(@PathVariable UUID runId, @AuthenticationPrincipal User user) {
        authorizationService.requireRunView(runId, user);
        return new AuditCountResponse(executionQueryUseCase.countAuditEvents(runId));
    }

    @GetMapping("/runs/{runId}/audit/{eventId}")
    public AuditEventResponse getAuditEvent(
            @PathVariable UUID runId,
            @PathVariable UUID eventId,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireRunView(runId, user);
        return mapper.toAuditEventResponse(executionQueryUseCase.findAuditEvent(runId, eventId));
    }

    @GetMapping("/runs/{runId}/audit/query")
    public AuditQueryResponse queryAudit(
            @PathVariable UUID runId,
            @AuthenticationPrincipal User user,
            @RequestParam(required = false) UUID nodeExecutionId,
            @RequestParam(required = false) String eventType,
            @RequestParam(required = false) String actorType,
            @RequestParam(required = false) Long cursor,
            @RequestParam(defaultValue = "100") int limit
    ) {
        authorizationService.requireRunView(runId, user);
        AuditQueryResult result = executionQueryUseCase.findAuditEvents(
                runId, nodeExecutionId, eventType, actorType, cursor, limit
        );
        return mapper.toAuditQueryResponse(result);
    }

    @GetMapping("/runs/{runId}/nodes/{nodeExecutionId}/log")
    public NodeLogResponse getNodeLog(
            @PathVariable UUID runId,
            @PathVariable UUID nodeExecutionId,
            @AuthenticationPrincipal User user,
            @RequestParam(defaultValue = "0") long offset,
            @RequestParam(name = "source", defaultValue = "stdout") String source,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization
    ) {
        NodeLogSource logSource = "stderr".equalsIgnoreCase(source) ? NodeLogSource.STDERR : NodeLogSource.STDOUT;
        NodeLogResult result = executionQueryUseCase.findNodeLog(runId, nodeExecutionId, offset, logSource, user, authorization);
        return new NodeLogResponse(result.content(), result.offset(), result.running());
    }

    @GetMapping("/runs/{runId}/tree")
    public RunTreeResponse runCodeTree(
            @PathVariable UUID runId,
            @RequestParam(name = "path", required = false) String path,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user
    ) {
        RunCodeTreeResult result = executionQueryUseCase.findRunCodeTree(runId, path, user, authorization);
        return new RunTreeResponse(
                result.workspaceReady(),
                result.path(),
                result.nodes().stream()
                        .map((node) -> new RunTreeNodeResponse(
                                node.name(), node.path(), node.kind(), node.expandable(),
                                node.sizeBytes(), node.binary(), node.changeStatus(), node.produced()
                        ))
                        .toList()
        );
    }

    @GetMapping("/runs/{runId}/changes")
    public RunChangesResponse runCodeChanges(
            @PathVariable UUID runId,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user
    ) {
        RunCodeChangesResult result = executionQueryUseCase.findRunCodeChanges(runId, user, authorization);
        return new RunChangesResponse(
                result.runId(),
                result.diffBase(),
                result.workspaceReady(),
                result.changes().stream()
                        .map((c) -> new GitChangeResponse(
                                c.repoAlias(), c.path(), c.workspacePath(), c.status(), c.added(), c.removed(), c.binary(), c.produced()))
                        .toList(),
                result.repositories().stream()
                        .map(repository -> new RepositoryChangesResponse(
                                repository.alias(),
                                repository.changes().stream()
                                        .map((c) -> new GitChangeResponse(
                                                c.repoAlias(), c.path(), c.workspacePath(), c.status(),
                                                c.added(), c.removed(), c.binary(), c.produced()))
                                        .toList(),
                                repository.filesChanged(),
                                repository.addedLines(),
                                repository.removedLines()
                        ))
                        .toList(),
                result.filesChanged(),
                result.added(),
                result.removed(),
                result.truncated()
        );
    }

    @GetMapping("/runs/{runId}/diff")
    public RunFileDiffResponse runCodeDiff(
            @PathVariable UUID runId,
            @RequestParam("path") String path,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user
    ) {
        RunFileDiffResult result = executionQueryUseCase.findRunFileDiff(runId, path, user, authorization);
        return new RunFileDiffResponse(
                result.runId(), result.path(), result.diffBase(), result.patch(),
                result.originalContent(), result.modifiedContent(), result.binary(), result.tooLarge()
        );
    }

    @GetMapping("/runs/{runId}/file")
    public RunFileContentResponse runCodeFile(
            @PathVariable UUID runId,
            @RequestParam("path") String path,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user
    ) {
        RunFileContentResult result = executionQueryUseCase.findRunFileContent(runId, path, user, authorization);
        return new RunFileContentResponse(
                result.runId(), result.path(), result.content(), result.sizeBytes(),
                result.binary(), result.tooLarge(), result.language(), result.contentHash()
        );
    }

    @GetMapping("/runs/{runId}/file/raw")
    public org.springframework.http.ResponseEntity<byte[]> runCodeFileRaw(
            @PathVariable UUID runId,
            @RequestParam("path") String path,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user
    ) {
        RunRawFileResult result = executionQueryUseCase.findRunRawFile(runId, path, user, authorization);
        if (result.tooLarge()) {
            throw new ValidationException("File is too large for raw preview: " + result.path());
        }
        return org.springframework.http.ResponseEntity.ok()
                .contentType(org.springframework.http.MediaType.parseMediaType(result.contentType()))
                .body(result.content());
    }

    @PutMapping("/runs/{runId}/file")
    public SaveFileResponse saveRunFile(
            @PathVariable UUID runId,
            @RequestParam("path") String path,
            @RequestBody SaveFileRequest request,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user
    ) {
        if (request == null || request.content() == null) {
            throw new ValidationException("content is required");
        }
        SaveRunFileResult result = executionCommandUseCase.saveRunFile(
                runId, path, request.content(), request.baseHash(), user, authorization);
        return new SaveFileResponse(result.contentHash());
    }

    public record RunCreateRequest(
            @JsonProperty("project_id") UUID projectId,
            @JsonProperty("flow_canonical_name") String flowCanonicalName,
            @JsonProperty("feature_request") String featureRequest,
            @JsonProperty("ai_session_mode") String aiSessionMode,
            @JsonProperty("publish_mode") String publishMode,
            @JsonProperty("gate_mode") String gateMode,
            @JsonProperty("work_branch") String workBranch,
            @JsonProperty("env") Map<String, Object> env,
            @JsonProperty("outbound_hooks") List<RunOutboundHookRequest> outboundHooks,
            @JsonProperty("debug_mode") Boolean debugMode,
            @JsonProperty("repository_aliases") List<String> repositoryAliases,
            @JsonProperty("repository_alias_mapping") Map<String, String> repositoryAliasMapping,
            @JsonProperty("flow_repository_alias") String flowRepositoryAlias,
            @JsonProperty("repository_branch_overrides") Map<String, String> repositoryBranchOverrides,
            @JsonProperty("run_model") String runModel,
            @JsonProperty("confirm_model_replacements") Boolean confirmModelReplacements,
            @JsonProperty("confirmed_model_replacements") List<ConfirmedModelReplacementRequest> confirmedModelReplacements,
            @JsonProperty("user_files") List<UserFileRequest> userFiles,
            @JsonProperty("external_gate_bindings") Map<String, String> externalGateBindings,
            @JsonProperty("expected_draft_resource_version") Long expectedDraftResourceVersion,
            @JsonInclude(JsonInclude.Include.NON_NULL)
            @JsonProperty("model_catalog_confirmation") ModelCatalogConfirmationRequest modelCatalogConfirmation
    ) {
        public RunCreateRequest(
                UUID projectId, String flowCanonicalName, String featureRequest,
                String aiSessionMode, String publishMode, String gateMode, String workBranch,
                Map<String, Object> env, List<RunOutboundHookRequest> outboundHooks, Boolean debugMode,
                List<String> repositoryAliases, Map<String, String> repositoryAliasMapping,
                String flowRepositoryAlias, Map<String, String> repositoryBranchOverrides,
                String runModel, Boolean confirmModelReplacements,
                List<ConfirmedModelReplacementRequest> confirmedModelReplacements,
                List<UserFileRequest> userFiles, Map<String, String> externalGateBindings,
                Long expectedDraftResourceVersion
        ) {
            this(projectId, flowCanonicalName, featureRequest, aiSessionMode, publishMode, gateMode,
                    workBranch, env, outboundHooks, debugMode, repositoryAliases, repositoryAliasMapping,
                    flowRepositoryAlias, repositoryBranchOverrides, runModel, confirmModelReplacements,
                    confirmedModelReplacements, userFiles, externalGateBindings, expectedDraftResourceVersion, null);
        }

        public RunCreateRequest(
                UUID projectId, String flowCanonicalName, String featureRequest,
                String aiSessionMode, String publishMode, String gateMode, String workBranch,
                Map<String, Object> env, List<RunOutboundHookRequest> outboundHooks, Boolean debugMode,
                List<String> repositoryAliases, Map<String, String> repositoryAliasMapping,
                String flowRepositoryAlias, Map<String, String> repositoryBranchOverrides,
                String runModel, Boolean confirmModelReplacements,
                List<ConfirmedModelReplacementRequest> confirmedModelReplacements,
                List<UserFileRequest> userFiles, Map<String, String> externalGateBindings
        ) {
            this(projectId, flowCanonicalName, featureRequest, aiSessionMode, publishMode, gateMode,
                    workBranch, env, outboundHooks, debugMode, repositoryAliases, repositoryAliasMapping,
                    flowRepositoryAlias, repositoryBranchOverrides, runModel, confirmModelReplacements,
                    confirmedModelReplacements, userFiles, externalGateBindings, null);
        }
        public RunCreateRequest(
                UUID projectId,
                String flowCanonicalName,
                String featureRequest,
                String aiSessionMode,
                String publishMode,
                String gateMode,
                String workBranch,
                Map<String, Object> env,
                List<RunOutboundHookRequest> outboundHooks,
                Boolean debugMode,
                List<String> repositoryAliases,
                Map<String, String> repositoryAliasMapping,
                String flowRepositoryAlias,
                Map<String, String> repositoryBranchOverrides,
                String runModel,
                Boolean confirmModelReplacements
        ) {
            this(projectId, flowCanonicalName, featureRequest, aiSessionMode, publishMode, gateMode,
                    workBranch, env, outboundHooks, debugMode, repositoryAliases,
                    repositoryAliasMapping, flowRepositoryAlias, repositoryBranchOverrides, runModel,
                    confirmModelReplacements, List.of(), List.of(), Map.of());
        }

        public RunCreateRequest(
                UUID projectId,
                String flowCanonicalName,
                String featureRequest,
                String aiSessionMode,
                String publishMode,
                String gateMode,
                String workBranch,
                Map<String, Object> env,
                List<RunOutboundHookRequest> outboundHooks,
                Boolean debugMode,
                List<String> repositoryAliases,
                Map<String, String> repositoryAliasMapping,
                String flowRepositoryAlias,
                Map<String, String> repositoryBranchOverrides,
                String runModel,
                Boolean confirmModelReplacements,
                List<ConfirmedModelReplacementRequest> confirmedModelReplacements,
                List<UserFileRequest> userFiles
        ) {
            this(projectId, flowCanonicalName, featureRequest, aiSessionMode, publishMode, gateMode,
                    workBranch, env, outboundHooks, debugMode, repositoryAliases,
                    repositoryAliasMapping, flowRepositoryAlias, repositoryBranchOverrides, runModel,
                    confirmModelReplacements, confirmedModelReplacements, userFiles, Map.of());
        }


        public RunCreateRequest(
                UUID projectId,
                String flowCanonicalName,
                String featureRequest,
                String aiSessionMode,
                String publishMode,
                String gateMode,
                String workBranch,
                Map<String, Object> env,
                List<RunOutboundHookRequest> outboundHooks,
                Boolean debugMode,
                List<String> repositoryAliases,
                Map<String, String> repositoryAliasMapping,
                String flowRepositoryAlias,
                Map<String, String> repositoryBranchOverrides
        ) {
            this(projectId, flowCanonicalName, featureRequest, aiSessionMode, publishMode, gateMode,
                    workBranch, env, outboundHooks, debugMode, repositoryAliases,
                    repositoryAliasMapping, flowRepositoryAlias, repositoryBranchOverrides, null, false, List.of(),
                    List.of(), Map.of());
        }
    }

    public record ProjectRunCreateRequest(
            @JsonProperty("flow_canonical_name") String flowCanonicalName,
            @JsonProperty("feature_request") String featureRequest,
            @JsonProperty("ai_session_mode") String aiSessionMode,
            @JsonProperty("publish_mode") String publishMode,
            @JsonProperty("gate_mode") String gateMode,
            @JsonProperty("work_branch") String workBranch,
            @JsonProperty("env") Map<String, Object> env,
            @JsonProperty("outbound_hooks") List<RunOutboundHookRequest> outboundHooks,
            @JsonProperty("debug_mode") Boolean debugMode,
            @JsonProperty("repository_aliases") List<String> repositoryAliases,
            @JsonProperty("repository_alias_mapping") Map<String, String> repositoryAliasMapping,
            @JsonProperty("flow_repository_alias") String flowRepositoryAlias,
            @JsonProperty("repository_branch_overrides") Map<String, String> repositoryBranchOverrides,
            @JsonProperty("run_model") String runModel,
            @JsonProperty("confirm_model_replacements") Boolean confirmModelReplacements,
            @JsonProperty("confirmed_model_replacements") List<ConfirmedModelReplacementRequest> confirmedModelReplacements,
            @JsonProperty("user_files") List<UserFileRequest> userFiles,
            @JsonProperty("external_gate_bindings") Map<String, String> externalGateBindings,
            @JsonInclude(JsonInclude.Include.NON_NULL)
            @JsonProperty("model_catalog_confirmation") ModelCatalogConfirmationRequest modelCatalogConfirmation
    ) {
        public ProjectRunCreateRequest(
                String flowCanonicalName, String featureRequest, String aiSessionMode, String publishMode,
                String gateMode, String workBranch, Map<String, Object> env, List<RunOutboundHookRequest> outboundHooks,
                Boolean debugMode, List<String> repositoryAliases, Map<String, String> repositoryAliasMapping,
                String flowRepositoryAlias, Map<String, String> repositoryBranchOverrides,
                String runModel, Boolean confirmModelReplacements,
                List<ConfirmedModelReplacementRequest> confirmedModelReplacements,
                List<UserFileRequest> userFiles, Map<String, String> externalGateBindings
        ) {
            this(flowCanonicalName, featureRequest, aiSessionMode, publishMode, gateMode, workBranch, env,
                    outboundHooks, debugMode, repositoryAliases, repositoryAliasMapping, flowRepositoryAlias,
                    repositoryBranchOverrides, runModel, confirmModelReplacements,
                    confirmedModelReplacements, userFiles, externalGateBindings, null);
        }

        public ProjectRunCreateRequest(
                String flowCanonicalName,
                String featureRequest,
                String aiSessionMode,
                String publishMode,
                String gateMode,
                String workBranch,
                Map<String, Object> env,
                List<RunOutboundHookRequest> outboundHooks,
                Boolean debugMode,
                List<String> repositoryAliases,
                Map<String, String> repositoryAliasMapping,
                String flowRepositoryAlias,
                Map<String, String> repositoryBranchOverrides,
                String runModel,
                Boolean confirmModelReplacements
        ) {
            this(flowCanonicalName, featureRequest, aiSessionMode, publishMode, gateMode, workBranch,
                    env, outboundHooks, debugMode, repositoryAliases,
                    repositoryAliasMapping, flowRepositoryAlias, repositoryBranchOverrides, runModel,
                    confirmModelReplacements, List.of(), List.of(), Map.of());
        }

        public ProjectRunCreateRequest(
                String flowCanonicalName,
                String featureRequest,
                String aiSessionMode,
                String publishMode,
                String gateMode,
                String workBranch,
                Map<String, Object> env,
                List<RunOutboundHookRequest> outboundHooks,
                Boolean debugMode,
                List<String> repositoryAliases,
                Map<String, String> repositoryAliasMapping,
                String flowRepositoryAlias,
                Map<String, String> repositoryBranchOverrides
        ) {
            this(flowCanonicalName, featureRequest, aiSessionMode, publishMode, gateMode, workBranch,
                    env, outboundHooks, debugMode, repositoryAliases,
                    repositoryAliasMapping, flowRepositoryAlias, repositoryBranchOverrides, null, false, List.of(),
                    List.of(), Map.of());
        }
    }

    private List<RunResponse> toRunResponses(List<RunEntity> runs, User user) {
        Map<UUID, AuthorizationService.ProjectTeamRef> teamRefsByProjectId = authorizationService.resolveProjectTeamRefs(
                runs.stream().map(RunEntity::getProjectId).toList()
        );
        Map<UUID, GateInstanceEntity> currentGateByRunId = executionQueryUseCase.findCurrentGates(
                runs.stream().map(RunEntity::getId).toList()
        );
        boolean includeAcpProcessMetadata = authorizationService.isPlatformOperator(user);
        return runs.stream()
                .map((run) -> {
                    var team = teamRefsByProjectId.getOrDefault(run.getProjectId(), AuthorizationService.ProjectTeamRef.empty());
                    List<RunRepositoryEntity> repositories = executionQueryUseCase.findRunRepositories(run.getId());
                    return mapper.toRunResponse(
                            run,
                            currentGateByRunId.get(run.getId()),
                            team.teamId(),
                            team.teamName(),
                            repositories,
                            executionQueryUseCase.retryableNodeErrorCodes(),
                            includeAcpProcessMetadata,
                            executionQueryUseCase.failureSnapshotAvailabilityForResponse(run, repositories, null, false)
                    );
                })
                .toList();
    }

    private RunCreateRequest toRunCreateRequest(UUID projectId, ProjectRunCreateRequest request) {
        if (request == null) {
            return null;
        }
        return new RunCreateRequest(
                projectId,
                request.flowCanonicalName(),
                request.featureRequest(),
                request.aiSessionMode(),
                request.publishMode(),
                request.gateMode(),
                request.workBranch(),
                request.env(),
                request.outboundHooks(),
                request.debugMode(),
                request.repositoryAliases(),
                request.repositoryAliasMapping(),
                request.flowRepositoryAlias(),
                request.repositoryBranchOverrides(),
                request.runModel(),
                request.confirmModelReplacements(),
                request.confirmedModelReplacements(),
                request.userFiles(),
                request.externalGateBindings(),
                null,
                request.modelCatalogConfirmation()
        );
    }

    public record UserFileRequest(
            @JsonProperty("name") String name,
            @JsonProperty("content_base64") String contentBase64
    ) {}

    public record RunOutboundHookRequest(
            @JsonProperty("hook_id") UUID hookId
    ) {}

    public record ConfirmedModelReplacementRequest(
            @JsonProperty("node_id") String nodeId,
            @JsonProperty("configured_model") String configuredModel,
            @JsonProperty("effective_model") String effectiveModel
    ) {}

    public record RunModelPreflightRequest(
            @JsonProperty("project_id") UUID projectId,
            @JsonProperty("flow_canonical_name") String flowCanonicalName,
            @JsonProperty("selected_model") String selectedModel,
            @JsonProperty("debug_mode") Boolean debugMode
    ) {
        public RunModelPreflightRequest(UUID projectId, String flowCanonicalName, String selectedModel) {
            this(projectId, flowCanonicalName, selectedModel, false);
        }
    }

    public record RunModelPreflightResponse(
            @JsonProperty("available_models") List<RunModelResponse> availableModels,
            @JsonProperty("selected_model") String selectedModel,
            @JsonProperty("defaulted_node_ids") List<String> defaultedNodeIds,
            @JsonProperty("unavailable_model_nodes") List<UnavailableModelNodeResponse> unavailableModelNodes,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            @JsonProperty("catalog") ModelCatalogVersionResponse catalog
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ModelCatalogConfirmationRequest(
            @JsonProperty("schema_version") int schemaVersion,
            @JsonProperty("profile_key") String profileKey,
            @JsonProperty("catalog_revision") long catalogRevision
    ) {}

    public record ModelCatalogVersionResponse(
            @JsonProperty("schema_version") int schemaVersion,
            @JsonProperty("profile_key") String profileKey,
            @JsonProperty("execution_profile_key") String executionProfileKey,
            @JsonProperty("profile_revision") String profileRevision,
            @JsonProperty("catalog_revision") long catalogRevision
    ) {}

    public record RunModelResponse(
            @JsonProperty("model_id") String modelId,
            @JsonProperty("name") String name,
            @JsonProperty("description") String description
    ) {}

    public record UnavailableModelNodeResponse(
            @JsonProperty("node_id") String nodeId,
            @JsonProperty("configured_model") String configuredModel,
            @JsonProperty("effective_model") String effectiveModel
    ) {}

    public record RunPurgeRequest(
            @JsonProperty("delete_before") Instant deleteBefore,
            @JsonProperty("dry_run") Boolean dryRun,
            @JsonProperty("include_benchmark_runs") Boolean includeBenchmarkRuns
    ) {}

    public record RunCreateResponse(
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("status") String status,
            @JsonProperty("flow_canonical_name") String flowCanonicalName,
            @JsonProperty("ai_session_mode") String aiSessionMode,
            @JsonProperty("run_session_id") String runSessionId,
            @JsonProperty("resource_version") long resourceVersion,
            @JsonProperty("warnings") Object warnings,
            @JsonProperty("model_resolution") Object modelResolution
    ) {}

    public record RunLaunchParamsResponse(
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("project_id") UUID projectId,
            @JsonProperty("flow_canonical_name") String flowCanonicalName,
            @JsonProperty("flow_id") String flowId,
            @JsonProperty("feature_request") String featureRequest,
            @JsonProperty("ai_session_mode") String aiSessionMode,
            @JsonProperty("publish_mode") String publishMode,
            @JsonProperty("gate_mode") String gateMode,
            @JsonProperty("debug_mode") boolean debugMode,
            @JsonProperty("env") Map<String, Object> env,
            @JsonProperty("outbound_hooks") List<UUID> outboundHooks,
            @JsonProperty("repository_aliases") List<String> repositoryAliases,
            @JsonProperty("flow_repository_alias") String flowRepositoryAlias,
            @JsonProperty("repository_branch_overrides") Map<String, String> repositoryBranchOverrides,
            @JsonProperty("repository_alias_mapping") Map<String, String> repositoryAliasMapping,
            @JsonProperty("run_model") String runModel,
            @JsonProperty("external_gate_bindings") Map<String, String> externalGateBindings,
            @JsonProperty("user_files") List<String> userFiles
    ) {}

    public record RunListCountResponse(
            @JsonProperty("count") long count,
            @JsonProperty("by_status") Map<String, Long> byStatus
    ) {}

    public record RunPurgeResponse(
            @JsonProperty("candidate_run_count") int candidateRunCount,
            @JsonProperty("workspace_directory_count") int workspaceDirectoryCount,
            @JsonProperty("protected_run_count") int protectedRunCount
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
        private static WorkerMeasurement from(WorkerObservation<?> observation) {
            return new WorkerMeasurement(observation.workerId(), observation.incarnationId(), observation.capturedAt());
        }
    }

    public record WorkspaceCleanupLogEntryResponse(
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("run_status") String runStatus,
            @JsonProperty("size_bytes") long sizeBytes,
            @JsonProperty("reason") String reason,
            @JsonProperty("cleaned_at") Instant cleanedAt,
            @JsonProperty("triggered_by") String triggeredBy
    ) {}

    public record DiskSpaceResponse(
            @JsonProperty("free_bytes") long freeBytes,
            @JsonProperty("total_bytes") long totalBytes
    ) {}

    public record ServerStateWorkersResponse(
            @JsonProperty("selection_required") boolean selectionRequired,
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
            @JsonProperty("queued_runs") @JsonInclude(JsonInclude.Include.NON_NULL) Long queuedRuns,
            @JsonProperty("running_runs") @JsonInclude(JsonInclude.Include.NON_NULL) Long runningRuns,
            @JsonProperty("configured_capacity") @JsonInclude(JsonInclude.Include.NON_NULL) Integer configuredCapacity
    ) {
        private static ServerStateWorkerResponse from(Worker worker, WorkerLoad load) {
            return new ServerStateWorkerResponse(worker.workerId(), worker.incarnationId(), worker.online(),
                    worker.state(), worker.shutdownState(), worker.workspaceRoot(), worker.settingsAppliedRevision(),
                    load == null ? null : load.queuedRuns(), load == null ? null : load.runningRuns(),
                    load == null ? null : load.configuredCapacity());
        }
    }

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

    public record RunResponse(
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("project_id") UUID projectId,
            @JsonProperty("team_id") UUID teamId,
            @JsonProperty("team_name") String teamName,
            @JsonProperty("target_branch") String targetBranch,
            @JsonProperty("work_branch") String workBranch,
            @JsonProperty("publish_mode") String publishMode,
            @JsonProperty("publish_status") String publishStatus,
            @JsonProperty("publish_error_step") String publishErrorStep,
            @JsonProperty("flow_canonical_name") String flowCanonicalName,
            @JsonProperty("launch_source") String launchSource,
            @JsonProperty("ai_session_mode") String aiSessionMode,
            @JsonProperty("run_session_id") String runSessionId,
            @JsonProperty("acp_process_status") String acpProcessStatus,
            @JsonProperty("acp_process_started_at") Instant acpProcessStartedAt,
            @JsonProperty("acp_process_last_seen_at") Instant acpProcessLastSeenAt,
            @JsonProperty("acp_process_command") String acpProcessCommand,
            @JsonProperty("acp_process_pid") Long acpProcessPid,
            @JsonProperty("status") String status,
            @JsonProperty("current_node_id") String currentNodeId,
            @JsonInclude(JsonInclude.Include.NON_NULL) @JsonProperty("queued_gate_id") UUID queuedGateId,
            @JsonInclude(JsonInclude.Include.NON_NULL) @JsonProperty("queued_reason") String queuedReason,
            @JsonProperty("feature_request") String featureRequest,
            @JsonProperty("workspace_root") String workspaceRoot,
            @JsonProperty("worker_id") @JsonInclude(JsonInclude.Include.ALWAYS) String workerId,
            @JsonProperty("error_code") String errorCode,
            @JsonProperty("error_message") String errorMessage,
            @JsonProperty("created_by") String createdBy,
            @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("started_at") Instant startedAt,
            @JsonProperty("finished_at") Instant finishedAt,
            @JsonProperty("resource_version") long resourceVersion,
            @JsonProperty("current_gate") GateSummaryResponse currentGate,
            @JsonProperty("debug_mode") boolean debugMode,
            @JsonProperty("flow_snapshot") Object flowSnapshot,
            @JsonProperty("model_resolution") Object modelResolution,
            @JsonProperty("token_usage") Object tokenUsage,
            @JsonProperty("mcp_warnings") Object mcpWarnings,
            @JsonProperty("retryable_node_error_codes") List<String> retryableNodeErrorCodes,
            @JsonProperty("repositories") List<RunRepositoryResponse> repositories,
            @JsonProperty("user_files") List<String> userFiles,
            @JsonProperty("cleared_at") Instant clearedAt,
            @JsonInclude(JsonInclude.Include.ALWAYS)
            @JsonProperty("failure_snapshot_available") Boolean failureSnapshotAvailable
    ) {
        static RunResponse from(RunEntity run, GateSummaryResponse currentGate) {
            return from(run, currentGate, null, null, null, null, null, List.of(), List.of(), List.of(), false, List.of(), false, null);
        }

        static RunResponse from(RunEntity run, GateSummaryResponse currentGate, Object flowSnapshot) {
            return from(run, currentGate, flowSnapshot, null, null, null, null, List.of(), List.of(), List.of(), false, List.of(), false, null);
        }

        static RunResponse from(
                RunEntity run,
                GateSummaryResponse currentGate,
                Object flowSnapshot,
                Object tokenUsage,
                UUID teamId,
                String teamName
        ) {
            return from(run, currentGate, flowSnapshot, null, tokenUsage, teamId, teamName, List.of(), List.of(), List.of(), false, List.of(), false, null);
        }

        static RunResponse from(
                RunEntity run,
                GateSummaryResponse currentGate,
                Object flowSnapshot,
                Object modelResolution,
                Object tokenUsage,
                UUID teamId,
                String teamName,
                List<RunRepositoryResponse> repositories,
                Object mcpWarnings,
                List<String> retryableNodeErrorCodes,
                boolean includeAcpProcessMetadata,
                List<String> userFiles,
                Boolean failureSnapshotAvailable,
                String workerId
        ) {
            return new RunResponse(
                    run.getId(),
                    run.getProjectId(),
                    teamId,
                    teamName,
                    run.getTargetBranch(),
                    run.getWorkBranch(),
                    run.getPublishMode() == null ? null : run.getPublishMode().name().toLowerCase(),
                    run.getPublishStatus() == null ? null : run.getPublishStatus().name().toLowerCase(),
                    run.getPublishErrorStep(),
                    run.getFlowCanonicalName(),
                    run.getLaunchSource() == null ? null : run.getLaunchSource().apiValue(),
                    run.getAiSessionMode() == null ? null : run.getAiSessionMode().apiValue(),
                    run.getRunSessionId(),
                    includeAcpProcessMetadata && run.getAcpProcessStatus() != null
                            ? run.getAcpProcessStatus().name().toLowerCase()
                            : null,
                    includeAcpProcessMetadata ? run.getAcpProcessStartedAt() : null,
                    includeAcpProcessMetadata ? run.getAcpProcessLastSeenAt() : null,
                    includeAcpProcessMetadata ? run.getAcpProcessCommand() : null,
                    includeAcpProcessMetadata ? run.getAcpProcessPid() : null,
                    run.getStatus().name().toLowerCase(),
                    run.getCurrentNodeId(),
                    run.getQueuedGateId(),
                    run.getQueuedGateId() == null ? null : run.getQueuedReason(),
                    run.getFeatureRequest(),
                    run.getWorkspaceRoot(),
                    workerId,
                    run.getErrorCode(),
                    run.getErrorMessage(),
                    run.getCreatedBy(),
                    run.getCreatedAt(),
                    run.getStartedAt(),
                    run.getFinishedAt(),
                    run.getResourceVersion(),
                    currentGate,
                    run.isDebugMode(),
                    flowSnapshot,
                    modelResolution,
                    tokenUsage,
                    mcpWarnings == null ? List.of() : mcpWarnings,
                    retryableNodeErrorCodes == null ? List.of() : retryableNodeErrorCodes,
                    repositories == null ? List.of() : repositories,
                    userFiles == null ? List.of() : userFiles,
                    run.getClearedAt(),
                    failureSnapshotAvailable
            );
        }
    }

    public record RunRepositoryResponse(
            @JsonProperty("alias") String alias,
            @JsonProperty("repo_url") String repoUrl,
            @JsonProperty("target_branch") String targetBranch,
            @JsonProperty("work_branch") String workBranch,
            @JsonProperty("base_head_sha") String baseHeadSha,
            @JsonProperty("publish_status") String publishStatus,
            @JsonProperty("push_status") String pushStatus,
            @JsonProperty("pr_status") String prStatus,
            @JsonProperty("publish_commit_sha") String publishCommitSha,
            @JsonProperty("pr_url") String prUrl,
            @JsonProperty("pr_number") Integer prNumber
    ) {
        static RunRepositoryResponse from(RunRepositoryEntity repository) {
            return new RunRepositoryResponse(
                    repository.getAlias(),
                    repository.getRepoUrl(),
                    repository.getTargetBranch(),
                    repository.getWorkBranch(),
                    repository.getBaseHeadSha(),
                    repository.getPublishStatus() == null ? null : repository.getPublishStatus().name().toLowerCase(),
                    repository.getPushStatus() == null ? null : repository.getPushStatus().name().toLowerCase(),
                    repository.getPrStatus() == null ? null : repository.getPrStatus().name().toLowerCase(),
                    repository.getPublishCommitSha(),
                    repository.getPrUrl(),
                    repository.getPrNumber()
            );
        }
    }

    public record NodeExecutionResponse(
            @JsonProperty("node_execution_id") UUID nodeExecutionId,
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("node_id") String nodeId,
            @JsonProperty("node_kind") String nodeKind,
            @JsonProperty("attempt_no") int attemptNo,
            @JsonProperty("status") String status,
            @JsonProperty("started_at") Instant startedAt,
            @JsonProperty("finished_at") Instant finishedAt,
            @JsonProperty("error_code") String errorCode,
            @JsonProperty("error_message") String errorMessage,
            @JsonProperty("pre_attempt_sha") String preAttemptSha,
            @JsonProperty("checkpoint_ref") String checkpointRef,
            @JsonProperty("pre_attempt_created_at") Instant preAttemptCreatedAt,
            @JsonProperty("agent_session_id") String agentSessionId,
            @JsonProperty("requested_model") String requestedModel,
            @JsonProperty("effective_model") String effectiveModel,
            @JsonProperty("step_summary_json") String stepSummaryJson,
            @JsonProperty("token_usage") Object tokenUsage,
            @JsonProperty("resource_version") long resourceVersion
    ) {
        static NodeExecutionResponse from(ru.hgd.sdlc.domain.execution.NodeExecutionEntity execution, Object tokenUsage) {
            return new NodeExecutionResponse(
                    execution.getId(),
                    execution.getRunId(),
                    execution.getNodeId(),
                    execution.getNodeKind(),
                    execution.getAttemptNo(),
                    execution.getStatus().name().toLowerCase(),
                    execution.getStartedAt(),
                    execution.getFinishedAt(),
                    execution.getErrorCode(),
                    execution.getErrorMessage(),
                    execution.getPreAttemptSha(),
                    execution.getCheckpointRef(),
                    execution.getPreAttemptCreatedAt(),
                    execution.getAgentSessionId(),
                    execution.getRequestedModel(),
                    execution.getEffectiveModel(),
                    execution.getStepSummaryJson(),
                    tokenUsage,
                    execution.getResourceVersion()
            );
        }
    }

    public record GateSummaryResponse(
            @JsonProperty("gate_id") UUID gateId,
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("node_execution_id") UUID nodeExecutionId,
            @JsonProperty("node_id") String nodeId,
            @JsonProperty("gate_kind") String gateKind,
            @JsonProperty("status") String status,
            @JsonProperty("assignee_role") String assigneeRole,
            @JsonProperty("payload") Object payload,
            @JsonProperty("opened_at") Instant openedAt,
            @JsonProperty("closed_at") Instant closedAt,
            @JsonProperty("resource_version") long resourceVersion,
            @JsonProperty("chat_conversation_id") UUID chatConversationId,
            @JsonProperty("chat_title") String chatTitle,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            @JsonProperty("latest_command_id") UUID latestCommandId
    ) {}

    public record ArtifactResponse(
            @JsonProperty("artifact_version_id") UUID artifactVersionId,
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("node_id") String nodeId,
            @JsonProperty("artifact_key") String artifactKey,
            @JsonProperty("path") String path,
            @JsonProperty("scope") String scope,
            @JsonProperty("kind") String kind,
            @JsonProperty("checksum") String checksum,
            @JsonProperty("size_bytes") Long sizeBytes,
            @JsonProperty("version_no") int versionNo,
            @JsonProperty("created_at") Instant createdAt
    ) {
        static ArtifactResponse from(ArtifactVersionEntity artifact) {
            return new ArtifactResponse(
                    artifact.getId(),
                    artifact.getRunId(),
                    artifact.getNodeId(),
                    artifact.getArtifactKey(),
                    artifact.getPath(),
                    artifact.getScope().name().toLowerCase(),
                    artifact.getKind().name().toLowerCase(),
                    artifact.getChecksum(),
                    artifact.getSizeBytes(),
                    artifact.getVersionNo(),
                    artifact.getCreatedAt()
            );
        }
    }

    public record AuditQueryResponse(
            @JsonProperty("events") List<AuditEventResponse> events,
            @JsonProperty("next_cursor") Long nextCursor,
            @JsonProperty("has_more") boolean hasMore
    ) {}

    public record AuditCountResponse(
            @JsonProperty("count") long count
    ) {}

    public record AuditEventResponse(
            @JsonProperty("event_id") UUID eventId,
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("node_execution_id") UUID nodeExecutionId,
            @JsonProperty("gate_id") UUID gateId,
            @JsonProperty("sequence_no") long sequenceNo,
            @JsonProperty("event_type") String eventType,
            @JsonProperty("event_time") Instant eventTime,
            @JsonProperty("actor_type") String actorType,
            @JsonProperty("actor_id") String actorId,
            @JsonProperty("payload") Object payload
    ) {}

    public record SubmittedArtifactRequest(
            @JsonProperty("artifact_key") String artifactKey,
            @JsonProperty("path") String path,
            @JsonProperty("scope") String scope,
            @JsonProperty("content_base64") String contentBase64
    ) {}

    public record GateSubmitInputRequest(
            @JsonProperty("expected_gate_version") Long expectedGateVersion,
            @JsonProperty("artifacts") List<SubmittedArtifactRequest> artifacts,
            @JsonProperty("comment") String comment
    ) {}

    public record GateApproveRequest(
            @JsonProperty("expected_gate_version") Long expectedGateVersion,
            @JsonProperty("comment") String comment,
            @JsonProperty("reviewed_artifact_version_ids") List<UUID> reviewedArtifactVersionIds
    ) {}

    public record GateReworkRequest(
            @JsonProperty("expected_gate_version") Long expectedGateVersion,
            @JsonProperty("comment") String comment,
            @JsonProperty("instruction") String instruction,
            @JsonProperty("keep_changes") Boolean keepChanges,
            @JsonProperty("session_policy") String sessionPolicy,
            @JsonProperty("reviewed_artifact_version_ids") List<UUID> reviewedArtifactVersionIds,
            @JsonProperty("review_comments_included") Boolean reviewCommentsIncluded,
            @JsonProperty("expected_discussion_version") String expectedDiscussionVersion,
            @JsonProperty("manual_instruction") String manualInstruction,
            @JsonProperty("selected_message_ids") List<UUID> selectedMessageIds,
            @JsonProperty("selected_review_slot_ids") List<UUID> selectedReviewSlotIds
    ) {
        public GateReworkRequest(Long expectedGateVersion, String comment, String instruction, Boolean keepChanges,
                String sessionPolicy, List<UUID> reviewedArtifactVersionIds) {
            this(expectedGateVersion, comment, instruction, keepChanges, sessionPolicy,
                    reviewedArtifactVersionIds, null, null, null, null, null);
        }
    }

    public record GateTakeoverStartRequest(
            @JsonProperty("expected_gate_version") Long expectedGateVersion,
            @JsonProperty("comment") String comment,
            @JsonProperty("takeover_mode") String takeoverMode
    ) {}

    public record GateTakeoverContinueRequest(
            @JsonProperty("expected_gate_version") Long expectedGateVersion,
            @JsonProperty("comment") String comment,
            @JsonProperty("expected_remote_head_sha") String expectedRemoteHeadSha,
            @JsonProperty("allow_unchanged_takeover") Boolean allowUnchangedTakeover,
            @JsonProperty("completion_mode") String completionMode,
            @JsonProperty("without_approval") Boolean withoutApproval
    ) {}

    public record ArtifactContentResponse(
            @JsonProperty("artifact_version_id") UUID artifactVersionId,
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("artifact_key") String artifactKey,
            @JsonProperty("path") String path,
            @JsonProperty("content") String content
    ) {}

    public record NodeLogResponse(
            @JsonProperty("content") String content,
            @JsonProperty("offset") long offset,
            @JsonProperty("running") boolean running
    ) {}

    public record GateActionResponse(
            @JsonProperty("gate_id") UUID gateId,
            @JsonProperty("status") String status,
            @JsonProperty("resource_version") long resourceVersion,
            @JsonProperty("next_run_status") String nextRunStatus,
            @JsonProperty("transition") String transition,
            @JsonProperty("completion_mode") String completionMode
    ) {
        static GateActionResponse from(
                GateInstanceEntity gate,
                RunEntity run,
                String transition,
                String completionMode
        ) {
            return new GateActionResponse(
                    gate.getId(),
                    gate.getStatus().name().toLowerCase(),
                    gate.getResourceVersion(),
                    run.getStatus().name().toLowerCase(),
                    transition,
                    completionMode
            );
        }
    }

    public record GitChangeResponse(
            @JsonProperty("repo_alias") String repoAlias,
            @JsonProperty("path") String path,
            @JsonProperty("workspace_path") String workspacePath,
            @JsonProperty("status") String status,
            @JsonProperty("added") int added,
            @JsonProperty("removed") int removed,
            @JsonProperty("is_binary") boolean binary,
            @JsonProperty("produced") boolean produced
    ) {}

    public record RepositoryChangesResponse(
            @JsonProperty("alias") String alias,
            @JsonProperty("changes") List<GitChangeResponse> changes,
            @JsonProperty("files_changed") int filesChanged,
            @JsonProperty("added_lines") int addedLines,
            @JsonProperty("removed_lines") int removedLines
    ) {}

    public record GitSummaryResponse(
            @JsonProperty("files_changed") int filesChanged,
            @JsonProperty("added_lines") int addedLines,
            @JsonProperty("removed_lines") int removedLines,
            @JsonProperty("status_label") String statusLabel
    ) {}

    public record RunScopeChangeResponse(
            @JsonProperty("path") String path,
            @JsonProperty("status") String status,
            @JsonProperty("size_bytes") long sizeBytes,
            @JsonProperty("checksum") String checksum
    ) {}

    public record GateChangesResponse(
            @JsonProperty("gate_id") UUID gateId,
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("gate_kind") String gateKind,
            @JsonProperty("gate_status") String gateStatus,
            @JsonProperty("status_label") String statusLabel,
            @JsonProperty("git_changes") List<GitChangeResponse> gitChanges,
            @JsonProperty("repositories") List<RepositoryChangesResponse> repositories,
            @JsonProperty("run_scope_changes") List<RunScopeChangeResponse> runScopeChanges,
            @JsonProperty("git_summary") GitSummaryResponse gitSummary,
            @JsonProperty("focus_file_path") String focusFilePath,
            @JsonProperty("review_base_head_sha") String reviewBaseHeadSha,
            @JsonProperty("review_head_sha") String reviewHeadSha
    ) {}

    public record ArtifactContextResponse(@JsonProperty("workspace_path") String workspacePath,
            @JsonProperty("content_sha256") String contentSha256,
            @JsonProperty("producer_node_id") String producerNodeId,
            @JsonProperty("producer_node_execution_id") UUID producerNodeExecutionId,
            @JsonProperty("producer_attempt_no") Integer producerAttemptNo) {}

    public record GateDiffResponse(
            @JsonProperty("gate_id") UUID gateId,
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("path") String path,
            @JsonProperty("patch") String patch,
            @JsonProperty("original_content") String originalContent,
            @JsonProperty("modified_content") String modifiedContent,
            @JsonProperty("is_binary") boolean binary,
            @JsonProperty("too_large") boolean tooLarge,
            @JsonProperty("is_deleted") boolean deleted,
            @JsonProperty("repository_alias") String repositoryAlias,
            @JsonProperty("file_path") String filePath,
            @JsonProperty("base_sha") String baseSha,
            @JsonProperty("head_sha") String headSha,
            @JsonProperty("is_working_tree") boolean workingTree,
            @JsonProperty("artifact_context") ArtifactContextResponse artifactContext
    ) {}

    public record RunTreeResponse(
            @JsonProperty("workspace_ready") boolean workspaceReady,
            @JsonProperty("path") String path,
            @JsonProperty("nodes") List<RunTreeNodeResponse> nodes
    ) {}

    public record RunTreeNodeResponse(
            @JsonProperty("name") String name,
            @JsonProperty("path") String path,
            @JsonProperty("kind") String kind,
            @JsonProperty("expandable") boolean expandable,
            @JsonProperty("size_bytes") Long sizeBytes,
            @JsonProperty("is_binary") Boolean binary,
            @JsonProperty("change_status") String changeStatus,
            @JsonProperty("produced") boolean produced
    ) {}

    public record RunChangesResponse(
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("diff_base") String diffBase,
            @JsonProperty("workspace_ready") boolean workspaceReady,
            @JsonProperty("changes") List<GitChangeResponse> changes,
            @JsonProperty("repositories") List<RepositoryChangesResponse> repositories,
            @JsonProperty("files_changed") int filesChanged,
            @JsonProperty("added") int added,
            @JsonProperty("removed") int removed,
            @JsonProperty("truncated") boolean truncated
    ) {}

    public record RunFileDiffResponse(
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("path") String path,
            @JsonProperty("diff_base") String diffBase,
            @JsonProperty("patch") String patch,
            @JsonProperty("original_content") String originalContent,
            @JsonProperty("modified_content") String modifiedContent,
            @JsonProperty("is_binary") boolean binary,
            @JsonProperty("too_large") boolean tooLarge
    ) {}

    public record RunFileContentResponse(
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("path") String path,
            @JsonProperty("content") String content,
            @JsonProperty("size_bytes") long sizeBytes,
            @JsonProperty("is_binary") boolean binary,
            @JsonProperty("too_large") boolean tooLarge,
            @JsonProperty("language") String language,
            @JsonProperty("hash") String hash
    ) {}

    public record SaveFileRequest(
            @JsonProperty("content") String content,
            @JsonProperty("base_hash") String baseHash
    ) {}

    public record SaveFileResponse(
            @JsonProperty("hash") String hash
    ) {}

    public record ChatMessageResponse(
            @JsonProperty("id") UUID id,
            @JsonProperty("role") String role,
            @JsonProperty("content") String content,
            @JsonProperty("created_at") Instant createdAt
    ) {}

    public record GateChatModelsResponse(
            @JsonProperty("available_models") List<ModelResponse> availableModels,
            @JsonProperty("current_model_id") String currentModelId,
            @JsonProperty("available_sessions") List<GateChatSessionResponse> availableSessions,
            @JsonProperty("current_session_id") String currentSessionId,
            @JsonInclude(JsonInclude.Include.NON_DEFAULT)
            @JsonProperty("dedicated_session") boolean dedicatedSession
    ) {}

    public record GateChatSessionResponse(
            @JsonProperty("session_id") String sessionId,
            @JsonProperty("node_execution_id") UUID nodeExecutionId,
            @JsonProperty("node_id") String nodeId,
            @JsonProperty("attempt_no") int attemptNo,
            @JsonProperty("started_at") Instant startedAt,
            @JsonProperty("label") String label
    ) {}

    public record ModelResponse(
            @JsonProperty("model_id") String modelId,
            @JsonProperty("name") String name,
            @JsonProperty("description") String description
    ) {}

    public record GateAskRequest(
            @JsonProperty("question") String question,
            @JsonProperty("selected_diff") String selectedDiff,
            @JsonProperty("model") String model,
            @JsonProperty("session_id") String sessionId
    ) {}

    public record AskResponse(
            @JsonProperty("answer") String answer
    ) {}
}
