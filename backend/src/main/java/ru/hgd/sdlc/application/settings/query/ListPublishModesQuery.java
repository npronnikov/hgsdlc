package ru.hgd.sdlc.application.settings.query;

import java.util.UUID;

public record ListPublishModesQuery(String context, UUID projectId) {
}
