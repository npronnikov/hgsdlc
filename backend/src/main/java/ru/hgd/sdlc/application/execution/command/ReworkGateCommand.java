package ru.hgd.sdlc.application.execution.command;

import java.util.List;
import java.util.UUID;

public record ReworkGateCommand(
        Long expectedGateVersion,
        String comment,
        String instruction,
        Boolean keepChanges,
        String sessionPolicy,
        List<UUID> reviewedArtifactVersionIds
) {}
