package ru.hgd.sdlc.application.execution.support;

import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

@Component
@Conditional(WorkerExecutionMode.PreviousSchema.class)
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
        gateDecisionPolicyService.validateTransition(run, targetNodeId, transitionLabel);
    }
}
