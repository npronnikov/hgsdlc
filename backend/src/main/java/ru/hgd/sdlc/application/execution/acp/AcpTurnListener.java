package ru.hgd.sdlc.application.execution.acp;

public interface AcpTurnListener {
    AcpTurnPolicy turnPolicy();

    default void onThought(String chunk) {
    }

    default void onMessage(String chunk) {
    }

    default void onToolCall(String toolCallId, String title, String kind, String status) {
    }

    default void onToolCallUpdate(String toolCallId, String status) {
    }
}
