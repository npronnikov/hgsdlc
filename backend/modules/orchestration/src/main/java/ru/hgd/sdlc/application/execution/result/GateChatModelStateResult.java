package ru.hgd.sdlc.application.execution.result;

import java.util.List;

public record GateChatModelStateResult(
        List<GateChatModelInfoResult> availableModels,
        String currentModelId,
        List<GateChatSessionInfoResult> availableSessions,
        String currentSessionId,
        boolean dedicatedSession
) {
    public GateChatModelStateResult(List<GateChatModelInfoResult> availableModels, String currentModelId,
            List<GateChatSessionInfoResult> availableSessions, String currentSessionId) {
        this(availableModels, currentModelId, availableSessions, currentSessionId, false);
    }

    public GateChatModelStateResult {
        availableModels = availableModels == null ? List.of() : List.copyOf(availableModels);
        availableSessions = availableSessions == null ? List.of() : List.copyOf(availableSessions);
    }
}
