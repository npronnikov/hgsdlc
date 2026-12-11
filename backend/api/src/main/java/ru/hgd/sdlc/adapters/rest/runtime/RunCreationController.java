package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.adapters.rest.idempotency.Idempotent;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api")
public class RunCreationController {
    private final AuthorizationService authorizationService;
    private final RunCreationFacade runCreationFacade;

    public RunCreationController(AuthorizationService authorizationService, RunCreationFacade runCreationFacade) {
        this.authorizationService = authorizationService;
        this.runCreationFacade = runCreationFacade;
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

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ModelCatalogConfirmationRequest(
            @JsonProperty("schema_version") int schemaVersion,
            @JsonProperty("profile_key") String profileKey,
            @JsonProperty("catalog_revision") long catalogRevision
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
}
