package ru.hgd.sdlc.application.execution.service;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.HandlerConfig;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.service.OwnedCommandNodeExecutionService.CommandOutput;
import ru.hgd.sdlc.application.execution.service.OwnedCommandNodeExecutionService.RunCancelledException;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.Optional;

@Service
public class CommandNodeExecutionService {
    private final OwnedCommandNodeExecutionService ownedCommands;
    private final NodeExecutionTxService nodeExecutionTxService;
    private final RevisitOrchestrationService revisitOrchestrationService;

    public CommandNodeExecutionService(OwnedCommandNodeExecutionService ownedCommands,
            NodeExecutionTxService nodeExecutionTxService, RevisitOrchestrationService revisitOrchestrationService) {
        this.ownedCommands = ownedCommands;
        this.nodeExecutionTxService = nodeExecutionTxService;
        this.revisitOrchestrationService = revisitOrchestrationService;
    }

    public boolean execute(RunStepService stepService, RunEntity run, NodeModel node, NodeExecutionEntity execution) {
        CommandOutput output;
        try {
            output = ownedCommands.invoke(run, node, execution, () -> !stepService.isRunCancelled(run.getId()));
        } catch (RunCancelledException ex) {
            nodeExecutionTxService.markNodeExecutionCancelled(run.getId(), execution.getId(), ex.getMessage());
            return false;
        }
        String stepSummaryJson = output.stepSummaryJson();
        String route = output.route();
        if (stepSummaryJson != null) {
            HandlerConfig handler = node.getHandler(route);
            nodeExecutionTxService.markNodeExecutionSucceeded(run.getId(), execution.getId(), node.getId(), stepSummaryJson);
            var revisit = ownedCommands.resolveRevisit(run, node, execution, output, 0);
            if (revisit.isPresent()) {
                revisitOrchestrationService.revisit(run, execution.getId(), null, revisit.orElseThrow());
                return true;
            }
            stepService.applyTransition(run, execution, null, handler.getTransition(), route);
            return true;
        }
        nodeExecutionTxService.markNodeExecutionSucceeded(run.getId(), execution.getId(), node.getId(), stepSummaryJson);
        stepService.applyTransition(run, execution, null, node.getHandlerTransition(TransitionName.ON_SUCCESS), TransitionName.ON_SUCCESS);
        return true;
    }

    public Optional<CommandOutput> invokeOwned(RunWork work, RunEntity run, NodeModel node, NodeExecutionEntity execution) {
        return ownedCommands.invokeOwned(work, run, node, execution);
    }

    boolean completeOwned(RunStepService steps, RunWork work, RunEntity run, NodeModel node,
            NodeExecutionEntity execution, CommandOutput output) {
        var revisit = ownedCommands.resolveOwnedRevisit(run, node, execution, output);
        if (revisit.isPresent()) {
            return steps.completeOwnedRevisit(work, run, revisit.orElseThrow(), output.stepSummaryJson());
        }
        return steps.completeOwnedNode(work, output.route(), output.stepSummaryJson());
    }
}
