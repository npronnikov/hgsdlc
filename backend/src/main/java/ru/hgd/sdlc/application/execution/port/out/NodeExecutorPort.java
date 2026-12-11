package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.service.LegacyRunStepService;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

public interface NodeExecutorPort {
    String nodeKind();

    boolean execute(
            LegacyRunStepService stepService,
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution
    );
}
