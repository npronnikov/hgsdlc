package ru.hgd.sdlc.application.execution.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.CatalogModels;

import java.util.List;

public record RunModelResolution(
        FlowModel resolvedFlow,
        List<AcpModelInfo> availableModels,
        String selectedModel,
        List<String> defaultedNodeIds,
        List<ModelReplacement> replacements,
        Confirmation confirmation,
        CatalogModels catalog
) {
    public RunModelResolution(FlowModel resolvedFlow, List<AcpModelInfo> availableModels, String selectedModel,
            List<String> defaultedNodeIds, List<ModelReplacement> replacements, Confirmation confirmation) {
        this(resolvedFlow, availableModels, selectedModel, defaultedNodeIds, replacements, confirmation, null);
    }

    public RunModelResolution {
        availableModels = availableModels == null ? List.of() : List.copyOf(availableModels);
        defaultedNodeIds = defaultedNodeIds == null ? List.of() : List.copyOf(defaultedNodeIds);
        replacements = replacements == null ? List.of() : List.copyOf(replacements);
    }

    public List<String> availableModelIds() {
        return availableModels.stream().map(AcpModelInfo::modelId).toList();
    }

    public RunModelResolution withConfirmation(Confirmation value) {
        return new RunModelResolution(
                resolvedFlow,
                availableModels,
                selectedModel,
                defaultedNodeIds,
                replacements,
                value,
                catalog
        );
    }

    public RunModelResolution withCatalog(CatalogModels value) {
        return new RunModelResolution(resolvedFlow, availableModels, selectedModel, defaultedNodeIds, replacements,
                confirmation, value);
    }

    public enum Confirmation {
        EXPLICIT,
        IMPLICIT,
        NOT_REQUIRED
    }

    public record ModelReplacement(
            @JsonProperty("node_id") String nodeId,
            @JsonProperty("configured_model") String configuredModel,
            @JsonProperty("effective_model") String effectiveModel
    ) {
    }
}
