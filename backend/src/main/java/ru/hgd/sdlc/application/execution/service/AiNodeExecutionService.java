package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.HandlerConfig;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.AgentInvocationContext;
import ru.hgd.sdlc.application.execution.AgentPromptBuilder;
import ru.hgd.sdlc.application.execution.AgentSessionCommandMode;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.ExecutionTraceBuilder;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.support.AttemptArtifactPolicy;
import ru.hgd.sdlc.application.execution.support.AgentWorkspaceQuarantineService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.TokenUsageCaptureService;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentPort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RevisitDecision;
import ru.hgd.sdlc.domain.execution.ReworkSessionPolicy;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.catalog.workflow.RoutingType;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

@Service
public class AiNodeExecutionService {

    private static final Logger log = LoggerFactory.getLogger(AiNodeExecutionService.class);

    private final InstructionTemplateRenderer instructionTemplateRenderer;
    private final StepContextResolver stepContextResolver;
    private final NodeExecutionSupportService nodeExecutionSupportService;
    private final NodeExecutionTxService nodeExecutionTxService;
    private final RunStateTxService runStateTxService;
    private final AuditTxService auditTxService;
    private final ExecutionTraceBuilder executionTraceBuilder;
    private final ProcessExecutionPort processExecutionPort;
    private final SettingsService settingsService;
    private final RunWorkspacePaths runWorkspacePaths;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionRunRepository runRepository;
    private final JsonPayloads jsonPayloads;
    private final ObjectMapper objectMapper;
    private final RevisitOrchestrationService revisitOrchestrationService;
    private final TokenUsageCaptureService tokenUsageCaptureService;
    private final AgentWorkspaceQuarantineService agentWorkspaceQuarantineService;
    private final RunWorkspaceBootstrap runWorkspaceBootstrap;
    private final Map<String, CodingAgentPort> codingAgentStrategiesByAgentId;

    public AiNodeExecutionService(
            InstructionTemplateRenderer instructionTemplateRenderer,
            StepContextResolver stepContextResolver,
            NodeExecutionSupportService nodeExecutionSupportService,
            NodeExecutionTxService nodeExecutionTxService,
            RunStateTxService runStateTxService,
            AuditTxService auditTxService,
            ExecutionTraceBuilder executionTraceBuilder,
            ProcessExecutionPort processExecutionPort,
            SettingsService settingsService,
            RunWorkspacePaths runWorkspacePaths,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            ExecutionRunRepository runRepository,
            JsonPayloads jsonPayloads,
            ObjectMapper objectMapper,
            RevisitOrchestrationService revisitOrchestrationService,
            TokenUsageCaptureService tokenUsageCaptureService,
            AgentWorkspaceQuarantineService agentWorkspaceQuarantineService,
            RunWorkspaceBootstrap runWorkspaceBootstrap,
            List<CodingAgentPort> codingAgentStrategies
    ) {
        this.instructionTemplateRenderer = instructionTemplateRenderer;
        this.stepContextResolver = stepContextResolver;
        this.nodeExecutionSupportService = nodeExecutionSupportService;
        this.nodeExecutionTxService = nodeExecutionTxService;
        this.runStateTxService = runStateTxService;
        this.auditTxService = auditTxService;
        this.executionTraceBuilder = executionTraceBuilder;
        this.processExecutionPort = processExecutionPort;
        this.settingsService = settingsService;
        this.runWorkspacePaths = runWorkspacePaths;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.runRepository = runRepository;
        this.jsonPayloads = jsonPayloads;
        this.objectMapper = objectMapper;
        this.revisitOrchestrationService = revisitOrchestrationService;
        this.tokenUsageCaptureService = tokenUsageCaptureService;
        this.agentWorkspaceQuarantineService = agentWorkspaceQuarantineService;
        this.runWorkspaceBootstrap = runWorkspaceBootstrap;
        this.codingAgentStrategiesByAgentId = (codingAgentStrategies == null ? List.<CodingAgentPort>of()
                : codingAgentStrategies)
                .stream()
                .collect(java.util.stream.Collectors.toUnmodifiableMap(
                        strategy -> TextUtil.normalize(strategy.codingAgent()),
                        Function.identity(),
                        (left, right) -> left));
    }

    public boolean execute(RunStepService stepService, RunEntity run, NodeModel node, NodeExecutionEntity execution) {
        FlowModel flowModel = parseFlowSnapshot(run);
        renderAiNodeInstructionTemplate(run, flowModel, node);
        ReworkContext reworkContext = resolveReworkContext(run, node, flowModel);
        AttemptArtifactPolicy attemptArtifactPolicy = nodeExecutionSupportService.resolveAttemptArtifactPolicy(run, node, execution);
        nodeExecutionSupportService.carryForwardRunScopedProducedArtifacts(run, node, execution, attemptArtifactPolicy);
        List<Map<String, Object>> resolvedContext = nodeExecutionSupportService.resolveExecutionContext(run, node);
        List<AgentPromptBuilder.WorkflowProgressEntry> workflowProgress = loadWorkflowProgress(run.getId());
        CodingAgentPort strategy = resolveCodingAgentStrategy(flowModel);
        AgentSessionSelection agentSessionSelection = selectAgentSession(run, node, strategy.codingAgent(), reworkContext);
        if (agentSessionSelection.sessionId() != null) {
            nodeExecutionTxService.assignAgentSession(
                    run.getId(),
                    execution.getId(),
                    agentSessionSelection.sessionMode(),
                    agentSessionSelection.sessionId()
            );
        }
        AgentInvocationContext agentInvocationContext;
        Path projectRoot = runWorkspacePaths.resolveProjectRoot(run);
        boolean runtimeWorkspacePrepared = false;
        try {
            String rulesPolicy = resolveRulesPolicy(strategy.codingAgent());
            quarantineWorkspace(run, projectRoot, rulesPolicy);
            runtimeWorkspacePrepared = true;
            materializeWorkspaceSettings(run, projectRoot);
            try {
                agentInvocationContext = strategy.materializeWorkspace(new CodingAgentPort.MaterializationRequest(
                        run,
                        flowModel,
                        node,
                        execution,
                        resolvedContext,
                        projectRoot,
                        runWorkspacePaths.resolveNodeExecutionRoot(run, execution),
                        workflowProgress,
                        agentSessionSelection.commandMode(),
                        agentSessionSelection.sessionId(),
                        node.getModel(),
                        rulesPolicy));
            } catch (ru.hgd.sdlc.application.execution.exception.CodingAgentException ex) {
                throw new RunStepService.NodeFailureException(ex.getErrorCode(), ex.getMessage(), false, ex.getDetails());
            }
        auditTxService.appendAudit(
                run.getId(),
                execution.getId(),
                null,
                "prompt_package_built",
                ActorType.SYSTEM,
                "runtime",
                executionTraceBuilder.promptPackageBuiltPayload(
                        run.getFlowCanonicalName(),
                        node,
                        execution.getAttemptNo(),
                        agentInvocationContext.promptPackage(),
                        resolvedContext,
                        flowModel,
                        agentInvocationContext.promptPath().toString(),
                        agentInvocationContext.rulePath().toString(),
                        agentInvocationContext.skillsRoot().toString()));
        auditTxService.appendAudit(
                run.getId(),
                execution.getId(),
                null,
                "agent_invocation_started",
                ActorType.SYSTEM,
                "runtime",
                executionTraceBuilder.agentInvocationStartedPayload(
                        node,
                        agentInvocationContext.promptPackage().promptChecksum(),
                        agentInvocationContext.workingDirectory().toString(),
                        agentInvocationContext.command(),
                        agentSessionSelection.sessionMode().apiValue(),
                        agentSessionSelection.sessionId(),
                        agentSessionSelection.resumeStrategy(),
                        agentSessionSelection.sessionLookup()));

        Map<String, Map<String, String>> beforeMutations = nodeExecutionSupportService.snapshotMutations(run, node.getExpectedMutations());
        Map<String, Map<String, String>> beforeGlobProduced = nodeExecutionSupportService.snapshotGlobProducedArtifacts(
                run,
                execution,
                node.getProducedArtifacts());
        Map<String, String> beforeExplicitProduced = nodeExecutionSupportService.snapshotExplicitProducedArtifacts(
                run,
                execution,
                node.getProducedArtifacts());
        ru.hgd.sdlc.application.execution.result.CommandResult agentResult;
        try {
            agentResult = runProcess(
                    run.getId(),
                    agentInvocationContext.command(),
                    agentInvocationContext.workingDirectory(),
                    settingsService.getAiTimeoutSeconds(),
                    agentInvocationContext.stdoutPath(),
                    agentInvocationContext.stderrPath());
        } catch (ProcessExecutionPort.ProcessCancelledException ex) {
            tokenUsageCaptureService.captureAfterAiInvocation(
                    run,
                    execution,
                    strategy.codingAgent(),
                    agentInvocationContext.stdoutPath(),
                    agentInvocationContext.stderrPath(),
                    null
            );
            nodeExecutionTxService.markNodeExecutionCancelled(run.getId(), execution.getId(), ex.getMessage());
            return false;
        } catch (IOException ex) {
            tokenUsageCaptureService.captureAfterAiInvocation(
                    run,
                    execution,
                    strategy.codingAgent(),
                    agentInvocationContext.stdoutPath(),
                    agentInvocationContext.stderrPath(),
                    null
            );
            if (agentSessionSelection.commandMode() == AgentSessionCommandMode.RESUME_PREVIOUS_SESSION) {
                auditTxService.appendAudit(
                        run.getId(),
                        execution.getId(),
                        null,
                        "agent_session_resume_failed",
                        ActorType.SYSTEM,
                        "runtime",
                        jsonPayloads.mapOf(
                                "session_id", agentSessionSelection.sessionId(),
                                "resume_strategy", agentSessionSelection.resumeStrategy(),
                                "session_lookup", agentSessionSelection.sessionLookup(),
                                "node_execution_id", execution.getId(),
                                "reason", ex.getMessage()
                        )
                );
                throw new RunStepService.NodeFailureException("AGENT_SESSION_RESUME_FAILED", ex.getMessage(), false);
            }
            throw new RunStepService.NodeFailureException("AGENT_EXECUTION_FAILED", ex.getMessage(), false);
        }
        tokenUsageCaptureService.captureAfterAiInvocation(
                run,
                execution,
                strategy.codingAgent(),
                agentInvocationContext.stdoutPath(),
                agentInvocationContext.stderrPath(),
                agentResult.exitCode()
        );
        if (isRunCancelled(run.getId())) {
            nodeExecutionTxService.markNodeExecutionCancelled(run.getId(), execution.getId(), "Run cancelled by user");
            return false;
        }
        if (agentResult.exitCode() != 0) {
            if (agentSessionSelection.commandMode() == AgentSessionCommandMode.RESUME_PREVIOUS_SESSION) {
                auditTxService.appendAudit(
                        run.getId(),
                        execution.getId(),
                        null,
                        "agent_session_resume_failed",
                        ActorType.SYSTEM,
                        "runtime",
                        jsonPayloads.mapOf(
                                "session_id", agentSessionSelection.sessionId(),
                                "resume_strategy", agentSessionSelection.resumeStrategy(),
                                "session_lookup", agentSessionSelection.sessionLookup(),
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
                        jsonPayloads.mapOf(
                                "exit_code", agentResult.exitCode(),
                                "session_id", agentSessionSelection.sessionId(),
                                "resume_strategy", agentSessionSelection.resumeStrategy(),
                                "session_lookup", agentSessionSelection.sessionLookup(),
                                "stdout", TextUtil.truncate(agentResult.stdout(), 4000),
                                "stderr", TextUtil.truncate(agentResult.stderr(), 4000))
                );
            }
            throw new RunStepService.NodeFailureException(
                    "AGENT_EXECUTION_FAILED",
                    capitalize(strategy.codingAgent()) + " execution failed with exit code " + agentResult.exitCode(),
                    false,
                    jsonPayloads.mapOf(
                            "exit_code", agentResult.exitCode(),
                            "stdout", TextUtil.truncate(agentResult.stdout(), 4000),
                            "stderr", TextUtil.truncate(agentResult.stderr(), 4000)));
        }
        nodeExecutionSupportService.validateNodeOutputs(
                run,
                node,
                execution,
                beforeMutations,
                beforeGlobProduced,
                beforeExplicitProduced,
                attemptArtifactPolicy
        );

        auditTxService.appendAudit(
                run.getId(),
                execution.getId(),
                null,
                "agent_invocation_finished",
                ActorType.AGENT,
                strategy.codingAgent(),
                jsonPayloads.mapOf(
                        "node_id", node.getId(),
                        "prompt_checksum", agentInvocationContext.promptPackage().promptChecksum(),
                        "status", "ok",
                        "exit_code", agentResult.exitCode(),
                        "stdout_path", agentResult.stdoutPath(),
                        "stderr_path", agentResult.stderrPath(),
                        "stdout", TextUtil.truncate(agentResult.stdout(), 12000),
                        "stderr", TextUtil.truncate(agentResult.stderr(), 12000)));

        String stepSummaryJson = nodeExecutionSupportService.extractStepSummary(run, execution, agentResult.stdout());
        if (stepSummaryJson == null) {
            auditTxService.appendAudit(
                    run.getId(), execution.getId(), null,
                    "step_summary_missing", ActorType.SYSTEM, "runtime",
                    Map.of(
                            "node_id", node.getId(),
                            "step_summary_path", nodeExecutionSupportService.resolveStepSummaryPath(run, execution).toString()));
        } else {
            nodeExecutionSupportService.validateStepSummaryOrThrow(stepSummaryJson, NodeKind.AI, node.getId(), execution.getAttemptNo());
        }

        String taskRef = nodeExecutionSupportService.extractStepSummaryTaskRef(stepSummaryJson);
        if (taskRef != null && !taskRef.isBlank()) {
            runStateTxService.recordTaskRef(run.getId(), taskRef);
        }

        String route = nodeExecutionSupportService.extractStepSummaryRoute(stepSummaryJson);
        String routingType = normalizeRoutingType(node.getRoutingType());
        String handlerName;
        if (RoutingType.STATIC.equals(routingType)) {
            handlerName = TransitionName.ON_SUCCESS;
            if (route != null) {
                auditTxService.appendAudit(
                        run.getId(),
                        execution.getId(),
                        null,
                        "ai_static_route_ignored",
                        ActorType.SYSTEM,
                        "runtime",
                        jsonPayloads.mapOf(
                                "node_id", node.getId(),
                                "route", route,
                                "routing_type", routingType
                        )
                );
            }
        } else if (RoutingType.DYNAMIC.equals(routingType)) {
            if (route == null) {
                throw new RunStepService.NodeFailureException(
                        "TRANSITION_NOT_FOUND",
                        "step-summary route is required for AI dynamic node: " + node.getId(),
                        false,
                        jsonPayloads.mapOf(
                                "node_id", node.getId(),
                                "routing_type", routingType,
                                "required_field", "route"
                        )
                );
            }
            handlerName = route;
        } else {
            throw new RunStepService.NodeFailureException(
                    "INVALID_ROUTING_TYPE",
                    "Unsupported routing_type for AI node: " + node.getId(),
                    false,
                    jsonPayloads.mapOf("node_id", node.getId(), "routing_type", node.getRoutingType())
            );
        }
        HandlerConfig handler = node.getHandler(handlerName);
        if (handler == null) {
            List<String> availableRoutes = new ArrayList<>(node.getHandlers().keySet());
            auditTxService.appendAudit(
                    run.getId(), execution.getId(), null,
                    "transition_not_found", ActorType.SYSTEM, "runtime",
                    jsonPayloads.mapOf(
                            "node_id", node.getId(),
                            "requested_route", handlerName,
                            "available_routes", availableRoutes
                    )
            );
            throw new RunStepService.NodeFailureException(
                    "TRANSITION_NOT_FOUND",
                    "Requested route not declared in flow: " + handlerName + " on node " + node.getId(),
                    false,
                    jsonPayloads.mapOf("requested_route", handlerName, "available_routes", availableRoutes)
            );
        }
        nodeExecutionTxService.markNodeExecutionSucceeded(run.getId(), execution.getId(), node.getId(), stepSummaryJson);
        Integer maxLoopCount = handler.getMaxLoopCount();
            if (maxLoopCount != null) {
                int completedCount = nodeExecutionRepository
                        .countByRunIdAndNodeIdAndStatus(run.getId(), node.getId(), NodeExecutionStatus.SUCCEEDED);
                if (completedCount > maxLoopCount) {
                    auditTxService.appendAudit(
                        run.getId(), execution.getId(), null,
                        "ai_rework_loop_exhausted", ActorType.SYSTEM, "runtime",
                        jsonPayloads.mapOf(
                                "node_id", node.getId(),
                                "handler", handlerName,
                                "completed_count", completedCount,
                                "max_loop_count", maxLoopCount
                        )
                );
                throw new RunStepService.NodeFailureException(
                        "MAX_LOOP_COUNT_EXCEEDED",
                        "Max loop count exceeded for handler " + handlerName + " on node " + node.getId(),
                        false,
                        jsonPayloads.mapOf(
                                "node_id", node.getId(),
                                "handler", handlerName,
                                "completed_count", completedCount,
                                "max_loop_count", maxLoopCount
                        )
                );
            }
        }
        if (!TransitionName.ON_SUCCESS.equals(handlerName) && !TransitionName.ON_FAILURE.equals(handlerName)) {
            auditTxService.appendAudit(
                    run.getId(), execution.getId(), null,
                    "ai_rework_requested", ActorType.SYSTEM, "runtime",
                    jsonPayloads.mapOf(
                            "node_id", node.getId(),
                            "handler", handlerName,
                        "transition", handler.getTransition()
                    )
            );
        }
        boolean revisitRoute = TransitionName.ON_REWORK.equals(handlerName)
                || handler.getKeepChanges() != null
                || handler.getSessionPolicy() != null;
        if (revisitRoute) {
            ReworkSessionPolicy sessionPolicy = resolveReworkSessionPolicy(handler, node.getId(), handlerName);
            RevisitDecision decision = new RevisitDecision(
                    node.getId(),
                    handlerName,
                    handler.getTransition(),
                    !Boolean.FALSE.equals(handler.getKeepChanges()),
                    sessionPolicy,
                    nodeExecutionSupportService.extractStringFromJson(stepSummaryJson, "rework_instruction"),
                    null
            );
            revisitOrchestrationService.revisit(run, execution.getId(), null, decision);
            return true;
        }
        stepService.applyTransition(run, execution, null, handler.getTransition(), handlerName);
        return true;
        } finally {
            if (runtimeWorkspacePrepared) {
                restoreProjectView(run, projectRoot);
            }
        }
    }

    /**
     * Resolves the effective rules policy exactly once per AI-node entry. The value is then
     * passed to both quarantine and workspace materialization so a settings change made while
     * the node is running cannot make the two steps disagree.
     */
    private String resolveRulesPolicy(String codingAgent) {
        try {
            return settingsService.getRuntimeAgentRulesPolicy(codingAgent);
        } catch (RuntimeException ex) {
            throw new RunStepService.NodeFailureException("AGENT_WORKSPACE_FAILED", ex.getMessage(), false);
        }
    }

    private void quarantineWorkspace(RunEntity run, Path projectRoot, String rulesPolicy) {
        try {
            agentWorkspaceQuarantineService.quarantineCurrentAgentWorkspace(run, projectRoot, rulesPolicy);
        } catch (ValidationException ex) {
            throw new RunStepService.NodeFailureException("AGENT_WORKSPACE_FAILED", ex.getMessage(), false);
        } catch (RuntimeException ex) {
            throw new RunStepService.NodeFailureException("AGENT_WORKSPACE_FAILED", ex.getMessage(), false);
        }
    }

    private void materializeWorkspaceSettings(RunEntity run, Path projectRoot) {
        try {
            runWorkspaceBootstrap.materializeAgentSettingsJson(run, projectRoot);
        } catch (ValidationException ex) {
            throw new RunStepService.NodeFailureException("AGENT_WORKSPACE_FAILED", ex.getMessage(), false);
        } catch (RuntimeException ex) {
            throw new RunStepService.NodeFailureException("AGENT_WORKSPACE_FAILED", ex.getMessage(), false);
        }
    }

    private void restoreProjectView(RunEntity run, Path projectRoot) {
        try {
            agentWorkspaceQuarantineService.restoreForPublish(run, projectRoot);
        } catch (Exception ex) {
            log.error("Quarantine restore failed for run {}, workspace may be dirty: {}", run.getId(), ex.getMessage(), ex);
        }
    }

    private String normalizeRoutingType(String routingType) {
        if (routingType == null) {
            return null;
        }
        return routingType.trim().toLowerCase().replace(' ', '_').replace('-', '_');
    }

    private ReworkContext resolveReworkContext(
            RunEntity run,
            NodeModel node,
            FlowModel flowModel
    ) {
        String currentNodeId = node.getId();

        for (NodeModel flowNode : flowModel.getNodes()) {
            if (flowNode == null) {
                continue;
            }
            String kind = normalizeNodeKind(flowNode);
            if (!NodeKind.HUMAN_APPROVAL.equals(kind) && !NodeKind.HUMAN_INPUT.equals(kind)) {
                continue;
            }
            if (!currentNodeId.equals(flowNode.getHandlerTransition(TransitionName.ON_REWORK))) {
                continue;
            }

            NodeExecutionEntity latestGateExec = nodeExecutionRepository
                    .findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
                            run.getId(), flowNode.getId(), NodeExecutionStatus.SUCCEEDED)
                    .orElse(null);
            if (latestGateExec == null || latestGateExec.getStepSummaryJson() == null) {
                continue;
            }

            if (!TransitionName.ON_REWORK.equals(nodeExecutionSupportService.extractStepSummaryRoute(latestGateExec.getStepSummaryJson()))) {
                continue;
            }

            String sessionPolicy = nodeExecutionSupportService.extractStringFromJson(
                    latestGateExec.getStepSummaryJson(),
                    "session_policy");
            return new ReworkContext(sessionPolicy);
        }

        for (NodeModel flowNode : flowModel.getNodes()) {
            if (flowNode == null) {
                continue;
            }
            if (!NodeKind.AI.equals(normalizeNodeKind(flowNode))) {
                continue;
            }

            for (Map.Entry<String, HandlerConfig> entry : flowNode.getHandlers().entrySet()) {
                String handlerName = entry.getKey();
                if (TransitionName.ON_SUCCESS.equals(handlerName) || TransitionName.ON_FAILURE.equals(handlerName)) {
                    continue;
                }
                if (!currentNodeId.equals(entry.getValue().getTransition())) {
                    continue;
                }

                NodeExecutionEntity latestExec = nodeExecutionRepository
                        .findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
                                run.getId(), flowNode.getId(), NodeExecutionStatus.SUCCEEDED)
                        .orElse(null);
                if (latestExec == null) {
                    continue;
                }
                if (!handlerName.equals(nodeExecutionSupportService.extractStepSummaryRoute(latestExec.getStepSummaryJson()))) {
                    continue;
                }

                String sessionPolicy = TextUtil.trimToNull(entry.getValue().getSessionPolicy());
                if (sessionPolicy == null) {
                    sessionPolicy = "resume_previous_session";
                }
                return new ReworkContext(sessionPolicy);
            }
        }

        return null;
    }

    AgentSessionSelection selectAgentSession(
            RunEntity run,
            NodeModel node,
            String codingAgent,
            ReworkContext reworkContext
    ) {
        AiSessionMode runSessionMode = run.getAiSessionMode() == null
                ? AiSessionMode.ISOLATED_ATTEMPT_SESSIONS
                : run.getAiSessionMode();
        String normalizedCodingAgent = TextUtil.normalize(codingAgent);
        boolean codexAgent = "codex".equals(normalizedCodingAgent);

        if (runSessionMode == AiSessionMode.SHARED_RUN_SESSION) {
            if (codexAgent) {
                throw new RunStepService.NodeFailureException(
                        "AI_SESSION_MODE_NOT_SUPPORTED",
                        "shared_run_session is not supported for codex; use isolated_attempt_sessions",
                        false
                );
            }
            String runSessionId = TextUtil.trimToNull(run.getRunSessionId());
            if (runSessionId == null) {
                throw new RunStepService.NodeFailureException(
                        "RUN_SESSION_NOT_INITIALIZED",
                        "shared_run_session requires run_session_id",
                        false
                );
            }
            AgentSessionCommandMode commandMode = nodeExecutionRepository
                    .existsByRunIdAndAgentSessionId(run.getId(), runSessionId)
                    ? AgentSessionCommandMode.RESUME_PREVIOUS_SESSION
                    : AgentSessionCommandMode.NEW_SESSION;
            return new AgentSessionSelection(
                    runSessionMode,
                    commandMode,
                    runSessionId,
                    commandMode == AgentSessionCommandMode.RESUME_PREVIOUS_SESSION ? "explicit" : null,
                    "run_session"
            );
        }

        if (reworkContext != null && "resume_previous_session".equals(reworkContext.sessionPolicy())) {
            String previousSessionId = nodeExecutionRepository
                    .findFirstByRunIdAndNodeIdAndStatusAndAgentSessionIdIsNotNullOrderByAttemptNoDesc(
                            run.getId(),
                            node.getId(),
                            NodeExecutionStatus.SUCCEEDED
                    )
                    .map(NodeExecutionEntity::getAgentSessionId)
                    .map(TextUtil::trimToNull)
                    .orElse(null);
            if (previousSessionId == null && !codexAgent) {
                throw new RunStepService.NodeFailureException(
                        "AGENT_SESSION_RESUME_FAILED",
                        "Requested resume_previous_session, but previous agent session was not found for node: " + node.getId(),
                        false
                );
            }
            return new AgentSessionSelection(
                    runSessionMode,
                    AgentSessionCommandMode.RESUME_PREVIOUS_SESSION,
                    previousSessionId,
                    previousSessionId == null ? "last" : "explicit",
                    previousSessionId == null ? "codex_last" : "previous_execution"
            );
        }

        if (codexAgent) {
            return new AgentSessionSelection(
                    runSessionMode,
                    AgentSessionCommandMode.NEW_SESSION,
                    null,
                    null,
                    null
            );
        }
        return new AgentSessionSelection(
                runSessionMode,
                AgentSessionCommandMode.NEW_SESSION,
                UUID.randomUUID().toString(),
                null,
                "generated"
        );
    }

    private List<AgentPromptBuilder.WorkflowProgressEntry> loadWorkflowProgress(UUID runId) {
        List<NodeExecutionEntity> executions = nodeExecutionRepository
                .findByRunIdAndNodeKindAndStatusAndStepSummaryJsonIsNotNullOrderByStartedAtAsc(
                        runId, NodeKind.AI, NodeExecutionStatus.SUCCEEDED);
        List<AgentPromptBuilder.WorkflowProgressEntry> result = new ArrayList<>();
        for (int i = 0; i < executions.size(); i++) {
            NodeExecutionEntity exec = executions.get(i);
            String summary = extractFirstAction(exec.getStepSummaryJson());
            if (summary != null) {
                result.add(new AgentPromptBuilder.WorkflowProgressEntry(i + 1, exec.getNodeId(), summary));
            }
        }
        return result;
    }

    private String extractFirstAction(String stepSummaryJson) {
        if (stepSummaryJson == null) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(stepSummaryJson);
            JsonNode actions = root.path("actions");
            if (actions.isArray() && !actions.isEmpty()) {
                String action = actions.get(0).asText("").trim();
                return action.isEmpty() ? null : action;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private CodingAgentPort resolveCodingAgentStrategy(FlowModel flowModel) {
        String flowCodingAgent = TextUtil.normalize(TextUtil.trimToNull(flowModel.getCodingAgent()));
        String runtimeCodingAgent = TextUtil.normalize(TextUtil.trimToNull(settingsService.getRuntimeCodingAgent()));
        if (!runtimeCodingAgent.equals(flowCodingAgent)) {
            throw new RunStepService.NodeFailureException(
                    "CODING_AGENT_MISMATCH",
                    "Flow coding_agent does not match runtime settings: flow=" + flowCodingAgent + ", runtime="
                            + runtimeCodingAgent,
                    false);
        }
        CodingAgentPort strategy = codingAgentStrategiesByAgentId.get(runtimeCodingAgent);
        if (strategy == null) {
            throw new RunStepService.NodeFailureException(
                    "UNSUPPORTED_CODING_AGENT",
                    "Runtime coding_agent is not implemented: " + runtimeCodingAgent,
                    false);
        }
        return strategy;
    }

    private void renderAiNodeInstructionTemplate(RunEntity run, FlowModel flowModel, NodeModel node) {
        String instruction = node == null ? null : node.getInstruction();
        if (!instructionTemplateRenderer.hasTemplateSyntax(instruction)) {
            return;
        }
        try {
            Map<String, Object> model = stepContextResolver.resolve(run, flowModel);
            String renderedInstruction = instructionTemplateRenderer.renderInstruction(instruction, model);
            node.setInstruction(renderedInstruction);
        } catch (InstructionTemplateRenderer.TemplateRenderException ex) {
            throw new RunStepService.NodeFailureException(
                    ex.getErrorCode(),
                    ex.getMessage(),
                    false
            );
        }
    }

    private ru.hgd.sdlc.application.execution.result.CommandResult runProcess(
            UUID runId,
            List<String> command,
            java.nio.file.Path workingDirectory,
            int timeoutSeconds,
            java.nio.file.Path stdoutPath,
            java.nio.file.Path stderrPath) throws IOException {
        ProcessExecutionPort.ProcessExecutionResult result = processExecutionPort.execute(
                new ProcessExecutionPort.ProcessExecutionRequest(
                        runId,
                        command,
                        workingDirectory,
                        timeoutSeconds,
                        stdoutPath,
                        stderrPath,
                        true));
        return new ru.hgd.sdlc.application.execution.result.CommandResult(
                result.exitCode(),
                result.stdout(),
                result.stderr(),
                result.stdoutPath(),
                result.stderrPath());
    }

    private boolean isRunCancelled(UUID runId) {
        return runRepository.findById(runId)
                .map(runEntity -> runEntity.getStatus() == RunStatus.CANCELLED)
                .orElse(false);
    }

    private FlowModel parseFlowSnapshot(RunEntity run) {
        try {
            return objectMapper.readValue(run.getFlowSnapshotJson(), FlowModel.class);
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Invalid run flow_snapshot_json");
        }
    }

    private String normalizeNodeKind(NodeModel node) {
        String kind = TextUtil.trimToNull(node.getNodeKind());
        if (kind == null) {
            kind = TextUtil.trimToNull(node.getType());
        }
        if (kind == null && node.getGateKind() != null) {
            kind = node.getGateKind();
        }
        if (kind == null) {
            return "";
        }
        String normalized = TextUtil.normalize(kind);
        if (NodeKind.EXTERNAL_COMMAND.equals(normalized)) {
            return NodeKind.COMMAND;
        }
        return normalized;
    }

    private String capitalize(String value) {
        String normalized = TextUtil.trimToNull(value);
        if (normalized == null) {
            return "Agent";
        }
        return Character.toUpperCase(normalized.charAt(0)) + normalized.substring(1);
    }

    private ReworkSessionPolicy resolveReworkSessionPolicy(HandlerConfig handler, String nodeId, String handlerName) {
        String rawPolicy = TextUtil.trimToNull(handler.getSessionPolicy());
        if (rawPolicy == null) {
            return ReworkSessionPolicy.RESUME_PREVIOUS_SESSION;
        }
        try {
            return ReworkSessionPolicy.fromApiValue(rawPolicy);
        } catch (IllegalArgumentException ex) {
            throw new RunStepService.NodeFailureException(
                    "TRANSITION_NOT_FOUND",
                    "Invalid session_policy for handler " + handlerName + " on node " + nodeId + ": " + rawPolicy,
                    false
            );
        }
    }

    record AgentSessionSelection(
            AiSessionMode sessionMode,
            AgentSessionCommandMode commandMode,
            String sessionId,
            String resumeStrategy,
            String sessionLookup
    ) {}

    record ReworkContext(String sessionPolicy) {}
}
