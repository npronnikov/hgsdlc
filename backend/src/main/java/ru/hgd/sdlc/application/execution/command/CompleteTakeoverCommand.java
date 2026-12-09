package ru.hgd.sdlc.application.execution.command;

import java.util.UUID;

public record CompleteTakeoverCommand(
        Long expectedGateVersion,
        String comment,
        String expectedRemoteHeadSha,
        boolean allowUnchangedTakeover,
        TakeoverCompletionMode completionMode,
        UUID ownerRequestId
) {
    public CompleteTakeoverCommand(Long expectedGateVersion, String comment, String expectedRemoteHeadSha,
            boolean allowUnchangedTakeover, TakeoverCompletionMode completionMode) {
        this(expectedGateVersion, comment, expectedRemoteHeadSha, allowUnchangedTakeover, completionMode, null);
    }

    public CompleteTakeoverCommand {
        if (completionMode == null) {
            completionMode = TakeoverCompletionMode.APPROVE_AND_CONTINUE;
        }
    }
}
