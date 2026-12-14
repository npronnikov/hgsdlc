package ru.hgd.sdlc.application.execution.service;

import org.springframework.context.annotation.Conditional;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.exception.NodeFailureException;
import ru.hgd.sdlc.application.execution.port.out.NodeExecutorPort;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

@Conditional(WorkerExecutionMode.PreviousSchema.class)
@Service
public class NodeExecutionRouter {
    private final Map<String, NodeExecutorPort> executorsByKind;

    public NodeExecutionRouter(List<NodeExecutorPort> executors) {
        this.executorsByKind = (executors == null ? List.<NodeExecutorPort>of() : executors)
                .stream()
                .collect(java.util.stream.Collectors.toUnmodifiableMap(
                        NodeExecutorPort::nodeKind,
                        Function.identity(),
                        (left, right) -> left
                ));
    }

    public boolean execute(
            LegacyRunStepService stepService,
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution,
            String nodeKind
    ) {
        NodeExecutorPort executor = executorsByKind.get(nodeKind);
        if (executor == null) {
            throw new NodeFailureException(
                    "UNSUPPORTED_NODE_KIND",
                    "Unsupported node kind: " + nodeKind,
                    true
            );
        }
        return executor.execute(stepService, run, node, execution);
    }
}
