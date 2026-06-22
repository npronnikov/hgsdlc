package ru.hgd.sdlc.application.execution.support;

import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;

@Component
@Order(10)
public class RunReworkKeepChangedExplicitValidationStrategy implements ProducedArtifactValidationStrategy {
    @Override
    public boolean supports(AttemptArtifactPolicy policy, PathRequirement requirement, boolean glob) {
        String scope = requirement.getScope();
        boolean runScope = scope == null || !scope.trim().equalsIgnoreCase("project");
        return !glob
                && runScope
                && policy.reworkKeepChanges()
                && policy.runProducedMode() == ProducedArtifactValidationMode.STRICT_CHANGED;
    }

    @Override
    public void validate(ProducedArtifactValidationContext context) {
        String beforeChecksum = context.beforeExplicitChecksum();
        if (beforeChecksum == null) {
            context.fail("Required run-scoped produced artifact baseline missing for keep rework: "
                    + context.requirement().getPath());
        }
        String afterChecksum = context.checksum(context.explicitPath());
        boolean changed = afterChecksum != null && !beforeChecksum.equals(afterChecksum);
        if (context.failOnMissingDeclaredOutput() && context.required() && !changed) {
            context.fail("Required produced artifact unchanged during keep rework: "
                    + context.requirement().getPath());
        }
        if (!context.failOnMissingDeclaredOutput() && context.required() && !changed) {
            context.auditIgnored(
                    "produced_artifact",
                    "Required produced artifact unchanged during keep rework: "
                            + context.requirement().getPath()
            );
        }
        if (changed) {
            context.recordExplicit(context.explicitPath());
        }
    }
}
