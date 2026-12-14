package ru.hgd.sdlc.application.execution.acp;

public record AcpTurnResult(
        String sessionId,
        AcpModelSelection modelSelection,
        String stopReason,
        String text
) {
}
