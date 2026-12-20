package ru.hgd.sdlc.application.project.event;

import java.util.UUID;

/** An existing project's assignment changed in the publishing transaction. */
public record ProjectTeamChanged(UUID projectId) { }
