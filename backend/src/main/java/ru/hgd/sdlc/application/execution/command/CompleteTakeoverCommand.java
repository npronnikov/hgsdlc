package ru.hgd.sdlc.application.execution.command;

public record CompleteTakeoverCommand(
        Long expectedGateVersion,
        String comment,
        String expectedRemoteHeadSha,
        boolean allowUnchangedTakeover,
        TakeoverCompletionMode completionMode
) {
    public CompleteTakeoverCommand {
        if (completionMode == null) {
            completionMode = TakeoverCompletionMode.APPROVE_AND_CONTINUE;
        }
    }
}
