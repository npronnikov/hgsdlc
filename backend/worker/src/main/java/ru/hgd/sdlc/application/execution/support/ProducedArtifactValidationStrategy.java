package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;

public interface ProducedArtifactValidationStrategy {
    boolean supports(AttemptArtifactPolicy policy, PathRequirement requirement, boolean glob);

    void validate(ProducedArtifactValidationContext context);
}
