package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.catalog.workflow.result.HandlerConfig;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

@Service
public class CommandNodeExecutionService {

    public boolean execute(RunStepService stepService, RunEntity run, NodeModel node, NodeExecutionEntity execution) {
        List<java.util.Map<String, Object>> resolvedContext = stepService.resolveExecutionContext(run, node);
        Path nodeExecutionDir = stepService.resolveNodeExecutionRoot(run, execution);
        Path stdoutPath = nodeExecutionDir.resolve("command.stdout.log");
        Path stderrPath = nodeExecutionDir.resolve("command.stderr.log");
        stepService.auditTxService().appendAudit(
                run.getId(),
                execution.getId(),
                null,
                "command_invocation_started",
                ActorType.SYSTEM,
                "runtime",
                stepService.jsonPayloads().mapOf("node_id", node.getId(), "execution_context", resolvedContext));

        java.util.Map<String, String> beforeMutations = stepService.snapshotMutations(run, node.getExpectedMutations());
        java.util.Map<String, java.util.Map<String, String>> beforeGlobProduced = stepService.snapshotGlobProducedArtifacts(run, execution, node.getProducedArtifacts());
        CommandResult commandResult;
        try {
            commandResult = stepService.executeCommand(run, node, stdoutPath, stderrPath);
        } catch (RunStepService.RunCancelledException ex) {
            stepService.nodeExecutionTxService().markNodeExecutionCancelled(run.getId(), execution.getId(), ex.getMessage());
            return false;
        }
        if (stepService.isRunCancelled(run.getId())) {
            stepService.nodeExecutionTxService().markNodeExecutionCancelled(run.getId(), execution.getId(), "Run cancelled by user");
            return false;
        }
        stepService.materializeDeclaredArtifacts(run, node, execution, "command", commandResult);
        stepService.validateNodeOutputs(run, node, execution, beforeMutations, beforeGlobProduced);

        stepService.auditTxService().appendAudit(
                run.getId(),
                execution.getId(),
                null,
                "command_invocation_finished",
                ActorType.SYSTEM,
                "runtime",
                stepService.jsonPayloads().mapOf(
                        "exit_code", commandResult.exitCode(),
                        "stdout_path", commandResult.stdoutPath(),
                        "stderr_path", commandResult.stderrPath(),
                        "stdout", TextUtil.truncate(commandResult.stdout(), 12000),
                        "stderr", TextUtil.truncate(commandResult.stderr(), 12000)));

        String stepSummaryJson = stepService.extractStepSummary(run, execution, commandResult.stdout());
        if (stepSummaryJson != null) {
            stepService.validateStepSummaryOrThrow(stepSummaryJson, "command", node.getId(), execution.getAttemptNo());
        }
        String route = stepService.extractStepSummaryRoute(stepSummaryJson);
        if (stepSummaryJson != null) {
            if (route == null) {
                throw new RunStepService.NodeFailureException(
                        "NODE_SUMMARY_VALIDATION_FAILED",
                        "step-summary route is required for command node: " + node.getId(),
                        false,
                        stepService.jsonPayloads().mapOf(
                                "node_id", node.getId(),
                                "attempt", execution.getAttemptNo(),
                                "required_field", "route"
                        )
                );
            }
            HandlerConfig handler = node.getHandler(route);
            if (handler == null) {
                List<String> availableRoutes = new ArrayList<>(node.getHandlers().keySet());
                stepService.auditTxService().appendAudit(
                        run.getId(), execution.getId(), null,
                        "transition_not_found", ActorType.SYSTEM, "runtime",
                        stepService.jsonPayloads().mapOf("node_id", node.getId(), "requested_route", route, "available_routes", availableRoutes)
                );
                throw new RunStepService.NodeFailureException(
                        "TRANSITION_NOT_FOUND",
                        "Requested route not declared in flow: " + route + " on node " + node.getId(),
                        false,
                        stepService.jsonPayloads().mapOf("requested_route", route, "available_routes", availableRoutes)
                );
            }
            stepService.nodeExecutionTxService().markNodeExecutionSucceeded(run.getId(), execution.getId(), node.getId(), stepSummaryJson);
            Integer maxLoopCount = handler.getMaxLoopCount();
            if (maxLoopCount != null) {
                int completedCount = stepService.nodeExecutionRepository()
                        .countByRunIdAndNodeIdAndStatus(run.getId(), node.getId(), NodeExecutionStatus.SUCCEEDED);
                if (completedCount > maxLoopCount) {
                    stepService.auditTxService().appendAudit(
                            run.getId(), execution.getId(), null,
                            "rework_loop_exhausted", ActorType.SYSTEM, "runtime",
                            stepService.jsonPayloads().mapOf(
                                    "node_id", node.getId(),
                                    "handler", route,
                                    "completed_count", completedCount,
                                    "max_loop_count", maxLoopCount,
                                    "fallback", "on_failure"
                            )
                    );
                    stepService.applyTransition(run, execution, null, node.getHandlerTransition("on_failure"), "on_failure");
                    return true;
                }
            }
            stepService.applyTransition(run, execution, null, handler.getTransition(), route);
            return true;
        }
        stepService.nodeExecutionTxService().markNodeExecutionSucceeded(run.getId(), execution.getId(), node.getId(), stepSummaryJson);
        stepService.applyTransition(run, execution, null, node.getHandlerTransition("on_success"), "on_success");
        return true;
    }
}
