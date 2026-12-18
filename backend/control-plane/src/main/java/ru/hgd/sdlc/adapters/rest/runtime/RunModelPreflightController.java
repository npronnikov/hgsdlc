package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.execution.command.RunModelCatalogConfirmation;
import ru.hgd.sdlc.application.execution.command.RunModelPreflightCommand;
import ru.hgd.sdlc.application.execution.port.in.RunModelPreflightUseCase;
import ru.hgd.sdlc.application.execution.result.RunModelPreflightResult;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.UUID;

@RestController
public class RunModelPreflightController {
    private final RunModelPreflightUseCase preflight;

    public RunModelPreflightController(RunModelPreflightUseCase preflight) {
        this.preflight = preflight;
    }

    @PostMapping("/api/runs/model-preflight")
    public RunModelPreflightResponse preflightRunModels(
            @RequestBody RunModelPreflightRequest request,
            @AuthenticationPrincipal User user
    ) {
        if (request == null) {
            throw new ValidationException("Request body is required");
        }
        RunModelPreflightResult result = preflight.preflight(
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
            @JsonInclude(JsonInclude.Include.NON_NULL)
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
}
