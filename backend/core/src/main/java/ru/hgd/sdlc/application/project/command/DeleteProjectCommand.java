package ru.hgd.sdlc.application.project.command;

import java.util.UUID;

public record DeleteProjectCommand(UUID projectId) {
}
