package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

@Component
public class GateTransitionService {

    private final RunStateTxService runStateTxService;
    private final GateDecisionPolicyService gateDecisionPolicyService;

    public GateTransitionService(
            RunStateTxService runStateTxService,
            GateDecisionPolicyService gateDecisionPolicyService
    ) {
        this.runStateTxService = runStateTxService;
        this.gateDecisionPolicyService = gateDecisionPolicyService;
    }

    public void applyTransition(
            RunEntity run,
            NodeExecutionEntity execution,
            GateInstanceEntity gate,
            String targetNodeId,
            String transitionLabel
    ) {
        validateTransition(run, targetNodeId, transitionLabel);
        runStateTxService.applyTransition(
                run.getId(),
                execution == null ? null : execution.getId(),
                gate == null ? null : gate.getId(),
                targetNodeId,
                transitionLabel
        );
    }

    public void validateTransition(RunEntity run, String targetNodeId, String transitionLabel) {
        if (targetNodeId == null || targetNodeId.isBlank()) {
            throw new ValidationException("Transition target is missing for " + transitionLabel);
        }
        FlowModel flowModel = gateDecisionPolicyService.parseFlowSnapshot(run);
        gateDecisionPolicyService.requireNode(flowModel, targetNodeId);
    }
}
