package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.port.in.DebugContinuationPublicCommands;
import ru.hgd.sdlc.application.execution.port.in.DebugContinuationOptions;
import ru.hgd.sdlc.application.execution.result.DebugContinuationOperation;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api")
public class DebugContinuationController {
    private final AuthorizationService authorizationService;
    private final DebugContinuationPublicCommands debugContinuations;
    private final DebugContinuationOptions debugContinuationQueries;

    public DebugContinuationController(AuthorizationService authorizationService,
            DebugContinuationPublicCommands debugContinuations, DebugContinuationOptions debugContinuationQueries) {
        this.authorizationService = authorizationService;
        this.debugContinuations = debugContinuations;
        this.debugContinuationQueries = debugContinuationQueries;
    }

    @GetMapping("/runs/{runId}/debug-continuation/options")
    public DebugContinuationOptionsResponse getDebugContinuationOptions(@PathVariable UUID runId,
            @RequestParam(name = "node_id", required = false) String nodeId,
            @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        requireDebugContinuationRights(runId, user);
        var result = debugContinuationQueries.options(runId, nodeId, authorization, user);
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
        return DebugContinuationOperationResponse.from(debugContinuations.currentView(runId, user));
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

    private RunView requireDebugContinuationRights(UUID runId, User user) {
        RunView run = authorizationService.requireRunOperateSnapshot(runId, user);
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

}
