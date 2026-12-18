package ru.hgd.sdlc.application.execution.result;

import ru.hgd.sdlc.application.execution.result.RuntimeViews.ArtifactView;

public record ArtifactContentResult(
        ArtifactView artifact,
        String content
) {}

