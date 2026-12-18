package ru.hgd.sdlc.application.execution.result;

import ru.hgd.sdlc.application.execution.model.RunModelResolution;

import java.util.List;

public record RunModelPreflightResult(
        List<ModelOption> availableModels,
        String selectedModel,
        List<String> defaultedNodeIds,
        List<UnavailableModelNode> unavailableModelNodes,
        CatalogVersion catalog
) {
    public record CatalogVersion(String profileKey, String executionProfileKey, String profileRevision,
                                 long catalogRevision) {}
    public static RunModelPreflightResult from(RunModelResolution resolution) {
        return new RunModelPreflightResult(
                resolution.availableModels().stream()
                        .map(model -> new ModelOption(model.modelId(), model.name(), model.description()))
                        .toList(),
                resolution.selectedModel(),
                resolution.defaultedNodeIds(),
                resolution.replacements().stream()
                        .map(replacement -> new UnavailableModelNode(
                                replacement.nodeId(),
                                replacement.configuredModel(),
                                replacement.effectiveModel()
                        ))
                        .toList(),
                resolution.catalog() == null ? null : new CatalogVersion(resolution.catalog().profileKey(),
                        resolution.catalog().executionProfileKey(), resolution.catalog().profileRevision(),
                        resolution.catalog().catalogRevision())
        );
    }

    public record ModelOption(String modelId, String name, String description) {}

    public record UnavailableModelNode(String nodeId, String configuredModel, String effectiveModel) {}
}
