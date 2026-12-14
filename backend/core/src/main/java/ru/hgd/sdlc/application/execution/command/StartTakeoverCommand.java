package ru.hgd.sdlc.application.execution.command;

import java.util.UUID;

public record StartTakeoverCommand(
        Long expectedGateVersion,
        String comment,
        String takeoverMode,
        UUID ownerRequestId
) {
    public StartTakeoverCommand(Long expectedGateVersion, String comment, String takeoverMode) {
        this(expectedGateVersion, comment, takeoverMode, null);
    }
}
