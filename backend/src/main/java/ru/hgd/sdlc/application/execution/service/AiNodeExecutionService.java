package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.HandlerConfig;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.AgentInvocationContext;
import ru.hgd.sdlc.application.execution.AgentSessionCommandMode;
import ru.hgd.sdlc.application.execution.AgentPromptBuilder;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentPort;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class AiNodeExecutionService {

    public boolean execute(RunStepService stepService, RunEntity run, NodeModel node, NodeExecutionEntity execution) {
        FlowModel flowModel = stepService.parseFlowSnapshot(run);
        stepService.renderAiNodeInstructionTemplate(run, flowModel, node);
        RunStepService.ReworkContext reworkContext = resolveReworkContext(stepService, run, node, flowModel);
        List<java.util.Map<String, Object>> resolvedContext = stepService.resolveExecutionContext(run, node);
        List<AgentPromptBuilder.WorkflowProgressEntry> workflowProgress = loadWorkflowProgress(stepService, run.getId());
        CodingAgentPort strategy = stepService.resolveCodingAgentStrategy(flowModel);
        RunStepService.AgentSessionSelection agentSessionSelection = selectAgentSession(stepService, run, node, reworkContext);
        stepService.nodeExecutionTxService().assignAgentSession(
                run.getId(),
                execution.getId(),
                agentSessionSelection.sessionMode(),
                agentSessionSelection.sessionId()
        );
        AgentInvocationContext agentInvocationContext;
        try {
            agentInvocationContext = strategy.materializeWorkspace(new CodingAgentPort.MaterializationRequest(
                    run,
                    flowModel,
                    node,
                    execution,
                    resolvedContext,
                    stepService.resolveProjectRoot(run),
                    stepService.resolveNodeExecutionRoot(run, execution),
                    workflowProgress,
                    agentSessionSelection.commandMode(),
                    agentSessionSelection.sessionId(),
                    reworkContext != null ? reworkContext.reworkInstruction() : null));
        } catch (ru.hgd.sdlc.application.execution.exception.CodingAgentException ex) {
            throw new RunStepService.NodeFailureException(ex.getErrorCode(), ex.getMessage(), false, ex.getDetails());
        }
        stepService.auditTxService().appendAudit(
                run.getId(),
                execution.getId(),
                null,
                "prompt_package_built",
                ActorType.SYSTEM,
                "runtime",
                stepService.executionTraceBuilder().promptPackageBuiltPayload(
                        run.getFlowCanonicalName(),
                        node,
                        execution.getAttemptNo(),
                        agentInvocationContext.promptPackage(),
                        resolvedContext,
                        flowModel,
                        agentInvocationContext.promptPath().toString(),
                        agentInvocationContext.rulePath().toString(),
                        agentInvocationContext.skillsRoot().toString()));
        stepService.auditTxService().appendAudit(
                run.getId(),
                execution.getId(),
                null,
                "agent_invocation_started",
                ActorType.SYSTEM,
                "runtime",
                stepService.executionTraceBuilder().agentInvocationStartedPayload(
                        node,
                        agentInvocationContext.promptPackage().promptChecksum(),
                        agentInvocationContext.workingDirectory().toString(),
                        agentInvocationContext.command(),
                        agentSessionSelection.sessionMode().apiValue(),
                        agentSessionSelection.sessionId()));

        java.util.Map<String, String> beforeMutations = stepService.snapshotMutations(run, node.getExpectedMutations());
        java.util.Map<String, java.util.Map<String, String>> beforeGlobProduced = stepService.snapshotGlobProducedArtifacts(run, execution, node.getProducedArtifacts());
        ru.hgd.sdlc.application.execution.result.CommandResult agentResult;
        try {
            agentResult = stepService.runProcess(
                    run.getId(),
                    agentInvocationContext.command(),
                    agentInvocationContext.workingDirectory(),
                    stepService.settingsService().getAiTimeoutSeconds(),
                    agentInvocationContext.stdoutPath(),
                    agentInvocationContext.stderrPath());
        } catch (ProcessExecutionPort.ProcessCancelledException ex) {
            stepService.nodeExecutionTxService().markNodeExecutionCancelled(run.getId(), execution.getId(), ex.getMessage());
            return false;
        } catch (IOException ex) {
            if (agentSessionSelection.commandMode() == AgentSessionCommandMode.RESUME_PREVIOUS_SESSION) {
                stepService.auditTxService().appendAudit(
                        run.getId(),
                        execution.getId(),
                        null,
                        "agent_session_resume_failed",
                        ActorType.SYSTEM,
                        "runtime",
                        stepService.jsonPayloads().mapOf(
                                "session_id", agentSessionSelection.sessionId(),
                                "node_execution_id", execution.getId(),
                                "reason", ex.getMessage()
                        )
                );
                throw new RunStepService.NodeFailureException("AGENT_SESSION_RESUME_FAILED", ex.getMessage(), false);
            }
            throw new RunStepService.NodeFailureException("AGENT_EXECUTION_FAILED", ex.getMessage(), false);
        }
        if (stepService.isRunCancelled(run.getId())) {
            stepService.nodeExecutionTxService().markNodeExecutionCancelled(run.getId(), execution.getId(), "Run cancelled by user");
            return false;
        }
        if (agentResult.exitCode() != 0) {
            if (agentSessionSelection.commandMode() == AgentSessionCommandMode.RESUME_PREVIOUS_SESSION) {
                stepService.auditTxService().appendAudit(
                        run.getId(),
                        execution.getId(),
                        null,
                        "agent_session_resume_failed",
                        ActorType.SYSTEM,
                        "runtime",
                        stepService.jsonPayloads().mapOf(
                                "session_id", agentSessionSelection.sessionId(),
                                "node_execution_id", execution.getId(),
                                "reason", "exit_code=" + agentResult.exitCode(),
                                "stdout", TextUtil.truncate(agentResult.stdout(), 4000),
                                "stderr", TextUtil.truncate(agentResult.stderr(), 4000)
                        )
                );
                throw new RunStepService.NodeFailureException(
                        "AGENT_SESSION_RESUME_FAILED",
                        capitalize(strategy.codingAgent()) + " session resume failed with exit code " + agentResult.exitCode(),
                        false,
                        stepService.jsonPayloads().mapOf(
                                "exit_code", agentResult.exitCode(),
                                "session_id", agentSessionSelection.sessionId(),
                                "stdout", TextUtil.truncate(agentResult.stdout(), 4000),
                                "stderr", TextUtil.truncate(agentResult.stderr(), 4000))
                );
            }
            throw new RunStepService.NodeFailureException(
                    "AGENT_EXECUTION_FAILED",
                    capitalize(strategy.codingAgent()) + " execution failed with exit code " + agentResult.exitCode(),
                    false,
                    stepService.jsonPayloads().mapOf(
                            "exit_code", agentResult.exitCode(),
                            "stdout", TextUtil.truncate(agentResult.stdout(), 4000),
                            "stderr", TextUtil.truncate(agentResult.stderr(), 4000)));
        }
        stepService.validateNodeOutputs(run, node, execution, beforeMutations, beforeGlobProduced);

        stepService.auditTxService().appendAudit(
                run.getId(),
                execution.getId(),
                null,
                "agent_invocation_finished",
                ActorType.AGENT,
                strategy.codingAgent(),
                stepService.jsonPayloads().mapOf(
                        "node_id", node.getId(),
                        "prompt_checksum", agentInvocationContext.promptPackage().promptChecksum(),
                        "status", "ok",
                        "exit_code", agentResult.exitCode(),
                        "stdout_path", agentResult.stdoutPath(),
                        "stderr_path", agentResult.stderrPath(),
                        "stdout", TextUtil.truncate(agentResult.stdout(), 12000),
                        "stderr", TextUtil.truncate(agentResult.stderr(), 12000)));

        String stepSummaryJson = stepService.extractStepSummary(run, execution, agentResult.stdout());
        if (stepSummaryJson == null) {
            stepService.auditTxService().appendAudit(
                    run.getId(), execution.getId(), null,
                    "step_summary_missing", ActorType.SYSTEM, "runtime",
                    java.util.Map.of(
                            "node_id", node.getId(),
                            "step_summary_path", stepService.resolveStepSummaryPath(run, execution).toString()));
        } else {
            stepService.validateStepSummaryOrThrow(stepSummaryJson, "ai", node.getId(), execution.getAttemptNo());
        }

        String route = stepService.extractStepSummaryRoute(stepSummaryJson);
        String handlerName = route != null ? route : "on_success";
        HandlerConfig handler = node.getHandler(handlerName);
        if (handler == null) {
            List<String> availableRoutes = new ArrayList<>(node.getHandlers().keySet());
            stepService.auditTxService().appendAudit(
                    run.getId(), execution.getId(), null,
                    "transition_not_found", ActorType.SYSTEM, "runtime",
                    stepService.jsonPayloads().mapOf(
                            "node_id", node.getId(),
                            "requested_route", handlerName,
                            "available_routes", availableRoutes
                    )
            );
            throw new RunStepService.NodeFailureException(
                    "TRANSITION_NOT_FOUND",
                    "Requested route not declared in flow: " + handlerName + " on node " + node.getId(),
                    false,
                    stepService.jsonPayloads().mapOf("requested_route", handlerName, "available_routes", availableRoutes)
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
                        "ai_rework_loop_exhausted", ActorType.SYSTEM, "runtime",
                        stepService.jsonPayloads().mapOf(
                                "node_id", node.getId(),
                                "handler", handlerName,
                                "completed_count", completedCount,
                                "max_loop_count", maxLoopCount,
                                "fallback", "on_failure"
                        )
                );
                stepService.applyTransition(run, execution, null, node.getHandlerTransition("on_failure"), "on_failure");
                return true;
            }
        }
        if (!"on_success".equals(handlerName) && !"on_failure".equals(handlerName)) {
            stepService.auditTxService().appendAudit(
                    run.getId(), execution.getId(), null,
                    "ai_rework_requested", ActorType.SYSTEM, "runtime",
                    stepService.jsonPayloads().mapOf(
                            "node_id", node.getId(),
                            "handler", handlerName,
                            "transition", handler.getTransition()
                    )
            );
        }
        stepService.applyTransition(run, execution, null, handler.getTransition(), handlerName);
        return true;
    }

    private RunStepService.ReworkContext resolveReworkContext(
            RunStepService stepService,
            RunEntity run,
            NodeModel node,
            FlowModel flowModel
    ) {
        String currentNodeId = node.getId();

        for (NodeModel flowNode : flowModel.getNodes()) {
            if (flowNode == null) continue;
            String kind = stepService.normalizeNodeKind(flowNode);
            if (!"human_approval".equals(kind) && !"human_input".equals(kind)) continue;
            if (!currentNodeId.equals(flowNode.getHandlerTransition("on_rework"))) continue;

            NodeExecutionEntity latestGateExec = stepService.nodeExecutionRepository()
                    .findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
                            run.getId(), flowNode.getId(), NodeExecutionStatus.SUCCEEDED)
                    .orElse(null);
            if (latestGateExec == null || latestGateExec.getStepSummaryJson() == null) continue;

            if (!"on_rework".equals(stepService.extractStepSummaryRoute(latestGateExec.getStepSummaryJson()))) continue;

            String reworkInstruction = stepService.extractStringFromJson(latestGateExec.getStepSummaryJson(), "rework_instruction");
            String sessionPolicy = stepService.extractStringFromJson(latestGateExec.getStepSummaryJson(), "session_policy");
            return new RunStepService.ReworkContext(reworkInstruction, sessionPolicy);
        }

        for (NodeModel flowNode : flowModel.getNodes()) {
            if (flowNode == null) continue;
            if (!"ai".equals(stepService.normalizeNodeKind(flowNode))) continue;

            for (Map.Entry<String, HandlerConfig> entry : flowNode.getHandlers().entrySet()) {
                String handlerName = entry.getKey();
                if ("on_success".equals(handlerName) || "on_failure".equals(handlerName)) continue;
                if (!currentNodeId.equals(entry.getValue().getTransition())) continue;

                NodeExecutionEntity latestExec = stepService.nodeExecutionRepository()
                        .findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
                                run.getId(), flowNode.getId(), NodeExecutionStatus.SUCCEEDED)
                        .orElse(null);
                if (latestExec == null) continue;
                if (!handlerName.equals(stepService.extractStepSummaryRoute(latestExec.getStepSummaryJson()))) continue;

                String sessionPolicy = TextUtil.trimToNull(entry.getValue().getSessionPolicy());
                if (sessionPolicy == null) sessionPolicy = "resume_previous_session";
                return new RunStepService.ReworkContext(null, sessionPolicy);
            }
        }

        return null;
    }

    private RunStepService.AgentSessionSelection selectAgentSession(
            RunStepService stepService,
            RunEntity run,
            NodeModel node,
            RunStepService.ReworkContext reworkContext
    ) {
        AiSessionMode runSessionMode = run.getAiSessionMode() == null
                ? AiSessionMode.ISOLATED_ATTEMPT_SESSIONS
                : run.getAiSessionMode();

        if (runSessionMode == AiSessionMode.SHARED_RUN_SESSION) {
            String runSessionId = TextUtil.trimToNull(run.getRunSessionId());
            if (runSessionId == null) {
                throw new RunStepService.NodeFailureException(
                        "RUN_SESSION_NOT_INITIALIZED",
                        "shared_run_session requires run_session_id",
                        false
                );
            }
            AgentSessionCommandMode commandMode = stepService.nodeExecutionRepository()
                    .existsByRunIdAndAgentSessionId(run.getId(), runSessionId)
                    ? AgentSessionCommandMode.RESUME_PREVIOUS_SESSION
                    : AgentSessionCommandMode.NEW_SESSION;
            return new RunStepService.AgentSessionSelection(runSessionMode, commandMode, runSessionId);
        }

        if (reworkContext != null && "resume_previous_session".equals(reworkContext.sessionPolicy())) {
            String previousSessionId = stepService.nodeExecutionRepository()
                    .findFirstByRunIdAndNodeIdAndAgentSessionIdIsNotNullOrderByAttemptNoDesc(run.getId(), node.getId())
                    .map(NodeExecutionEntity::getAgentSessionId)
                    .map(TextUtil::trimToNull)
                    .orElse(null);
            if (previousSessionId == null) {
                throw new RunStepService.NodeFailureException(
                        "AGENT_SESSION_RESUME_FAILED",
                        "Requested resume_previous_session, but previous agent session was not found for node: " + node.getId(),
                        false
                );
            }
            return new RunStepService.AgentSessionSelection(
                    runSessionMode,
                    AgentSessionCommandMode.RESUME_PREVIOUS_SESSION,
                    previousSessionId
            );
        }

        return new RunStepService.AgentSessionSelection(
                runSessionMode,
                AgentSessionCommandMode.NEW_SESSION,
                UUID.randomUUID().toString()
        );
    }

    private List<AgentPromptBuilder.WorkflowProgressEntry> loadWorkflowProgress(RunStepService stepService, UUID runId) {
        List<NodeExecutionEntity> executions = stepService.nodeExecutionRepository()
                .findByRunIdAndNodeKindAndStatusAndStepSummaryJsonIsNotNullOrderByStartedAtAsc(
                        runId, "ai", NodeExecutionStatus.SUCCEEDED);
        List<AgentPromptBuilder.WorkflowProgressEntry> result = new ArrayList<>();
        for (int i = 0; i < executions.size(); i++) {
            NodeExecutionEntity exec = executions.get(i);
            String summary = extractFirstAction(stepService, exec.getStepSummaryJson());
            if (summary != null) {
                result.add(new AgentPromptBuilder.WorkflowProgressEntry(i + 1, exec.getNodeId(), summary));
            }
        }
        return result;
    }

    private String extractFirstAction(RunStepService stepService, String stepSummaryJson) {
        if (stepSummaryJson == null) {
            return null;
        }
        try {
            com.fasterxml.jackson.databind.JsonNode root = stepService.objectMapper().readTree(stepSummaryJson);
            com.fasterxml.jackson.databind.JsonNode actions = root.path("actions");
            if (actions.isArray() && !actions.isEmpty()) {
                String action = actions.get(0).asText("").trim();
                return action.isEmpty() ? null : action;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private String capitalize(String value) {
        String normalized = TextUtil.trimToNull(value);
        if (normalized == null) {
            return "Agent";
        }
        return Character.toUpperCase(normalized.charAt(0)) + normalized.substring(1);
    }
}
