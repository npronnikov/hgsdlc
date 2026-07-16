package ru.hgd.sdlc.application.execution.acp;

import ru.hgd.sdlc.domain.execution.TokenUsage;

public interface AcpTurnListener {
    AcpTurnPolicy turnPolicy();

    default void onThought(String chunk) {
    }

    default void onMessage(String chunk) {
    }

    default void onUsage(TokenUsage usage, String source) {
    }

    default void onToolCall(String toolCallId, String title, String kind, String status) {
    }

    default void onToolCallUpdate(String toolCallId, String status) {
    }
}
