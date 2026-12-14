package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.execution.service.NodeExecutionSupportService;
import ru.hgd.sdlc.application.execution.service.OwnedCommandNodeExecutionService;
import ru.hgd.sdlc.application.execution.support.ActiveArtifactVersionResolver;
import ru.hgd.sdlc.application.execution.support.ArtifactMaterializer;
import ru.hgd.sdlc.application.execution.support.ArtifactPathResolver;
import ru.hgd.sdlc.application.execution.support.AttemptArtifactPolicyResolver;
import ru.hgd.sdlc.application.execution.support.DefaultExplicitExistsValidationStrategy;
import ru.hgd.sdlc.application.execution.support.HumanInputArtifactResolver;
import ru.hgd.sdlc.application.execution.support.KeepReworkExistsGlobValidationStrategy;
import ru.hgd.sdlc.application.execution.support.ProducedArtifactValidationStrategySelector;
import ru.hgd.sdlc.application.execution.support.ReworkAuditSourceResolver;
import ru.hgd.sdlc.application.execution.support.RunArtifactCarryForwardService;
import ru.hgd.sdlc.application.execution.support.StepSummaryService;
import ru.hgd.sdlc.application.execution.support.StrictChangedGlobValidationStrategy;
import ru.hgd.sdlc.application.shared.content.JsonSchemaValidator;

@Import({
        OwnedCommandNodeExecutionService.class,
        NodeExecutionSupportService.class,
        ArtifactMaterializer.class,
        ArtifactPathResolver.class,
        ActiveArtifactVersionResolver.class,
        AttemptArtifactPolicyResolver.class,
        HumanInputArtifactResolver.class,
        ReworkAuditSourceResolver.class,
        RunArtifactCarryForwardService.class,
        StepSummaryService.class,
        ProducedArtifactValidationStrategySelector.class,
        DefaultExplicitExistsValidationStrategy.class,
        KeepReworkExistsGlobValidationStrategy.class,
        StrictChangedGlobValidationStrategy.class,
        JsonSchemaValidator.class
})
public class WorkerNodeExecutionConfiguration {
}
