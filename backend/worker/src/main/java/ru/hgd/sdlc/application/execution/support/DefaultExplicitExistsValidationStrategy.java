package ru.hgd.sdlc.application.execution.support;

import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;

@Component
@Order(100)
public class DefaultExplicitExistsValidationStrategy implements ProducedArtifactValidationStrategy {
    @Override
    public boolean supports(AttemptArtifactPolicy policy, PathRequirement requirement, boolean glob) {
        return !glob;
    }

    @Override
    public void validate(ProducedArtifactValidationContext context) {
        boolean exists = context.exists(context.explicitPath());
        if (context.failOnMissingDeclaredOutput() && context.required() && !exists) {
            context.fail("Required produced artifact missing: " + context.requirement().getPath());
        }
        if (!context.failOnMissingDeclaredOutput() && context.required() && !exists) {
            context.auditIgnored("produced_artifact", "Required produced artifact missing: " + context.requirement().getPath());
        }
        if (exists) {
            context.recordExplicit(context.explicitPath());
        }
    }
}
