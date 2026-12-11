package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;
import ru.hgd.sdlc.adapters.rest.runtime.RuntimeController.GateSummaryResponse;
import ru.hgd.sdlc.adapters.rest.runtime.RuntimeController.RunResponse;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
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
import ru.hgd.sdlc.application.serverstate.service.WorkerLiveObservability;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.application.execution.port.in.ExecutionGateReviewUseCase;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.serverstate.WorkerObservation;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import java.util.UUID;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class LegacyRuntimeController {
    private final ExecutionCommandUseCase executionCommandUseCase;
    private final ExecutionQueryUseCase executionQueryUseCase;
    private final RuntimeRestMapper mapper;
    private final AuthorizationService authorizationService;
    private final ObjectMapper objectMapper;
    private final ExecutionGateReviewUseCase gateReviews;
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
