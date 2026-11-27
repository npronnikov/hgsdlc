package ru.hgd.sdlc.application.execution.support;

import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;

import java.util.List;

@Component
@Order(10)
public class KeepReworkExistsGlobValidationStrategy implements ProducedArtifactValidationStrategy {
    @Override
    public boolean supports(AttemptArtifactPolicy policy, PathRequirement requirement, boolean glob) {
        ProducedArtifactValidationMode mode = "project".equals(policyScopedRequirementScope(requirement))
                ? policy.projectProducedMode() : policy.runProducedMode();
        return glob && policy.reworkKeepChanges()
                && mode == ProducedArtifactValidationMode.EXISTS_ONLY_FOR_KEEP_REWORK;
    }

    @Override
    public void validate(ProducedArtifactValidationContext context) {
        List<java.nio.file.Path> matches = context.globMatches();
        if (context.failOnMissingDeclaredOutput() && context.required() && matches.isEmpty()) {
            context.fail("Required produced artifact missing (glob): " + context.requirement().getPath());
        }
        if (!context.failOnMissingDeclaredOutput() && context.required() && matches.isEmpty()) {
            context.auditIgnored("produced_artifact_glob", "Required produced artifact missing (glob): "
                    + context.requirement().getPath());
        }
        context.recordGlobMatches(matches);
    }

    private String policyScopedRequirementScope(PathRequirement requirement) {
        String scope = requirement.getScope();
        return scope != null && scope.trim().equalsIgnoreCase("project") ? "project" : "run";
    }
}
