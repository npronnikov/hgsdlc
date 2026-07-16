package ru.hgd.sdlc.application.execution.acp;

public record AcpModelSelection(
        String requestedModel,
        String effectiveModel,
        String selectionReason
) {
}
