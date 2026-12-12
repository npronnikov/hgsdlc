package ru.hgd.sdlc.adapters.plugin.executor;
import ru.hgd.sdlc.application.execution.port.out.NodeExecutorPort;
import ru.hgd.sdlc.application.execution.service.LegacyRunStepService;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
public class HumanApprovalNodeExecutor implements NodeExecutorPort {
    @Override
    public String nodeKind() {
        return NodeKind.HUMAN_APPROVAL;
    }
    @Override
    public boolean execute(LegacyRunStepService stepService, RunEntity run, NodeModel node, NodeExecutionEntity execution) {
        return stepService.skipOrOpenGate(run, node, execution, GateKind.HUMAN_APPROVAL, GateStatus.AWAITING_ASSIGNEE_DECISION);
    }
}
