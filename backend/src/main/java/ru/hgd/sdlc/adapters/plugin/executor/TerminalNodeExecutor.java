package ru.hgd.sdlc.adapters.plugin.executor;
import ru.hgd.sdlc.application.execution.port.out.NodeExecutorPort;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
public class TerminalNodeExecutor implements NodeExecutorPort {
    @Override
    public String nodeKind() {
        return NodeKind.TERMINAL;
    }
    @Override
    public boolean execute(RunStepService stepService, RunEntity run, NodeModel node, NodeExecutionEntity execution) {
        return stepService.completeTerminalNode(run, node, execution);
    }
}
