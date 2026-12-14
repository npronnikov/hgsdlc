package ru.hgd.sdlc.application.execution.result;

import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;

public record ArtifactContentResult(
        ArtifactVersionEntity artifact,
        String content
) {}

