package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.GateDecisionPreparation;
import ru.hgd.sdlc.application.execution.support.GateReworkWorkspacePreparation;
import ru.hgd.sdlc.application.execution.support.GateStepSummaryBuilder;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;

@Import({GateDecisionPreparation.class, GateReworkWorkspacePreparation.class, GateDecisionPolicyService.class,
        GateStepSummaryBuilder.class, RevisitWorkspaceService.class})
public class WorkerGateDecisionPreparationConfiguration {
}
