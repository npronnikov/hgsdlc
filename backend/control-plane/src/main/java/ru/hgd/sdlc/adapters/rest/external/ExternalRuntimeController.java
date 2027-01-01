package ru.hgd.sdlc.adapters.rest.external;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.adapters.http.ApiError;
import ru.hgd.sdlc.domain.auth.ApiKeyPrincipal;
import ru.hgd.sdlc.adapters.rest.idempotency.IdempotencyAspect;
import ru.hgd.sdlc.adapters.rest.idempotency.Idempotent;
import ru.hgd.sdlc.adapters.rest.runtime.RunCreationController;
import ru.hgd.sdlc.adapters.rest.runtime.RunCreationMapper;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.port.in.RunCancellationViews;
import ru.hgd.sdlc.application.execution.port.in.RunCreationViews;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.application.project.port.in.ProjectQueries;
import ru.hgd.sdlc.application.project.port.in.ProjectRepositoryQueries;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/external/v1")
public class ExternalRuntimeController {
    private final ProjectQueries projectRepository;
    private final ProjectRepositoryQueries projectRepositoryRefRepository;
    private final RunCreationMapper mapper;

    private final ExternalApiAccess access;
    private final RunCreationViews ownedCreation;
    private final RunCancellationViews cancellation;
    private final OperationGateway gateway;

    public ExternalRuntimeController(ProjectQueries projectRepository, ProjectRepositoryQueries projectRepositoryRefRepository,
            RunCreationMapper mapper, RunCreationViews ownedCreation, ExternalApiAccess access,
            RunCancellationViews cancellation, OperationGateway gateway) {
        this.cancellation = cancellation;
        this.gateway = gateway;
        this.access = access;
        this.projectRepository = projectRepository;
        this.projectRepositoryRefRepository = projectRepositoryRefRepository;
        this.mapper = mapper;
        this.ownedCreation = ownedCreation;
    }

    @PostMapping("/runs/launch")
    @Idempotent(scope = "runs.external.launch")
    @ResponseStatus(HttpStatus.CREATED)
    public Object launchRun(
            @RequestBody ExternalLaunchRequest request,
            @AuthenticationPrincipal ApiKeyPrincipal principal
    ) {
        if (request == null) {
            throw new ValidationException("Request body is required");
        }
        if (request.flowCanonicalName() == null || request.flowCanonicalName().isBlank()) {
            throw new ValidationException("flow_canonical_name is required");
        }

        if (request.projectId() == null) {
            throw new ValidationException("project_id is required");
        }
        var actor = access.actor(principal);
        Runnable requireAccess = () -> access.requireLaunch(actor, request.projectId());
        java.util.function.Supplier<CreateRunCommand> command = () -> prepareCommand(request)
                .withApiKey(actor.keyId(), actor.keyName(), actor.createdBy(), principal.actorUserId());
        if (actor.system()) {
            var receipt = IdempotencyAspect.delegatedRequest(SystemLaunch.class);
            return ownedCreation.createWithViewReceipt(receipt, request.projectId(), null, requireAccess,
                    command, run -> new SystemLaunch(run.id()));
        }
        var receipt = IdempotencyAspect.delegatedRequest(RunCreationController.RunCreateResponse.class);
        return ownedCreation.createWithViewReceipt(receipt, request.projectId(), actor.requireUser(), requireAccess,
                command, mapper::toRunCreateResponse);
    }

    public record SystemLaunch(@JsonProperty("run_id") UUID runId) {}

    @PostMapping("/runs/{runId}/cancel")
    @Idempotent(scope = "runs.external.cancel")
    public ResponseEntity<Cancellation> cancelRun(@PathVariable UUID runId,
            @AuthenticationPrincipal ApiKeyPrincipal principal,
            @RequestBody(required = false) CancellationRequest request) {
        var actor = access.actor(principal);
        var user = actor.requireUser();
        var receipt = IdempotencyAspect.delegatedRequest(Cancellation.class);
        var result = gateway.command(receipt, () -> access.requireRunOperate(actor, runId), () -> runId, id -> {
            var run = cancellation.cancelRunView(id, user);
            int status = run.status() == RunStatus.STOPPING ? 202 : 200;
            return new OperationGateway.Response<>(status, new Cancellation(run.id(), run.status()));
        });
        return ResponseEntity.status(result.status()).body(result.body());
    }

    public record CancellationRequest() implements StrictRequest {}

    public record Cancellation(@JsonProperty("run_id") UUID runId, RunStatus status) {}

    private CreateRunCommand prepareCommand(ExternalLaunchRequest request) {
        Project project = projectRepository.findById(request.projectId())
                .orElseThrow(() -> new NotFoundException("Project not found: " + request.projectId()));

        String targetBranch = projectRepositoryRefRepository.findByProjectIdOrderByAliasAsc(project.getId()).stream()
                .findFirst()
                .map(repository -> repository.getDefaultBranch())
                .orElse("main");

        String publishMode = request.publishMode() != null ? request.publishMode() : "branch";
        String aiSessionMode = request.aiSessionMode() != null ? request.aiSessionMode() : "isolated_attempt_sessions";

        return new CreateRunCommand(
                request.projectId(),
                targetBranch,
                request.flowCanonicalName(),
                request.featureRequest(),
                RunLaunchSource.EXTERNAL_API.apiValue(),
                aiSessionMode,
                publishMode,
                request.gateMode(),
                request.workBranch(),
                request.env(),
                request.outboundHooks() == null ? java.util.List.of() : request.outboundHooks().stream()
                        .map(hook -> new ru.hgd.sdlc.application.execution.command.RunOutboundHookEntry(hook.hookId()))
                        .toList(),
                request.debugMode(),
                null,
                null,
                request.repositoryAliases(),
                request.repositoryAliasMapping(),
                request.flowRepositoryAlias(),
                request.repositoryBranchOverrides(),
                request.runModel(),
                false,
                java.util.List.of(),
                java.util.List.of(),
                request.externalGateBindings() == null ? Map.of() : request.externalGateBindings());
    }

    record ExternalLaunchRequest(
            @JsonProperty("project_id") UUID projectId,
            @JsonProperty("flow_canonical_name") String flowCanonicalName,
            @JsonProperty("feature_request") String featureRequest,
            @JsonProperty("publish_mode") String publishMode,
            @JsonProperty("gate_mode") String gateMode,
            @JsonProperty("ai_session_mode") String aiSessionMode,
            @JsonProperty("work_branch") String workBranch,
            @JsonProperty("env") Map<String, Object> env,
            @JsonProperty("outbound_hooks") java.util.List<ExternalRunOutboundHookRequest> outboundHooks,
            @JsonProperty("debug_mode") Boolean debugMode,
            @JsonProperty("repository_aliases") java.util.List<String> repositoryAliases,
            @JsonProperty("repository_alias_mapping") Map<String, String> repositoryAliasMapping,
            @JsonProperty("flow_repository_alias") String flowRepositoryAlias,
            @JsonProperty("repository_branch_overrides") Map<String, String> repositoryBranchOverrides,
            @JsonProperty("run_model") String runModel,
            @JsonProperty("external_gate_bindings") Map<String, String> externalGateBindings
    ) implements StrictRequest {}

    interface StrictRequest {
        @JsonAnySetter
        default void rejectUnknownField(String name, Object value) {
            throw new UnsupportedRequestFieldException(name);
        }
    }

    record ExternalRunOutboundHookRequest(@JsonProperty("hook_id") UUID hookId) {}

    @ExceptionHandler(HttpMessageNotReadableException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiError handleUnreadable(HttpMessageNotReadableException ex) {
        Throwable cause = ex;
        while (cause != null) {
            if (cause instanceof UnsupportedRequestFieldException unsupportedField) {
                return ApiError.of("validation_error", unsupportedField.getMessage());
            }
            cause = cause.getCause();
        }
        return ApiError.of("validation_error", "Malformed request body or parameter");
    }

    private static final class UnsupportedRequestFieldException extends ValidationException {
        private UnsupportedRequestFieldException(String name) {
            super("Unsupported request field: " + name);
        }
    }

    // ForbiddenException намеренно без локального обработчика: GlobalExceptionHandler отдаёт
    // тот же конверт ApiError, что и остальные ошибки этого эндпоинта, и пишет access_denied
}
