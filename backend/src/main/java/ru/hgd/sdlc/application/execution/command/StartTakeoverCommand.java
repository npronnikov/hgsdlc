package ru.hgd.sdlc.application.execution.command;

public record StartTakeoverCommand(
        Long expectedGateVersion,
        String comment,
        String takeoverMode
) {}
