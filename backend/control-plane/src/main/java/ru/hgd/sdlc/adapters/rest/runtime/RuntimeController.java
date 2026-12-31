package ru.hgd.sdlc.adapters.rest.runtime;

import ru.hgd.sdlc.application.execution.result.RuntimeViews.NodeView;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.port.in.RuntimeReadViews;
import ru.hgd.sdlc.application.execution.service.GateArtifactSelection;
import ru.hgd.sdlc.application.execution.service.RunOwnerDataQueryService;
import ru.hgd.sdlc.application.execution.result.ArtifactDownload;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.application.execution.port.in.RunFailureSnapshotAvailability;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.AuditPageView;
import ru.hgd.sdlc.application.execution.result.RunListCounts;
import ru.hgd.sdlc.application.execution.result.RunListFilter;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.ArtifactView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.GateView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RepositoryView;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api")
public class RuntimeController {
    private final RuntimeReadViews executionQueryUseCase;
    private final RuntimeReadMapper mapper;
    private final AuthorizationService authorizationService;
    private final RunFailureSnapshotAvailability snapshots;
    private final RunOwnerDataQueryService owner;
    private final GateArtifactSelection files;

    public RuntimeController(RuntimeReadViews executionQueryUseCase, ObjectMapper objectMapper,
            AuthorizationService authorizationService, RunFailureSnapshotAvailability snapshots,
            RunOwnerDataQueryService owner, GateArtifactSelection files) {
        this.owner = owner;
        this.files = files;
        this.executionQueryUseCase = executionQueryUseCase;
        this.mapper = new RuntimeReadMapper(objectMapper);
        this.authorizationService = authorizationService;
        this.snapshots = snapshots;
    }

    private record DownloadableArtifact(@JsonProperty("artifact_version_id") UUID versionId,
                                        @JsonProperty("node_execution_id") UUID producerId,
                                        String filename, @JsonProperty("size_bytes") Long sizeBytes) {}

    /** Only the freshly projected gate card can describe downloadable files. */
    @SuppressWarnings("unchecked")
    private void addVisibleFiles(UUID runId, GateView gate, User user, Map<?, ?> payload) {
        // RuntimeReadMapper builds a detached JSON map for this response.
        payload.remove("downloadable_artifacts");
        try {
            var visible = owner.requireGateView(gate.id(), user);
            if (!runId.equals(visible.getRunId()) || visible.getResourceVersion() != gate.resourceVersion()) return;
            var downloads = files.visible(runId, gate.id(), gate.resourceVersion()).stream().map(file ->
                    new DownloadableArtifact(file.artifactVersionId(), file.nodeExecutionId(),
                            file.filename(), file.sizeBytes())).toList();
            ((Map<String, Object>) payload).put("downloadable_artifacts", downloads);
        } catch (ForbiddenException | NotFoundException hidden) {
            // Gate permissions can change between the Run query and the projection.
        } catch (ArtifactDownload.Failure failure) {
            if (failure.reason() != ArtifactDownload.Reason.GATE_VERSION_CONFLICT) throw failure;
        }
    }

    @GetMapping("/runs/{runId}")
    public RunResponse getRun(@PathVariable UUID runId, @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        authorizationService.requireRunViewSnapshot(runId, user);
        RunView run = executionQueryUseCase.findRunDetailView(runId);
        GateView currentGate = executionQueryUseCase.findCurrentGateView(runId).orElse(null);
        var team = authorizationService.resolveProjectTeamRef(run.projectId());
        List<RepositoryView> repositories = executionQueryUseCase.findRepositoryViews(runId);
        var response = mapper.toRunResponseWithFlowSnapshot(
                run,
                currentGate,
                team.teamId(),
                team.teamName(),
                repositories,
                executionQueryUseCase.retryableNodeErrorCodes(),
                authorizationService.isPlatformOperator(user),
                snapshots.failureSnapshotAvailabilityForResponse(run, repositories, authorization, true),
                executionQueryUseCase.findRunWorkerId(runId).orElse(null)
        );
        if (currentGate != null && currentGate.closedAt() == null
                && response.currentGate().payload() instanceof Map<?, ?> payload) {
            addVisibleFiles(runId, currentGate, user, payload);
        }
        return response;
    }

    @GetMapping("/runs/{runId}/launch-params")
    public RunLaunchParamsResponse getRunLaunchParams(@PathVariable UUID runId, @AuthenticationPrincipal User user) {
        authorizationService.requireRunOperateSnapshot(runId, user);
        return mapper.toRunLaunchParamsResponse(executionQueryUseCase.findRunLaunchParams(runId));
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
        List<RunView> runs = authorizationService.listAccessibleRunViews(user, filter, effectivePage, effectiveSize);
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

    @GetMapping("/runs/debug")
    public List<RunResponse> listDebugRuns(
            @RequestParam String canonicalName,
            @RequestParam(name = "limit", defaultValue = "50") int limit,
            @AuthenticationPrincipal User user
    ) {
        return toRunResponses(executionQueryUseCase.findDebugRunViews(canonicalName, limit, user), user);
    }

    @GetMapping("/runs/{runId}/nodes")
    public List<NodeExecutionResponse> listNodes(@PathVariable UUID runId, @AuthenticationPrincipal User user) {
        authorizationService.requireRunViewSnapshot(runId, user);
        return executionQueryUseCase.findNodeViews(runId).stream().map(mapper::toNodeExecutionResponse).toList();
    }

    @GetMapping("/runs/{runId}/artifacts")
    public List<ArtifactResponse> listArtifacts(@PathVariable UUID runId, @AuthenticationPrincipal User user) {
        authorizationService.requireRunViewSnapshot(runId, user);
        return executionQueryUseCase.findArtifactViews(runId).stream().map(mapper::toArtifactResponse).toList();
    }

    @GetMapping("/runs/{runId}/audit")
    public List<AuditEventResponse> listAudit(@PathVariable UUID runId, @AuthenticationPrincipal User user) {
        authorizationService.requireRunViewSnapshot(runId, user);
        return executionQueryUseCase.findAuditViews(runId).stream().map(mapper::toAuditEventResponse).toList();
    }

    @GetMapping("/runs/{runId}/audit/count")
    public AuditCountResponse countAudit(@PathVariable UUID runId, @AuthenticationPrincipal User user) {
        authorizationService.requireRunViewSnapshot(runId, user);
        return new AuditCountResponse(executionQueryUseCase.countAuditEvents(runId));
    }

    @GetMapping("/runs/{runId}/audit/{eventId}")
    public AuditEventResponse getAuditEvent(
            @PathVariable UUID runId,
            @PathVariable UUID eventId,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireRunViewSnapshot(runId, user);
        return mapper.toAuditEventResponse(executionQueryUseCase.findAuditView(runId, eventId));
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
        authorizationService.requireRunViewSnapshot(runId, user);
        AuditPageView result = executionQueryUseCase.findAuditPage(
                runId, nodeExecutionId, eventType, actorType, cursor, limit
        );
        return mapper.toAuditQueryResponse(result);
    }

    private List<RunResponse> toRunResponses(List<RunView> runs, User user) {
        List<UUID> runIds = runs.stream().map(RunView::id).toList();
        Map<UUID, AuthorizationService.ProjectTeamRef> teamRefsByProjectId = authorizationService.resolveProjectTeamRefs(
                runs.stream().map(RunView::projectId).toList()
        );
        Map<UUID, GateView> currentGateByRunId = executionQueryUseCase.findCurrentGateViews(runIds);
        Map<UUID, List<RepositoryView>> repositoriesByRunId = executionQueryUseCase.findRepositoryViewsByRunIds(runIds);
        boolean includeAcpProcessMetadata = authorizationService.isPlatformOperator(user);
        return runs.stream()
                .map((run) -> {
                    var team = teamRefsByProjectId.getOrDefault(run.projectId(), AuthorizationService.ProjectTeamRef.empty());
                    List<RepositoryView> repositories = repositoriesByRunId.getOrDefault(run.id(), List.of());
                    return mapper.toRunResponse(
                            run,
                            currentGateByRunId.get(run.id()),
                            team.teamId(),
                            team.teamName(),
                            repositories,
                            executionQueryUseCase.retryableNodeErrorCodes(),
                            includeAcpProcessMetadata,
                            snapshots.failureSnapshotAvailabilityForResponse(run, repositories, null, false)
                    );
                })
                .toList();
    }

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
        static RunResponse from(RunView run, GateSummaryResponse currentGate) {
            return from(run, currentGate, null, null, null, null, null, List.of(), List.of(), List.of(), false, List.of(), false, null);
        }

        static RunResponse from(RunView run, GateSummaryResponse currentGate, Object flowSnapshot) {
            return from(run, currentGate, flowSnapshot, null, null, null, null, List.of(), List.of(), List.of(), false, List.of(), false, null);
        }

        static RunResponse from(
                RunView run,
                GateSummaryResponse currentGate,
                Object flowSnapshot,
                Object tokenUsage,
                UUID teamId,
                String teamName
        ) {
            return from(run, currentGate, flowSnapshot, null, tokenUsage, teamId, teamName, List.of(), List.of(), List.of(), false, List.of(), false, null);
        }

        static RunResponse from(
                RunView run,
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
                    run.id(),
                    run.projectId(),
                    teamId,
                    teamName,
                    run.targetBranch(),
                    run.workBranch(),
                    run.publishMode() == null ? null : run.publishMode().name().toLowerCase(),
                    run.publishStatus() == null ? null : run.publishStatus().name().toLowerCase(),
                    run.publishErrorStep(),
                    run.flowCanonicalName(),
                    run.launchSource() == null ? null : run.launchSource().apiValue(),
                    run.aiSessionMode() == null ? null : run.aiSessionMode().apiValue(),
                    run.runSessionId(),
                    includeAcpProcessMetadata && run.acpProcessStatus() != null
                            ? run.acpProcessStatus().name().toLowerCase()
                            : null,
                    includeAcpProcessMetadata ? run.acpProcessStartedAt() : null,
                    includeAcpProcessMetadata ? run.acpProcessLastSeenAt() : null,
                    includeAcpProcessMetadata ? run.acpProcessCommand() : null,
                    includeAcpProcessMetadata ? run.acpProcessPid() : null,
                    run.status().name().toLowerCase(),
                    run.currentNodeId(),
                    run.queuedGateId(),
                    run.queuedGateId() == null ? null : run.queuedReason(),
                    run.featureRequest(),
                    run.workspaceRoot(),
                    workerId,
                    run.errorCode(),
                    run.errorMessage(),
                    run.createdBy(),
                    run.createdAt(),
                    run.startedAt(),
                    run.finishedAt(),
                    run.resourceVersion(),
                    currentGate,
                    run.debugMode(),
                    flowSnapshot,
                    modelResolution,
                    tokenUsage,
                    mcpWarnings == null ? List.of() : mcpWarnings,
                    retryableNodeErrorCodes == null ? List.of() : retryableNodeErrorCodes,
                    repositories == null ? List.of() : repositories,
                    userFiles == null ? List.of() : userFiles,
                    run.clearedAt(),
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
        static RunRepositoryResponse from(RepositoryView repository) {
            return new RunRepositoryResponse(
                    repository.alias(),
                    repository.repoUrl(),
                    repository.targetBranch(),
                    repository.workBranch(),
                    repository.baseHeadSha(),
                    repository.publishStatus() == null ? null : repository.publishStatus().name().toLowerCase(),
                    repository.pushStatus() == null ? null : repository.pushStatus().name().toLowerCase(),
                    repository.prStatus() == null ? null : repository.prStatus().name().toLowerCase(),
                    repository.publishCommitSha(),
                    repository.prUrl(),
                    repository.prNumber()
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
        static NodeExecutionResponse from(NodeView execution, Object tokenUsage) {
            return new NodeExecutionResponse(
                    execution.id(),
                    execution.runId(),
                    execution.nodeId(),
                    execution.nodeKind(),
                    execution.attemptNo(),
                    execution.status().name().toLowerCase(),
                    execution.startedAt(),
                    execution.finishedAt(),
                    execution.errorCode(),
                    execution.errorMessage(),
                    execution.preAttemptSha(),
                    execution.checkpointRef(),
                    execution.preAttemptCreatedAt(),
                    execution.agentSessionId(),
                    execution.requestedModel(),
                    execution.effectiveModel(),
                    execution.stepSummaryJson(),
                    tokenUsage,
                    execution.resourceVersion()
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
        static ArtifactResponse from(ArtifactView artifact) {
            return new ArtifactResponse(
                    artifact.id(),
                    artifact.runId(),
                    artifact.nodeId(),
                    artifact.artifactKey(),
                    artifact.path(),
                    artifact.scope().name().toLowerCase(),
                    artifact.kind().name().toLowerCase(),
                    artifact.checksum(),
                    artifact.sizeBytes(),
                    artifact.versionNo(),
                    artifact.createdAt()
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
}
