package ru.hgd.sdlc.application.team.command;

import ru.hgd.sdlc.domain.team.TeamStatus;

import java.util.UUID;

public record UpdateTeamCommand(
        UUID teamId,
        String name,
        TeamStatus status,
        Long resourceVersion
) {
}
