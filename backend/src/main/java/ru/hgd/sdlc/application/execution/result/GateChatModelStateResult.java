package ru.hgd.sdlc.application.execution.result;

import java.util.List;

public record GateChatModelStateResult(
        List<GateChatModelInfoResult> availableModels,
        String currentModelId
) {
    public GateChatModelStateResult {
        availableModels = availableModels == null ? List.of() : List.copyOf(availableModels);
    }
}
