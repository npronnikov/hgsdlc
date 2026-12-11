package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.execution.service.OwnedGateApprovalApplier;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.GateDecisionPreparation;
import ru.hgd.sdlc.application.execution.support.GateReworkWorkspacePreparation;
import ru.hgd.sdlc.application.execution.support.GateStepSummaryBuilder;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.execution.support.ReworkCheckpointReader;

@Import({WorkerGateApprovalTransactionConfiguration.class, OwnedGateApprovalApplier.class,
        GateDecisionPreparation.class, GateReworkWorkspacePreparation.class, GateDecisionPolicyService.class,
        GateStepSummaryBuilder.class, RevisitWorkspaceService.class, ReworkCheckpointReader.class})
public class WorkerGateDecisionPreparationConfiguration {
}
