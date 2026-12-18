package ru.hgd.sdlc.adapters.rest.external;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.adapters.http.ApiError;
import ru.hgd.sdlc.adapters.http.auth.ApiKeyAuthFilter.ApiKeyPrincipal;
import ru.hgd.sdlc.adapters.rest.idempotency.IdempotencyAspect;
import ru.hgd.sdlc.adapters.rest.idempotency.Idempotent;
import ru.hgd.sdlc.adapters.rest.runtime.RunCreationController;
import ru.hgd.sdlc.adapters.rest.runtime.RunCreationMapper;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.port.in.RunCreationViews;
import ru.hgd.sdlc.application.execution.port.in.RunCreatorViews;
import ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase;
import ru.hgd.sdlc.application.project.port.in.ProjectQueries;
import ru.hgd.sdlc.application.project.port.in.ProjectRepositoryQueries;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.Optional;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/external/v1")
public class ExternalRuntimeController {
    private final Optional<RunCreatorViews> legacyCreator;
    private final RunWakeUseCase runWorkers;
    private final ProjectQueries projectRepository;
    private final ProjectRepositoryQueries projectRepositoryRefRepository;
    private final RunCreationMapper mapper;

    private final RunCreationViews ownedCreation;

    public ExternalRuntimeController(Optional<RunCreatorViews> legacyCreator, RunWakeUseCase runWorkers,
            ProjectQueries projectRepository, ProjectRepositoryQueries projectRepositoryRefRepository,
            RunCreationMapper mapper, RunCreationViews ownedCreation) {
        this.legacyCreator = legacyCreator;
        this.runWorkers = runWorkers;
        this.projectRepository = projectRepository;
        this.projectRepositoryRefRepository = projectRepositoryRefRepository;
        this.mapper = mapper;
        this.ownedCreation = ownedCreation;
    }

    @PostMapping("/runs/launch")
    @Idempotent(scope = "runs.external.launch", runCreation = true)
    @ResponseStatus(HttpStatus.CREATED)
    public RunCreationController.RunCreateResponse launchRun(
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
        Runnable requireAccess = () -> {
            if (!principal.allowedProjectIds().contains(request.projectId().toString())) {
                throw new ForbiddenException("This API key is not authorized for project: " + request.projectId());
            }
        };
        var receipt = IdempotencyAspect.delegatedRequest(RunCreationController.RunCreateResponse.class);
        if (receipt != null) {
            return ownedCreation.createWithViewReceipt(receipt, request.projectId(), null, requireAccess,
                    () -> prepareCommand(request), mapper::toRunCreateResponse);
        }

        requireAccess.run();
        var creator = legacyCreator.orElseThrow(() -> new IllegalStateException("Local Run creation is not configured"));
        RunView run = creator.createRunView(prepareCommand(request), null);
        RunCreationController.RunCreateResponse created = mapper.toRunCreateResponse(run);
        runWorkers.wakeAfterCommit(run.id());
        return created;
    }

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
    ) {
        @JsonAnySetter
        public void rejectUnknownField(String name, Object value) {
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
