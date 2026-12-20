package ru.hgd.sdlc.application.team.event;

import java.util.UUID;

/** Active status of an existing team changed in the publishing transaction. */
public record TeamAccessChanged(UUID teamId) { }
