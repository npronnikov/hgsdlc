package ru.hgd.sdlc.application.execution.command;

public record CompleteTakeoverCommand(
        Long expectedGateVersion,
        String comment,
        String expectedRemoteHeadSha,
        boolean allowUnchangedTakeover,
        boolean withoutApproval
) {}
