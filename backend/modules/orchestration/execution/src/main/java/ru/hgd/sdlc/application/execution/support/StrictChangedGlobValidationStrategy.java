package ru.hgd.sdlc.application.execution.support;

import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;

import java.util.List;

@Component
@Order(20)
public class StrictChangedGlobValidationStrategy implements ProducedArtifactValidationStrategy {
    @Override
    public boolean supports(AttemptArtifactPolicy policy, PathRequirement requirement, boolean glob) {
        String scope = requirement.getScope();
        boolean projectScope = scope != null && scope.trim().equalsIgnoreCase("project");
        ProducedArtifactValidationMode mode = projectScope ? policy.projectProducedMode() : policy.runProducedMode();
        return glob && mode == ProducedArtifactValidationMode.STRICT_CHANGED;
    }

    @Override
    public void validate(ProducedArtifactValidationContext context) {
        List<java.nio.file.Path> changedMatches = context.findNewOrChangedGlobMatches();
        if (context.failOnMissingDeclaredOutput() && context.required() && changedMatches.isEmpty()) {
            context.fail("Required produced artifact has no new or changed matches (glob): "
                    + context.requirement().getPath());
        }
        if (!context.failOnMissingDeclaredOutput() && context.required() && changedMatches.isEmpty()) {
            context.auditIgnored(
                    "produced_artifact_glob",
                    "Required produced artifact has no new or changed matches (glob): "
                            + context.requirement().getPath()
            );
        }
        context.recordGlobMatches(changedMatches);
    }
}
