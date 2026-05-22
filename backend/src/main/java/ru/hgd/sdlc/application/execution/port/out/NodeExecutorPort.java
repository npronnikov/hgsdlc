package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

public interface NodeExecutorPort {
    String nodeKind();

    boolean execute(
            RunStepService stepService,
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution
    );
}
