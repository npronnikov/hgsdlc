package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;

@Component
public class ProducedArtifactValidationStrategySelector {
    private final List<ProducedArtifactValidationStrategy> strategies;

    public ProducedArtifactValidationStrategySelector(List<ProducedArtifactValidationStrategy> strategies) {
        this.strategies = strategies == null ? List.of() : strategies;
    }

    public ProducedArtifactValidationStrategy select(
            AttemptArtifactPolicy policy,
            PathRequirement requirement,
            boolean glob
    ) {
        return strategies.stream()
                .filter(strategy -> strategy.supports(policy, requirement, glob))
                .findFirst()
                .orElseThrow(() -> new ValidationException(
                        "No produced artifact validation strategy for path=" + requirement.getPath()
                                + ", glob=" + glob
                                + ", attemptTrigger=" + policy.attemptTriggerType()
                ));
    }
}
