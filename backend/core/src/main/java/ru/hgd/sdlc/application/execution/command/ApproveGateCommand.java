package ru.hgd.sdlc.application.execution.command;

import java.util.List;
import java.util.UUID;

public record ApproveGateCommand(
        Long expectedGateVersion,
        String comment,
        List<UUID> reviewedArtifactVersionIds
) {}

