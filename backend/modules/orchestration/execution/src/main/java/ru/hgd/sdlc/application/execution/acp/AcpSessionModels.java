package ru.hgd.sdlc.application.execution.acp;

import java.util.List;

public record AcpSessionModels(
        List<AcpModelInfo> availableModels,
        String currentModelId
) {
    public AcpSessionModels {
        availableModels = availableModels == null ? List.of() : List.copyOf(availableModels);
    }
}
