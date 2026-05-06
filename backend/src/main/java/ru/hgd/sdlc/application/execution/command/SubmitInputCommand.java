package ru.hgd.sdlc.application.execution.command;

import java.util.List;

public record SubmitInputCommand(
        Long expectedGateVersion,
        List<SubmittedArtifact> artifacts,
        String comment
) {}

