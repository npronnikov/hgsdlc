package ru.hgd.sdlc.application.project.query;

import java.util.UUID;

public record GetProjectAutonomyQuery(UUID projectId, String periodKey) {
}
