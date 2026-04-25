package ru.hgd.sdlc.runtime.api;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.auth.domain.User;
import ru.hgd.sdlc.common.ConflictException;
import ru.hgd.sdlc.common.ForbiddenException;
import ru.hgd.sdlc.common.NotFoundException;
import ru.hgd.sdlc.common.UnprocessableEntityException;
import ru.hgd.sdlc.common.ValidationException;
import ru.hgd.sdlc.idempotency.application.IdempotencyService;
import ru.hgd.sdlc.runtime.application.command.ApproveGateCommand;
import ru.hgd.sdlc.runtime.application.command.CreateRunCommand;
import ru.hgd.sdlc.runtime.application.command.ReworkGateCommand;
import ru.hgd.sdlc.runtime.application.command.SubmitInputCommand;
import ru.hgd.sdlc.runtime.application.command.SubmittedArtifact;
import ru.hgd.sdlc.runtime.application.dto.ArtifactContentResult;
import ru.hgd.sdlc.runtime.application.dto.AuditQueryResult;
import ru.hgd.sdlc.runtime.application.dto.GateActionResult;
import ru.hgd.sdlc.runtime.application.dto.GateAskResult;
import ru.hgd.sdlc.runtime.application.dto.GateChangesResult;
import ru.hgd.sdlc.runtime.application.dto.GateDiffResult;
import ru.hgd.sdlc.runtime.application.dto.NodeLogResult;
import ru.hgd.sdlc.runtime.application.service.RuntimeCommandService;
import ru.hgd.sdlc.runtime.application.service.RuntimeQueryService;
import ru.hgd.sdlc.runtime.domain.ArtifactVersionEntity;
import ru.hgd.sdlc.runtime.domain.AuditEventEntity;
import ru.hgd.sdlc.runtime.domain.GateInstanceEntity;
import ru.hgd.sdlc.runtime.domain.RunEntity;

@RestController
@RequestMapping("/api")
public class RuntimeController {
    private final RuntimeCommandService runtimeCommandService;
    private final RuntimeQueryService runtimeQueryService;
    private final IdempotencyService idempotencyService;
    private final ObjectMapper objectMapper;

    public RuntimeController(
            RuntimeCommandService runtimeCommandService,
            RuntimeQueryService runtimeQueryService,
            IdempotencyService idempotencyService,
            ObjectMapper objectMapper
    ) {
        this.runtimeCommandService = runtimeCommandService;
        this.runtimeQueryService = runtimeQueryService;
        this.idempotencyService = idempotencyService;
        this.objectMapper = objectMapper;
    }

    @PostMapping("/runs")
    public ResponseEntity<RunCreateResponse> createRun(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody RunCreateRequest request,
            @AuthenticationPrincipal User user
    ) {
        if (request == null) {
            throw new ValidationException("Request body is required");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("request", request);
        payload.put("user", user == null ? null : user.getUsername());
        String requestHash = idempotencyService.hashPayload(payload);

        RunCreateResponse response = idempotencyService.execute(
                idempotencyKey,
                "runs.create",
                requestHash,
                RunCreateResponse.class,
                () -> {
                    RunEntity run = runtimeCommandService.createRun(
                            new CreateRunCommand(
                                    request.projectId(),
                                    request.targetBranch(),
                                    request.flowCanonicalName(),
                                    request.featureRequest(),
                                    request.aiSessionMode(),
                                    request.publishMode(),
                                    request.workBranch(),
                                    request.prCommitStrategy(),
                                    request.debugMode()
                            ),
                            user
                    );
                    RunCreateResponse created = new RunCreateResponse(
                            run.getId(),
                            run.getStatus().name().toLowerCase(),
                            run.getFlowCanonicalName(),
                            run.getAiSessionMode() == null ? null : run.getAiSessionMode().apiValue(),
                            run.getRunSessionId(),
                            run.getResourceVersion()
                    );
                    if (TransactionSynchronizationManager.isSynchronizationActive()) {
                        UUID createdRunId = run.getId();
                        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                            @Override
                            public void afterCommit() {
                                runtimeCommandService.dispatchStartRun(createdRunId);
                            }
                        });
                    } else {
                        runtimeCommandService.dispatchStartRun(run.getId());
                    }
                    return created;
                }
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @GetMapping("/runs/{runId}")
    public RunResponse getRun(@PathVariable UUID runId) {
        RunEntity run = runtimeQueryService.findRun(runId);
        GateSummaryResponse currentGate = runtimeQueryService.findCurrentGate(runId).map(this::toGateSummary).orElse(null);
        return RunResponse.from(run, currentGate, parseJson(run.getFlowSnapshotJson()));
    }

    @GetMapping("/runs")
    public List<RunResponse> listRuns(@RequestParam(name = "limit", defaultValue = "20") int limit) {
        return runtimeQueryService.findRuns(limit).stream()
                .map((run) -> RunResponse.from(
                        run,
                        runtimeQueryService.findCurrentGate(run.getId()).map(this::toGateSummary).orElse(null)
                ))
                .toList();
    }

    @GetMapping("/runs/debug")
    public List<RunResponse> listDebugRuns(
            @RequestParam String canonicalName,
            @RequestParam(name = "limit", defaultValue = "50") int limit
    ) {
        return runtimeQueryService.findDebugRuns(canonicalName, limit).stream()
                .map(run -> RunResponse.from(
                        run,
                        runtimeQueryService.findCurrentGate(run.getId()).map(this::toGateSummary).orElse(null)
                ))
                .toList();
    }

    @PostMapping("/runs/{runId}/resume")
    public RunResponse resumeRun(@PathVariable UUID runId) {
        RunEntity run = runtimeCommandService.resumeRun(runId);
        GateSummaryResponse currentGate = runtimeQueryService.findCurrentGate(runId).map(this::toGateSummary).orElse(null);
        return RunResponse.from(run, currentGate);
    }

    @PostMapping("/runs/{runId}/cancel")
    public RunResponse cancelRun(@PathVariable UUID runId, @AuthenticationPrincipal User user) {
        RunEntity run = runtimeCommandService.cancelRun(runId, user);
        GateSummaryResponse currentGate = runtimeQueryService.findCurrentGate(runId).map(this::toGateSummary).orElse(null);
        return RunResponse.from(run, currentGate);
    }

    @PostMapping("/runs/{runId}/retry")
    public RunResponse retryRun(@PathVariable UUID runId, @AuthenticationPrincipal User user) {
        RunEntity run = runtimeCommandService.retryRun(runId, user);
        runtimeCommandService.dispatchProcessRunStep(runId);
        GateSummaryResponse currentGate = runtimeQueryService.findCurrentGate(runId).map(this::toGateSummary).orElse(null);
        return RunResponse.from(run, currentGate);
    }

    @PostMapping("/runs/{runId}/give-up")
    public RunResponse giveUpRun(@PathVariable UUID runId, @AuthenticationPrincipal User user) {
        RunEntity run = runtimeCommandService.giveUpRun(runId, user);
        runtimeCommandService.dispatchProcessRunStep(runId);
        GateSummaryResponse currentGate = runtimeQueryService.findCurrentGate(runId).map(this::toGateSummary).orElse(null);
        return RunResponse.from(run, currentGate);
    }

    @PostMapping("/runs/{runId}/publish/retry")
    public RunResponse retryPublish(@PathVariable UUID runId, @AuthenticationPrincipal User user) {
        RunEntity run = runtimeCommandService.retryPublish(runId, user);
        GateSummaryResponse currentGate = runtimeQueryService.findCurrentGate(runId).map(this::toGateSummary).orElse(null);
        return RunResponse.from(run, currentGate);
    }

    @GetMapping("/runs/{runId}/nodes")
    public List<NodeExecutionResponse> listNodes(@PathVariable UUID runId) {
        return runtimeQueryService.findNodeExecutions(runId).stream().map(NodeExecutionResponse::from).toList();
    }

    @GetMapping("/runs/{runId}/artifacts")
    public List<ArtifactResponse> listArtifacts(@PathVariable UUID runId) {
        return runtimeQueryService.findArtifacts(runId).stream().map(ArtifactResponse::from).toList();
    }

    @GetMapping("/runs/{runId}/artifacts/{artifactVersionId}/content")
    public ArtifactContentResponse getArtifactContent(
            @PathVariable UUID runId,
            @PathVariable UUID artifactVersionId
    ) {
        ArtifactContentResult result = runtimeQueryService.findArtifactContent(runId, artifactVersionId);
        return new ArtifactContentResponse(
                result.artifact().getId(),
                result.artifact().getRunId(),
                result.artifact().getArtifactKey(),
                result.artifact().getPath(),
                result.content()
        );
    }

    @GetMapping("/runs/{runId}/gates")
    public List<GateSummaryResponse> listGates(@PathVariable UUID runId) {
        return runtimeQueryService.findGatesByRunId(runId).stream()
                .map(this::toGateSummary).toList();
    }

    @GetMapping("/runs/{runId}/gates/current")
    public GateSummaryResponse currentGate(@PathVariable UUID runId) {
        return runtimeQueryService.findCurrentGate(runId)
                .map(this::toGateSummary)
                .orElse(null);
    }

    @GetMapping("/gates/inbox")
    public List<GateSummaryResponse> gateInbox(@AuthenticationPrincipal User user) {
        return runtimeQueryService.findGateInbox(user).stream().map(this::toGateSummary).toList();
    }

    @PostMapping("/gates/{gateId}/submit-input")
    public GateActionResponse submitInput(
            @PathVariable UUID gateId,
            @RequestBody GateSubmitInputRequest request,
            @AuthenticationPrincipal User user
    ) {
        GateActionResult result = runtimeCommandService.submitInput(
                gateId,
                new SubmitInputCommand(
                        request.expectedGateVersion(),
                        request.artifacts() == null ? List.of() : request.artifacts().stream()
                                .map((artifact) -> new SubmittedArtifact(
                                        artifact.artifactKey(),
                                        artifact.path(),
                                        artifact.scope(),
                                        artifact.contentBase64()
                                ))
                                .toList(),
                        request.comment()
                ),
                user
        );
        runtimeCommandService.dispatchProcessRunStep(result.run().getId());
        return GateActionResponse.from(result.gate(), result.run(), "on_submit");
    }

    @PostMapping("/gates/{gateId}/approve")
    public GateActionResponse approveGate(
            @PathVariable UUID gateId,
            @RequestBody GateApproveRequest request,
            @AuthenticationPrincipal User user
    ) {
        GateActionResult result = runtimeCommandService.approveGate(
                gateId,
                new ApproveGateCommand(
                        request.expectedGateVersion(),
                        request.comment(),
                        request.reviewedArtifactVersionIds()
                ),
                user
        );
        runtimeCommandService.dispatchProcessRunStep(result.run().getId());
        return GateActionResponse.from(result.gate(), result.run(), "on_approve");
    }

    @PostMapping("/gates/{gateId}/request-rework")
    public GateActionResponse requestRework(
            @PathVariable UUID gateId,
            @RequestBody GateReworkRequest request,
            @AuthenticationPrincipal User user
    ) {
        GateActionResult result = runtimeCommandService.requestRework(
                gateId,
                new ReworkGateCommand(
                        request.expectedGateVersion(),
                        request.comment(),
                        request.instruction(),
                        request.keepChanges(),
                        request.sessionPolicy(),
                        request.reviewedArtifactVersionIds()
                ),
                user
        );
        runtimeCommandService.dispatchProcessRunStep(result.run().getId());
        return GateActionResponse.from(result.gate(), result.run(), "on_rework");
    }

    @GetMapping("/gates/{gateId}/changes")
    public GateChangesResponse gateChanges(
            @PathVariable UUID gateId,
            @AuthenticationPrincipal User user
    ) {
        GateChangesResult result = runtimeQueryService.findGateChanges(gateId, user);
        return new GateChangesResponse(
                result.gateId(),
                result.runId(),
                result.gateKind(),
                result.gateStatus(),
                result.statusLabel(),
                result.gitChanges().stream()
                        .map((item) -> new GitChangeResponse(
                                item.path(),
                                item.status(),
                                item.added(),
                                item.removed(),
                                item.binary()
                        ))
                        .toList(),
                new GitSummaryResponse(
                        result.filesChanged(),
                        result.addedLines(),
                        result.removedLines(),
                        result.statusLabel()
                )
        );
    }

    @GetMapping("/gates/{gateId}/diff")
    public GateDiffResponse gateDiff(
            @PathVariable UUID gateId,
            @RequestParam("path") String path,
            @AuthenticationPrincipal User user
    ) {
        GateDiffResult result = runtimeQueryService.findGateDiff(gateId, path, user);
        return new GateDiffResponse(
                result.gateId(),
                result.runId(),
                result.path(),
                result.patch(),
                result.originalContent(),
                result.modifiedContent()
        );
    }

    @GetMapping("/gates/{gateId}/chat")
    public List<ChatMessageResponse> getGateChat(@PathVariable UUID gateId) {
        return runtimeCommandService.getGateChatHistory(gateId).stream()
                .map(msg -> new ChatMessageResponse(msg.getId(), msg.getRole(), msg.getContent(), msg.getCreatedAt()))
                .toList();
    }

    @PostMapping("/gates/{gateId}/ask")
    public AskResponse askGate(
            @PathVariable UUID gateId,
            @RequestBody GateAskRequest request
    ) {
        GateAskResult result = runtimeCommandService.askGate(gateId, request.question(), request.selectedDiff());
        return new AskResponse(result.answer());
    }

    @GetMapping("/runs/{runId}/audit")
    public List<AuditEventResponse> listAudit(@PathVariable UUID runId) {
        return runtimeQueryService.findAuditEvents(runId).stream().map(this::toAuditResponse).toList();
    }

    @GetMapping("/runs/{runId}/audit/{eventId}")
    public AuditEventResponse getAuditEvent(@PathVariable UUID runId, @PathVariable UUID eventId) {
        return toAuditResponse(runtimeQueryService.findAuditEvent(runId, eventId));
    }

    @GetMapping("/runs/{runId}/audit/query")
    public AuditQueryResponse queryAudit(
            @PathVariable UUID runId,
            @RequestParam(required = false) UUID nodeExecutionId,
            @RequestParam(required = false) String eventType,
            @RequestParam(required = false) String actorType,
            @RequestParam(required = false) Long cursor,
            @RequestParam(defaultValue = "100") int limit
    ) {
        AuditQueryResult result = runtimeQueryService.findAuditEvents(
                runId, nodeExecutionId, eventType, actorType, cursor, limit
        );
        List<AuditEventResponse> events = result.events().stream().map(this::toAuditResponse).toList();
        return new AuditQueryResponse(events, result.nextCursor(), result.hasMore());
    }

    @GetMapping("/runs/{runId}/nodes/{nodeExecutionId}/log")
    public NodeLogResponse getNodeLog(
            @PathVariable UUID runId,
            @PathVariable UUID nodeExecutionId,
            @RequestParam(defaultValue = "0") long offset
    ) {
        NodeLogResult result = runtimeQueryService.findNodeLog(runId, nodeExecutionId, offset);
        return new NodeLogResponse(result.content(), result.offset(), result.running());
    }

    private AuditEventResponse toAuditResponse(AuditEventEntity event) {
        return new AuditEventResponse(
                event.getId(),
                event.getRunId(),
                event.getNodeExecutionId(),
                event.getGateId(),
                event.getSequenceNo(),
                event.getEventType(),
                event.getEventTime(),
                event.getActorType().name().toLowerCase(),
                event.getActorId(),
                parseJson(event.getPayloadJson())
        );
    }

    private GateSummaryResponse toGateSummary(GateInstanceEntity gate) {
        return new GateSummaryResponse(
                gate.getId(),
                gate.getRunId(),
                gate.getNodeExecutionId(),
                gate.getNodeId(),
                gate.getGateKind().name().toLowerCase(),
                gate.getStatus().name().toLowerCase(),
                gate.getAssigneeRole(),
                parseJson(gate.getPayloadJson()),
                gate.getOpenedAt(),
                gate.getClosedAt(),
                gate.getResourceVersion()
        );
    }

    private Object parseJson(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(rawJson, Object.class);
        } catch (Exception ex) {
            return rawJson;
        }
    }

    @ExceptionHandler(ValidationException.class)
    public ResponseEntity<String> handleValidation(ValidationException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(ex.getMessage());
    }

    @ExceptionHandler(NotFoundException.class)
    public ResponseEntity<String> handleNotFound(NotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ex.getMessage());
    }

    @ExceptionHandler(ConflictException.class)
    public ResponseEntity<String> handleConflict(ConflictException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(ex.getMessage());
    }

    @ExceptionHandler(ForbiddenException.class)
    public ResponseEntity<String> handleForbidden(ForbiddenException ex) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ex.getMessage());
    }

    @ExceptionHandler(UnprocessableEntityException.class)
    public ResponseEntity<String> handleUnprocessable(UnprocessableEntityException ex) {
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).body(ex.getMessage());
    }

    public record RunCreateRequest(
            @JsonProperty("project_id") UUID projectId,
            @JsonProperty("target_branch") String targetBranch,
            @JsonProperty("flow_canonical_name") String flowCanonicalName,
            @JsonProperty("feature_request") String featureRequest,
            @JsonProperty("ai_session_mode") String aiSessionMode,
            @JsonProperty("publish_mode") String publishMode,
            @JsonProperty("work_branch") String workBranch,
            @JsonProperty("pr_commit_strategy") String prCommitStrategy,
            @JsonProperty("debug_mode") Boolean debugMode
    ) {}

    public record RunCreateResponse(
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("status") String status,
            @JsonProperty("flow_canonical_name") String flowCanonicalName,
            @JsonProperty("ai_session_mode") String aiSessionMode,
            @JsonProperty("run_session_id") String runSessionId,
            @JsonProperty("resource_version") long resourceVersion
    ) {}

    public record RunResponse(
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("project_id") UUID projectId,
            @JsonProperty("target_branch") String targetBranch,
            @JsonProperty("work_branch") String workBranch,
            @JsonProperty("publish_mode") String publishMode,
            @JsonProperty("pr_commit_strategy") String prCommitStrategy,
            @JsonProperty("publish_status") String publishStatus,
            @JsonProperty("push_status") String pushStatus,
            @JsonProperty("pr_status") String prStatus,
            @JsonProperty("publish_error_step") String publishErrorStep,
            @JsonProperty("publish_commit_sha") String publishCommitSha,
            @JsonProperty("pr_url") String prUrl,
            @JsonProperty("pr_number") Integer prNumber,
            @JsonProperty("flow_canonical_name") String flowCanonicalName,
            @JsonProperty("ai_session_mode") String aiSessionMode,
            @JsonProperty("run_session_id") String runSessionId,
            @JsonProperty("status") String status,
            @JsonProperty("current_node_id") String currentNodeId,
            @JsonProperty("feature_request") String featureRequest,
            @JsonProperty("workspace_root") String workspaceRoot,
            @JsonProperty("error_code") String errorCode,
            @JsonProperty("error_message") String errorMessage,
            @JsonProperty("created_by") String createdBy,
            @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("started_at") Instant startedAt,
            @JsonProperty("finished_at") Instant finishedAt,
            @JsonProperty("resource_version") long resourceVersion,
            @JsonProperty("current_gate") GateSummaryResponse currentGate,
            @JsonProperty("debug_mode") boolean debugMode,
            @JsonProperty("flow_snapshot") Object flowSnapshot
    ) {
        static RunResponse from(RunEntity run, GateSummaryResponse currentGate) {
            return from(run, currentGate, null);
        }

        static RunResponse from(RunEntity run, GateSummaryResponse currentGate, Object flowSnapshot) {
            return new RunResponse(
                    run.getId(),
                    run.getProjectId(),
                    run.getTargetBranch(),
                    run.getWorkBranch(),
                    run.getPublishMode() == null ? null : run.getPublishMode().name().toLowerCase(),
                    run.getPrCommitStrategy() == null ? null : run.getPrCommitStrategy().name().toLowerCase(),
                    run.getPublishStatus() == null ? null : run.getPublishStatus().name().toLowerCase(),
                    run.getPushStatus() == null ? null : run.getPushStatus().name().toLowerCase(),
                    run.getPrStatus() == null ? null : run.getPrStatus().name().toLowerCase(),
                    run.getPublishErrorStep(),
                    run.getPublishCommitSha(),
                    run.getPrUrl(),
                    run.getPrNumber(),
                    run.getFlowCanonicalName(),
                    run.getAiSessionMode() == null ? null : run.getAiSessionMode().apiValue(),
                    run.getRunSessionId(),
                    run.getStatus().name().toLowerCase(),
                    run.getCurrentNodeId(),
                    run.getFeatureRequest(),
                    run.getWorkspaceRoot(),
                    run.getErrorCode(),
                    run.getErrorMessage(),
                    run.getCreatedBy(),
                    run.getCreatedAt(),
                    run.getStartedAt(),
                    run.getFinishedAt(),
                    run.getResourceVersion(),
                    currentGate,
                    run.isDebugMode(),
                    flowSnapshot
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
            @JsonProperty("checkpoint_enabled") boolean checkpointEnabled,
            @JsonProperty("checkpoint_commit_sha") String checkpointCommitSha,
            @JsonProperty("checkpoint_created_at") Instant checkpointCreatedAt,
            @JsonProperty("agent_session_id") String agentSessionId,
            @JsonProperty("step_summary_json") String stepSummaryJson,
            @JsonProperty("resource_version") long resourceVersion
    ) {
        static NodeExecutionResponse from(ru.hgd.sdlc.runtime.domain.NodeExecutionEntity execution) {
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
                    execution.isCheckpointEnabled(),
                    execution.getCheckpointCommitSha(),
                    execution.getCheckpointCreatedAt(),
                    execution.getAgentSessionId(),
                    execution.getStepSummaryJson(),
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
            @JsonProperty("resource_version") long resourceVersion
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
            @JsonProperty("reviewed_artifact_version_ids") List<UUID> reviewedArtifactVersionIds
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
            @JsonProperty("transition") String transition
    ) {
        static GateActionResponse from(GateInstanceEntity gate, RunEntity run, String transition) {
            return new GateActionResponse(
                    gate.getId(),
                    gate.getStatus().name().toLowerCase(),
                    gate.getResourceVersion(),
                    run.getStatus().name().toLowerCase(),
                    transition
            );
        }
    }

    public record GitChangeResponse(
            @JsonProperty("path") String path,
            @JsonProperty("status") String status,
            @JsonProperty("added") int added,
            @JsonProperty("removed") int removed,
            @JsonProperty("is_binary") boolean binary
    ) {}

    public record GitSummaryResponse(
            @JsonProperty("files_changed") int filesChanged,
            @JsonProperty("added_lines") int addedLines,
            @JsonProperty("removed_lines") int removedLines,
            @JsonProperty("status_label") String statusLabel
    ) {}

    public record GateChangesResponse(
            @JsonProperty("gate_id") UUID gateId,
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("gate_kind") String gateKind,
            @JsonProperty("gate_status") String gateStatus,
            @JsonProperty("status_label") String statusLabel,
            @JsonProperty("git_changes") List<GitChangeResponse> gitChanges,
            @JsonProperty("git_summary") GitSummaryResponse gitSummary
    ) {}

    public record GateDiffResponse(
            @JsonProperty("gate_id") UUID gateId,
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("path") String path,
            @JsonProperty("patch") String patch,
            @JsonProperty("original_content") String originalContent,
            @JsonProperty("modified_content") String modifiedContent
    ) {}

    public record ChatMessageResponse(
            @JsonProperty("id") UUID id,
            @JsonProperty("role") String role,
            @JsonProperty("content") String content,
            @JsonProperty("created_at") Instant createdAt
    ) {}

    public record GateAskRequest(
            @JsonProperty("question") String question,
            @JsonProperty("selected_diff") String selectedDiff
    ) {}

    public record AskResponse(
            @JsonProperty("answer") String answer
    ) {}
}
