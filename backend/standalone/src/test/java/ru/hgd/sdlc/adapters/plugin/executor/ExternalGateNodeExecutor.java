package ru.hgd.sdlc.adapters.plugin.executor;

import org.springframework.context.annotation.Conditional;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.port.out.NodeExecutorPort;
import ru.hgd.sdlc.application.execution.service.LegacyRunStepService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateRunPreparation;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateTxService;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

/** Pushes the Run branch and leaves the External Gate ready for delivery. */
@Conditional(WorkerExecutionMode.PreviousSchema.class)
@Component
@RequiredArgsConstructor
public class ExternalGateNodeExecutor implements NodeExecutorPort {
    private final ExternalGateRunPreparation preparation;
    private final ExternalGateTxService transactions;

    @Override
    public String nodeKind() {
        return NodeKind.EXTERNAL_GATE;
    }

    @Override
    public boolean execute(LegacyRunStepService steps, RunEntity run, NodeModel node, NodeExecutionEntity execution) {
        var prepared = preparation.prepare(run, node, () -> true).orElseThrow();
        transactions.openExternalGate(run, execution, prepared.binding(), prepared.adapter());
        return false;
    }
}
