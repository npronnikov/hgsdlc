package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.*;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.application.execution.exception.*;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.execution.result.HumanInputEditableArtifact;
import ru.hgd.sdlc.application.execution.support.ArtifactMaterializer;
import ru.hgd.sdlc.application.execution.support.ArtifactPathResolver;
import ru.hgd.sdlc.application.execution.support.GatePayloadBuilder;
import ru.hgd.sdlc.application.execution.support.HumanInputArtifactResolver;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.NodeCheckpointService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.StepSummaryService;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.application.catalog.workflow.result.ExecutionContextEntry;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.HandlerConfig;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Function;

@Service
public class RunStepService {
    private static final Logger log = LoggerFactory.getLogger(RunStepService.class);
    private static final int DEFAULT_MAX_TICK_ITERATIONS = 128;
    private static final int DEFAULT_MAX_INLINE_ARTIFACT_TOKENS = 16_384;
    private static final int APPROX_BYTES_PER_TOKEN = 4;
    private static final String DEFAULT_GATE_ASSIGNEE_ROLE = Role.TECH_APPROVER.name();
    private static final Set<String> FAILURE_TRANSITIONS = Set.of("on_failure");

    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionArtifactVersionRepository artifactVersionRepository;
    private final ExecutionAuditEventRepository auditEventRepository;
    private final RuntimeStepTxService runtimeStepTxService;
    private final ExecutionTraceBuilder executionTraceBuilder;
    private final ObjectMapper objectMapper;
    private final SettingsService settingsService;
    private final NodeExecutionRouter nodeExecutionRouter;
    private final ProcessExecutionPort processExecutionPort;
    private final WorkspacePort workspacePort;
    private final ClockPort clockPort;
    private final RunPublishService runPublishService;
    private final InstructionTemplateRenderer instructionTemplateRenderer;
    private final StepContextResolver stepContextResolver;
    private final Map<String, CodingAgentPort> codingAgentStrategiesByAgentId;
    private final int maxTickIterations;
    private final int maxInlineArtifactTokens;
    private final long maxInlineArtifactBytes;
    @Autowired JsonPayloads jsonPayloads;
    @Autowired RunWorkspacePaths runWorkspacePaths;
    @Autowired WorkspaceFs workspaceFs;
    @Autowired ArtifactPathResolver artifactPathResolver;
    @Autowired HumanInputArtifactResolver humanInputArtifactResolver;
    @Autowired StepSummaryService stepSummaryService;
    @Autowired NodeCheckpointService nodeCheckpointService;
    @Autowired GatePayloadBuilder gatePayloadBuilder;
    @Autowired ArtifactMaterializer artifactMaterializer;

    public RunStepService(
            ExecutionRunRepository runRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            ExecutionArtifactVersionRepository artifactVersionRepository,
            ExecutionAuditEventRepository auditEventRepository,
            RuntimeStepTxService runtimeStepTxService,
            ExecutionTraceBuilder executionTraceBuilder,
            ObjectMapper objectMapper,
            SettingsService settingsService,
            NodeExecutionRouter nodeExecutionRouter,
            ProcessExecutionPort processExecutionPort,
            WorkspacePort workspacePort,
            ClockPort clockPort,
            RunPublishService runPublishService,
            InstructionTemplateRenderer instructionTemplateRenderer,
            StepContextResolver stepContextResolver,
            List<CodingAgentPort> codingAgentStrategies,
            @Value("${runtime.max-tick-iterations:128}") Integer maxTickIterations,
            @Value("${runtime.max-inline-artifact-tokens:16384}") Integer maxInlineArtifactTokens) {
        this.runRepository = runRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.artifactVersionRepository = artifactVersionRepository;
        this.auditEventRepository = auditEventRepository;
        this.runtimeStepTxService = runtimeStepTxService;
        this.executionTraceBuilder = executionTraceBuilder;
        this.objectMapper = objectMapper;
        this.settingsService = settingsService;
        this.nodeExecutionRouter = nodeExecutionRouter;
        this.processExecutionPort = processExecutionPort;
        this.workspacePort = workspacePort;
        this.clockPort = clockPort;
        this.runPublishService = runPublishService;
        this.instructionTemplateRenderer = instructionTemplateRenderer;
        this.stepContextResolver = stepContextResolver;
        this.codingAgentStrategiesByAgentId = (codingAgentStrategies == null ? List.<CodingAgentPort>of()
                : codingAgentStrategies)
                .stream()
                .collect(java.util.stream.Collectors.toUnmodifiableMap(
                        (strategy) -> TextUtil.normalize(strategy.codingAgent()),
                        Function.identity(),
                        (left, right) -> left));
        this.maxTickIterations = maxTickIterations == null ? DEFAULT_MAX_TICK_ITERATIONS : maxTickIterations;
        this.maxInlineArtifactTokens = normalizeMaxInlineArtifactTokens(maxInlineArtifactTokens);
        this.maxInlineArtifactBytes = toApproxBytes(this.maxInlineArtifactTokens);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void processRunStep(UUID runId) {
        int iterations = 0;
        while (iterations < maxTickIterations) {
            iterations++;
            RunEntity run = getRunEntity(runId);
            if (run.getStatus() != RunStatus.RUNNING) {
                return;
            }
            boolean continueLoop = executeCurrentNode(run);
            if (!continueLoop) {
                return;
            }
        }
        RunEntity run = getRunEntity(runId);
        failRun(run, "RUNTIME_TICK_OVERFLOW", "Max tick iterations exceeded");
    }

    private boolean executeCurrentNode(RunEntity run) {
        if (isRunCancelled(run.getId())) {
            return false;
        }
        FlowModel flowModel = parseFlowSnapshot(run);
        NodeModel node;
        try {
            node = requireNode(flowModel, run.getCurrentNodeId());
        } catch (ValidationException | NodeFailureException ex) {
            failRun(run, "INVALID_FLOW_SNAPSHOT", ex.getMessage());
            return false;
        }
        String nodeKind = normalizeNodeKind(node);

        NodeExecutionEntity execution = createNodeExecution(run, node, nodeKind);

        try {
            createCheckpointBeforeExecution(run, node, execution, nodeKind);
            return nodeExecutionRouter.execute(this, run, node, execution, nodeKind);
        } catch (NodeFailureException ex) {
            runtimeStepTxService.markNodeExecutionFailed(run.getId(), execution.getId(), ex.errorCode, ex.getMessage(),
                    ex.auditEventType, ex.getDetails());
            if (isRunCancelled(run.getId())) {
                return false;
            }
            if (("ai".equals(nodeKind) || "command".equals(nodeKind))
                    && node.getHandlerTransition("on_failure") != null) {
                if ("ai".equals(nodeKind) && scheduleAutoRetryIfEligible(run, node, execution, ex.errorCode)) {
                    return true;
                }
                // Validation failures (missing artifacts/mutations) are not auto-dispatched to on_failure;
                // the run fails directly so the user can retry or give-up (which then applies on_failure).
                if ("node_validation_failed".equals(ex.auditEventType)) {
                    failRun(run, ex.errorCode, ex.getMessage());
                    return false;
                }
                Integer maxTransitions = node.getMaxFailureTransitions();
                if (maxTransitions != null) {
                    int failedCount = nodeExecutionRepository
                            .countByRunIdAndNodeIdAndStatus(run.getId(), node.getId(), NodeExecutionStatus.FAILED);
                    if (failedCount >= maxTransitions) {
                        failRun(run, ex.errorCode,
                                "Max failure transitions (" + maxTransitions + ") exceeded for node " + node.getId()
                                        + ": " + ex.getMessage());
                        return false;
                    }
                }
                applyTransition(run, execution, null, node.getHandlerTransition("on_failure"), "on_failure");
                return true;
            }
            failRun(run, ex.errorCode, ex.getMessage());
            return false;
        }
    }

    public boolean processCurrentNode(RunEntity run) {
        return executeCurrentNode(run);
    }

    private boolean scheduleAutoRetryIfEligible(
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution,
            String errorCode) {
        RetryPolicy retryPolicy = resolveAiRetryPolicy(node);
        if (retryPolicy == null) {
            return false;
        }

        String normalizedErrorCode = normalize(trimToNull(errorCode));
        if (normalizedErrorCode.isBlank() || !retryPolicy.onErrors().contains(normalizedErrorCode)) {
            return false;
        }

        int consecutiveFailures = countConsecutiveRetryableFailures(run.getId(), node.getId(), retryPolicy.onErrors());
        int usedRetries = Math.max(0, consecutiveFailures - 1);
        if (usedRetries >= retryPolicy.attempts()) {
            runtimeStepTxService.appendAudit(
                    run.getId(),
                    execution.getId(),
                    null,
                    "node_auto_retry_exhausted",
                    ActorType.SYSTEM,
                    "runtime",
                    mapOf(
                            "node_id", node.getId(),
                            "error_code", errorCode,
                            "attempts", retryPolicy.attempts(),
                            "used_retries", usedRetries
                    ));
            return false;
        }

        int retryNo = usedRetries + 1;
        runtimeStepTxService.appendAudit(
                run.getId(),
                execution.getId(),
                null,
                "node_auto_retry_scheduled",
                ActorType.SYSTEM,
                "runtime",
                mapOf(
                        "node_id", node.getId(),
                        "error_code", errorCode,
                        "attempts", retryPolicy.attempts(),
                        "used_retries", usedRetries,
                        "retry_no", retryNo
                ));
        return true;
    }

    private int countConsecutiveRetryableFailures(UUID runId, String nodeId, Set<String> retryableErrors) {
        List<NodeExecutionEntity> executions = nodeExecutionRepository.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, nodeId);
        int consecutiveFailures = 0;
        for (NodeExecutionEntity candidate : executions) {
            if (candidate.getStatus() != NodeExecutionStatus.FAILED) {
                break;
            }
            String normalizedErrorCode = normalize(trimToNull(candidate.getErrorCode()));
            if (normalizedErrorCode.isBlank() || !retryableErrors.contains(normalizedErrorCode)) {
                break;
            }
            consecutiveFailures++;
        }
        return consecutiveFailures;
    }

    private RetryPolicy resolveAiRetryPolicy(NodeModel node) {
        if (node == null || node.getRetryPolicy() == null || !node.getRetryPolicy().isObject()) {
            return null;
        }
        JsonNode retryPolicy = node.getRetryPolicy();
        JsonNode attemptsNode = retryPolicy.get("attempts");
        JsonNode onErrorsNode = retryPolicy.get("on_errors");
        if (attemptsNode == null || !attemptsNode.canConvertToInt()) {
            return null;
        }
        int attempts = attemptsNode.asInt();
        if (attempts < 1 || onErrorsNode == null || !onErrorsNode.isArray() || onErrorsNode.isEmpty()) {
            return null;
        }
        Set<String> onErrors = new LinkedHashSet<>();
        for (JsonNode onErrorNode : onErrorsNode) {
            String normalizedErrorCode = normalize(trimToNull(onErrorNode.asText(null)));
            if (!normalizedErrorCode.isBlank()) {
                onErrors.add(normalizedErrorCode);
            }
        }
        if (onErrors.isEmpty()) {
            return null;
        }
        return new RetryPolicy(attempts, onErrors);
    }

    public boolean executeAiNode(RunEntity run, NodeModel node, NodeExecutionEntity execution) {
        FlowModel flowModel = parseFlowSnapshot(run);
        renderAiNodeInstructionTemplate(run, flowModel, node);
        ReworkContext reworkContext = resolveReworkContext(run, node, flowModel);
        List<Map<String, Object>> resolvedContext = resolveExecutionContext(run, node);
        List<AgentPromptBuilder.WorkflowProgressEntry> workflowProgress = loadWorkflowProgress(run.getId());
        CodingAgentPort strategy = resolveCodingAgentStrategy(flowModel);
        AgentSessionSelection agentSessionSelection = selectAgentSession(run, node, reworkContext);
        runtimeStepTxService.assignAgentSession(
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
                    resolveProjectRoot(run),
                    resolveNodeExecutionRoot(run, execution),
                    workflowProgress,
                    agentSessionSelection.commandMode(),
                    agentSessionSelection.sessionId(),
                    reworkContext != null ? reworkContext.reworkInstruction() : null));
        } catch (CodingAgentException ex) {
            throw new NodeFailureException(ex.getErrorCode(), ex.getMessage(), false, ex.getDetails());
        }
        runtimeStepTxService.appendAudit(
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
        runtimeStepTxService.appendAudit(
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
                        agentSessionSelection.sessionId()));

        Map<String, String> beforeMutations = snapshotMutations(run, node.getExpectedMutations());
        Map<String, Map<String, String>> beforeGlobProduced = snapshotGlobProducedArtifacts(run, execution, node.getProducedArtifacts());
        CommandResult agentResult;
        try {
            agentResult = runProcess(
                    run.getId(),
                    agentInvocationContext.command(),
                    agentInvocationContext.workingDirectory(),
                    settingsService.getAiTimeoutSeconds(),
                    agentInvocationContext.stdoutPath(),
                    agentInvocationContext.stderrPath());
        } catch (ProcessExecutionPort.ProcessCancelledException ex) {
            runtimeStepTxService.markNodeExecutionCancelled(run.getId(), execution.getId(), ex.getMessage());
            return false;
        } catch (IOException ex) {
            if (agentSessionSelection.commandMode() == AgentSessionCommandMode.RESUME_PREVIOUS_SESSION) {
                runtimeStepTxService.appendAudit(
                        run.getId(),
                        execution.getId(),
                        null,
                        "agent_session_resume_failed",
                        ActorType.SYSTEM,
                        "runtime",
                        mapOf(
                                "session_id", agentSessionSelection.sessionId(),
                                "node_execution_id", execution.getId(),
                                "reason", ex.getMessage()
                        )
                );
                throw new NodeFailureException("AGENT_SESSION_RESUME_FAILED", ex.getMessage(), false);
            }
            throw new NodeFailureException("AGENT_EXECUTION_FAILED", ex.getMessage(), false);
        }
        if (isRunCancelled(run.getId())) {
            runtimeStepTxService.markNodeExecutionCancelled(run.getId(), execution.getId(), "Run cancelled by user");
            return false;
        }
        if (agentResult.exitCode() != 0) {
            if (agentSessionSelection.commandMode() == AgentSessionCommandMode.RESUME_PREVIOUS_SESSION) {
                runtimeStepTxService.appendAudit(
                        run.getId(),
                        execution.getId(),
                        null,
                        "agent_session_resume_failed",
                        ActorType.SYSTEM,
                        "runtime",
                        mapOf(
                                "session_id", agentSessionSelection.sessionId(),
                                "node_execution_id", execution.getId(),
                                "reason", "exit_code=" + agentResult.exitCode(),
                                "stdout", truncate(agentResult.stdout(), 4000),
                                "stderr", truncate(agentResult.stderr(), 4000)
                        )
                );
                throw new NodeFailureException(
                        "AGENT_SESSION_RESUME_FAILED",
                        capitalize(strategy.codingAgent()) + " session resume failed with exit code " + agentResult.exitCode(),
                        false,
                        mapOf(
                                "exit_code", agentResult.exitCode(),
                                "session_id", agentSessionSelection.sessionId(),
                                "stdout", truncate(agentResult.stdout(), 4000),
                                "stderr", truncate(agentResult.stderr(), 4000))
                );
            }
            throw new NodeFailureException(
                    "AGENT_EXECUTION_FAILED",
                    capitalize(strategy.codingAgent()) + " execution failed with exit code " + agentResult.exitCode(),
                    false,
                    mapOf(
                            "exit_code", agentResult.exitCode(),
                            "stdout", truncate(agentResult.stdout(), 4000),
                            "stderr", truncate(agentResult.stderr(), 4000)));
        }
        validateNodeOutputs(run, node, execution, beforeMutations, beforeGlobProduced);

        runtimeStepTxService.appendAudit(
                run.getId(),
                execution.getId(),
                null,
                "agent_invocation_finished",
                ActorType.AGENT,
                strategy.codingAgent(),
                mapOf(
                        "node_id", node.getId(),
                        "prompt_checksum", agentInvocationContext.promptPackage().promptChecksum(),
                        "status", "ok",
                        "exit_code", agentResult.exitCode(),
                        "stdout_path", agentResult.stdoutPath(),
                        "stderr_path", agentResult.stderrPath(),
                        "stdout", truncate(agentResult.stdout(), 12000),
                        "stderr", truncate(agentResult.stderr(), 12000)));

        String stepSummaryJson = extractStepSummary(run, execution, agentResult.stdout());
        if (stepSummaryJson == null) {
            runtimeStepTxService.appendAudit(
                    run.getId(), execution.getId(), null,
                    "step_summary_missing", ActorType.SYSTEM, "runtime",
                    Map.of(
                            "node_id", node.getId(),
                            "step_summary_path", resolveStepSummaryPath(run, execution).toString()));
        } else {
            validateStepSummaryOrThrow(stepSummaryJson, "ai", node.getId(), execution.getAttemptNo());
        }

        // Determine route: from summary or default to on_success
        String route = extractStepSummaryRoute(stepSummaryJson);
        String handlerName = route != null ? route : "on_success";
        HandlerConfig handler = node.getHandler(handlerName);
        if (handler == null) {
            List<String> availableRoutes = new ArrayList<>(node.getHandlers().keySet());
            runtimeStepTxService.appendAudit(
                    run.getId(), execution.getId(), null,
                    "transition_not_found", ActorType.SYSTEM, "runtime",
                    mapOf(
                            "node_id", node.getId(),
                            "requested_route", handlerName,
                            "available_routes", availableRoutes
                    )
            );
            throw new NodeFailureException(
                    "TRANSITION_NOT_FOUND",
                    "Requested route not declared in flow: " + handlerName + " on node " + node.getId(),
                    false,
                    mapOf("requested_route", handlerName, "available_routes", availableRoutes)
            );
        }
        runtimeStepTxService.markNodeExecutionSucceeded(run.getId(), execution.getId(), node.getId(), stepSummaryJson);
        // Check max_loop_count for cyclic handlers
        Integer maxLoopCount = handler.getMaxLoopCount();
        if (maxLoopCount != null) {
            int completedCount = nodeExecutionRepository
                    .countByRunIdAndNodeIdAndStatus(run.getId(), node.getId(), NodeExecutionStatus.SUCCEEDED);
            if (completedCount > maxLoopCount) {
                runtimeStepTxService.appendAudit(
                        run.getId(), execution.getId(), null,
                        "ai_rework_loop_exhausted", ActorType.SYSTEM, "runtime",
                        mapOf(
                                "node_id", node.getId(),
                                "handler", handlerName,
                                "completed_count", completedCount,
                                "max_loop_count", maxLoopCount,
                                "fallback", "on_failure"
                        )
                );
                applyTransition(run, execution, null, node.getHandlerTransition("on_failure"), "on_failure");
                return true;
            }
        }
        if (!"on_success".equals(handlerName) && !"on_failure".equals(handlerName)) {
            runtimeStepTxService.appendAudit(
                    run.getId(), execution.getId(), null,
                    "ai_rework_requested", ActorType.SYSTEM, "runtime",
                    mapOf(
                            "node_id", node.getId(),
                            "handler", handlerName,
                            "transition", handler.getTransition()
                    )
            );
        }
        applyTransition(run, execution, null, handler.getTransition(), handlerName);
        return true;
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
            throw new NodeFailureException(
                    ex.getErrorCode(),
                    ex.getMessage(),
                    false
            );
        }
    }

    public boolean executeCommandNode(RunEntity run, NodeModel node, NodeExecutionEntity execution) {
        List<Map<String, Object>> resolvedContext = resolveExecutionContext(run, node);
        Path nodeExecutionDir = resolveNodeExecutionRoot(run, execution);
        Path stdoutPath = nodeExecutionDir.resolve("command.stdout.log");
        Path stderrPath = nodeExecutionDir.resolve("command.stderr.log");
        runtimeStepTxService.appendAudit(
                run.getId(),
                execution.getId(),
                null,
                "command_invocation_started",
                ActorType.SYSTEM,
                "runtime",
                mapOf("node_id", node.getId(), "execution_context", resolvedContext));

        Map<String, String> beforeMutations = snapshotMutations(run, node.getExpectedMutations());
        Map<String, Map<String, String>> beforeGlobProduced = snapshotGlobProducedArtifacts(run, execution, node.getProducedArtifacts());
        CommandResult commandResult;
        try {
            commandResult = executeCommand(run, node, stdoutPath, stderrPath);
        } catch (RunCancelledException ex) {
            runtimeStepTxService.markNodeExecutionCancelled(run.getId(), execution.getId(), ex.getMessage());
            return false;
        }
        if (isRunCancelled(run.getId())) {
            runtimeStepTxService.markNodeExecutionCancelled(run.getId(), execution.getId(), "Run cancelled by user");
            return false;
        }
        materializeDeclaredArtifacts(run, node, execution, "command", commandResult);
        validateNodeOutputs(run, node, execution, beforeMutations, beforeGlobProduced);

        runtimeStepTxService.appendAudit(
                run.getId(),
                execution.getId(),
                null,
                "command_invocation_finished",
                ActorType.SYSTEM,
                "runtime",
                mapOf(
                        "exit_code", commandResult.exitCode(),
                        "stdout_path", commandResult.stdoutPath(),
                        "stderr_path", commandResult.stderrPath(),
                        "stdout", truncate(commandResult.stdout(), 12000),
                        "stderr", truncate(commandResult.stderr(), 12000)));

        String stepSummaryJson = extractStepSummary(run, execution, commandResult.stdout());
        if (stepSummaryJson != null) {
            validateStepSummaryOrThrow(stepSummaryJson, "command", node.getId(), execution.getAttemptNo());
        }
        String route = extractStepSummaryRoute(stepSummaryJson);
        if (stepSummaryJson != null) {
            if (route == null) {
                throw new NodeFailureException(
                        "NODE_SUMMARY_VALIDATION_FAILED",
                        "step-summary route is required for command node: " + node.getId(),
                        false,
                        mapOf(
                                "node_id", node.getId(),
                                "attempt", execution.getAttemptNo(),
                                "required_field", "route"
                        )
                );
            }
            HandlerConfig handler = node.getHandler(route);
            if (handler == null) {
                List<String> availableRoutes = new ArrayList<>(node.getHandlers().keySet());
                runtimeStepTxService.appendAudit(
                        run.getId(), execution.getId(), null,
                        "transition_not_found", ActorType.SYSTEM, "runtime",
                        mapOf("node_id", node.getId(), "requested_route", route, "available_routes", availableRoutes)
                );
                throw new NodeFailureException(
                        "TRANSITION_NOT_FOUND",
                        "Requested route not declared in flow: " + route + " on node " + node.getId(),
                        false,
                        mapOf("requested_route", route, "available_routes", availableRoutes)
                );
            }
            runtimeStepTxService.markNodeExecutionSucceeded(run.getId(), execution.getId(), node.getId(), stepSummaryJson);
            Integer maxLoopCount = handler.getMaxLoopCount();
            if (maxLoopCount != null) {
                int completedCount = nodeExecutionRepository
                        .countByRunIdAndNodeIdAndStatus(run.getId(), node.getId(), NodeExecutionStatus.SUCCEEDED);
                if (completedCount > maxLoopCount) {
                    runtimeStepTxService.appendAudit(
                            run.getId(), execution.getId(), null,
                            "rework_loop_exhausted", ActorType.SYSTEM, "runtime",
                            mapOf(
                                    "node_id", node.getId(),
                                    "handler", route,
                                    "completed_count", completedCount,
                                    "max_loop_count", maxLoopCount,
                                    "fallback", "on_failure"
                            )
                    );
                    applyTransition(run, execution, null, node.getHandlerTransition("on_failure"), "on_failure");
                    return true;
                }
            }
            applyTransition(run, execution, null, handler.getTransition(), route);
            return true;
        }
        runtimeStepTxService.markNodeExecutionSucceeded(run.getId(), execution.getId(), node.getId(), stepSummaryJson);
        applyTransition(run, execution, null, node.getHandlerTransition("on_success"), "on_success");
        return true;
    }

    boolean openGate(
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution,
            GateKind gateKind,
            GateStatus initialStatus) {
        if (gateKind == GateKind.HUMAN_INPUT) {
            createHumanInputOutputFiles(run, node, execution);
        }
        String payloadJson = buildGatePayload(run, node, execution);
        runtimeStepTxService.openGate(
                run.getId(),
                execution.getId(),
                node.getId(),
                gateKind,
                initialStatus,
                firstAllowedRole(node.getAllowedRoles()),
                payloadJson);
        return false;
    }

    public boolean skipOrOpenGate(
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution,
            GateKind gateKind,
            GateStatus initialStatus) {
        if (shouldSkipGate(run, node)) {
            runtimeStepTxService.appendAudit(
                    run.getId(),
                    execution.getId(),
                    null,
                    "gate_auto_skipped",
                    ActorType.SYSTEM,
                    "runtime",
                    mapOf(
                            "node_id", node.getId(),
                            "gate_kind", gateKind.name().toLowerCase(Locale.ROOT),
                            "allowed_roles", node.getAllowedRoles() == null ? List.of() : node.getAllowedRoles()
                    ));
            if (gateKind == GateKind.HUMAN_INPUT) {
                createHumanInputOutputFiles(run, node, execution);
                runtimeStepTxService.markNodeExecutionSucceeded(run.getId(), execution.getId(), node.getId(), null);
                applyTransition(run, execution, null, node.getHandlerTransition("on_submit"), "auto_on_submit");
            } else {
                runtimeStepTxService.markNodeExecutionSucceeded(run.getId(), execution.getId(), node.getId(), null);
                applyTransition(run, execution, null, node.getHandlerTransition("on_approve"), "auto_on_approve");
            }
            return true;
        }
        return openGate(run, node, execution, gateKind, initialStatus);
    }

    private boolean shouldSkipGate(RunEntity run, NodeModel node) {
        if (!run.isSkipGates()) {
            return false;
        }
        List<String> allowedRoles = node.getAllowedRoles();
        if (allowedRoles == null || allowedRoles.isEmpty()) {
            return true;
        }
        return allowedRoles.stream()
                .filter(r -> r != null && !r.isBlank())
                .noneMatch(r -> "PRODUCT_OWNER".equalsIgnoreCase(r.trim()));
    }

    public boolean completeTerminalNode(RunEntity run, NodeModel node, NodeExecutionEntity execution) {
        RunStatus terminalStatus = resolveTerminalStatus(run.getId());
        if (terminalStatus == RunStatus.FAILED) {
            runtimeStepTxService.completeRun(run.getId(), execution.getId(), node.getId(), RunStatus.FAILED);
            return false;
        }
        runtimeStepTxService.markRunWaitingPublish(run.getId(), execution.getId(), node.getId());
        runPublishService.dispatchPublish(run.getId());
        return false;
    }

    private CodingAgentPort resolveCodingAgentStrategy(FlowModel flowModel) {
        String flowCodingAgent = normalize(trimToNull(flowModel.getCodingAgent()));
        String runtimeCodingAgent = normalize(trimToNull(settingsService.getRuntimeCodingAgent()));
        if (!runtimeCodingAgent.equals(flowCodingAgent)) {
            throw new NodeFailureException(
                    "CODING_AGENT_MISMATCH",
                    "Flow coding_agent does not match runtime settings: flow=" + flowCodingAgent + ", runtime="
                            + runtimeCodingAgent,
                    false);
        }
        CodingAgentPort strategy = codingAgentStrategiesByAgentId.get(runtimeCodingAgent);
        if (strategy == null) {
            throw new NodeFailureException(
                    "UNSUPPORTED_CODING_AGENT",
                    "Runtime coding_agent is not implemented: " + runtimeCodingAgent,
                    false);
        }
        return strategy;
    }

    private String buildGatePayload(RunEntity run, NodeModel node, NodeExecutionEntity execution) {
        return gatePayloadBuilder.buildGatePayload(run, node, execution);
    }

    private void createHumanInputOutputFiles(RunEntity run, NodeModel node, NodeExecutionEntity execution) {
        gatePayloadBuilder.createHumanInputOutputFiles(run, node, execution);
    }

    private RunStatus resolveTerminalStatus(UUID runId) {
        if (auditEventRepository.existsByRunIdAndEventType(runId, "run_give_up_requested")) {
            return RunStatus.FAILED;
        }
        return auditEventRepository.findFirstByRunIdAndEventTypeOrderBySequenceNoDesc(runId, "transition_applied")
                .map(event -> {
                    try {
                        Map<String, Object> payload = objectMapper.readValue(event.getPayloadJson(),
                                new TypeReference<>() {
                                });
                        String transition = String.valueOf(payload.getOrDefault("transition", ""));
                        return FAILURE_TRANSITIONS.contains(transition) ? RunStatus.FAILED : RunStatus.COMPLETED;
                    } catch (Exception ex) {
                        log.warn("Failed to parse transition_applied payload for run_id={}", runId, ex);
                        return RunStatus.COMPLETED;
                    }
                })
                .orElse(RunStatus.COMPLETED);
    }

    private List<String> resolveCommandArgs(NodeModel node) {
        var spec = node.getCommandSpec();
        if (spec != null && spec.has("args") && spec.get("args").isArray()) {
            String shell = spec.has("shell") ? spec.get("shell").asText("bash") : "bash";
            var argsNode = spec.get("args");
            List<String> command = new java.util.ArrayList<>();
            command.add(shell);
            for (var arg : argsNode) {
                command.add(arg.asText());
            }
            return command;
        }
        String instruction = trimToNull(node.getInstruction());
        if (instruction == null) {
            return null;
        }
        return List.of("bash", "-lc", instruction);
    }

    private CommandResult executeCommand(RunEntity run, NodeModel node, Path stdoutPath, Path stderrPath) {
        List<String> command = resolveCommandArgs(node);
        if (command == null) {
            writeFile(stdoutPath, new byte[0]);
            writeFile(stderrPath, new byte[0]);
            return new CommandResult(0, "", "", stdoutPath.toString(), stderrPath.toString());
        }
        String instruction = trimToNull(node.getInstruction());
        Path workingDirectory = resolveProjectScopeRoot(resolveRunWorkspaceRoot(run));
        try {
            CommandResult commandResult = runProcess(
                    run.getId(),
                    command,
                    workingDirectory,
                    settingsService.getAiTimeoutSeconds(),
                    stdoutPath,
                    stderrPath);
            int exitCode = commandResult.exitCode();
            Set<Integer> successExitCodes = (node.getSuccessExitCodes() == null || node.getSuccessExitCodes().isEmpty())
                    ? Set.of(0)
                    : Set.copyOf(node.getSuccessExitCodes());
            if (!successExitCodes.contains(exitCode)) {
                throw new NodeFailureException(
                        "COMMAND_EXECUTION_FAILED",
                        "Command node failed with exit code " + exitCode,
                        false,
                        mapOf(
                                "exit_code", exitCode,
                                "stdout", truncate(commandResult.stdout(), 4000),
                                "stderr", truncate(commandResult.stderr(), 4000),
                                "instruction", truncate(instruction, 1000)));
            }
            return commandResult;
        } catch (ProcessExecutionPort.ProcessCancelledException ex) {
            throw new RunCancelledException(ex.getMessage());
        } catch (IOException ex) {
            throw new NodeFailureException("COMMAND_EXECUTION_FAILED", ex.getMessage(), false);
        }
    }

    private CommandResult runProcess(
            UUID runId,
            List<String> command,
            Path workingDirectory,
            int timeoutSeconds,
            Path stdoutPath,
            Path stderrPath) throws IOException {
        ProcessExecutionPort.ProcessExecutionResult result = processExecutionPort.execute(
                new ProcessExecutionPort.ProcessExecutionRequest(
                        runId,
                        command,
                        workingDirectory,
                        timeoutSeconds,
                        stdoutPath,
                        stderrPath,
                        true));
        return new CommandResult(
                result.exitCode(),
                result.stdout(),
                result.stderr(),
                result.stdoutPath(),
                result.stderrPath());
    }

    private String readFile(Path path) throws IOException {
        if (!workspacePort.exists(path)) {
            return "";
        }
        return workspacePort.readString(path, StandardCharsets.UTF_8);
    }

    private String truncate(String value, int maxLength) {
        return TextUtil.truncate(value, maxLength);
    }

    private void materializeDeclaredArtifacts(
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution,
            String nodeKind,
            CommandResult commandResult) {
        artifactMaterializer.materializeDeclaredArtifacts(run, node, execution, nodeKind, commandResult);
    }

    private void validateNodeOutputs(
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution,
            Map<String, String> beforeMutations,
            Map<String, Map<String, String>> beforeGlobProduced) {
        artifactMaterializer.validateNodeOutputs(run, node, execution, beforeMutations, beforeGlobProduced);
    }

    private Map<String, String> snapshotMutations(RunEntity run, List<PathRequirement> mutations) {
        return artifactMaterializer.snapshotMutations(run, mutations);
    }

    private Map<String, Map<String, String>> snapshotGlobProducedArtifacts(
            RunEntity run, NodeExecutionEntity execution, List<PathRequirement> produced) {
        return artifactMaterializer.snapshotGlobProducedArtifacts(run, execution, produced);
    }

    private List<Map<String, Object>> resolveExecutionContext(RunEntity run, NodeModel node) {
        List<Map<String, Object>> resolved = new ArrayList<>();
        List<InlineArtifactContext> inlineCandidates = new ArrayList<>();
        List<ExecutionContextEntry> entries = node.getExecutionContext() == null ? List.of()
                : node.getExecutionContext();
        for (ExecutionContextEntry entry : entries) {
            if (entry == null || entry.getType() == null || entry.getType().isBlank()) {
                continue;
            }
            String type = normalize(entry.getType());
            boolean required = Boolean.TRUE.equals(entry.getRequired());
            switch (type) {
                case "user_request" -> resolved.add(Map.of("type", "user_request", "value", run.getFeatureRequest()));
                case "artifact_ref" -> {
                    Path path = resolveArtifactRefPath(run, entry.getNodeId(), entry.getScope(), entry.getPath());
                    if (path == null || !workspacePort.exists(path)) {
                        if (required) {
                            throw new NodeFailureException(
                                    "MISSING_EXECUTION_CONTEXT",
                                    "Missing required artifact_ref: node_id=" + entry.getNodeId() + ", path="
                                            + entry.getPath(),
                                    false);
                        }
                        continue;
                    }
                    String transferMode = normalizeTransferMode(entry.getTransferMode());
                    if ("by_value".equals(transferMode)) {
                        long sizeBytes = fileSize(path);
                        inlineCandidates.add(new InlineArtifactContext(
                                artifactKeyForPath(entry.getPath()),
                                path,
                                entry.getNodeId() == null ? "" : entry.getNodeId(),
                                sizeBytes));
                    } else {
                        resolved.add(byRefArtifactContext(path, artifactKeyForPath(entry.getPath()),
                                entry.getNodeId() == null ? "" : entry.getNodeId()));
                    }
                }
                default -> {
                }
            }
        }

        long totalInlineBytes = inlineCandidates.stream().mapToLong(InlineArtifactContext::sizeBytes).sum();
        boolean inlineOverflow = totalInlineBytes > maxInlineArtifactBytes;
        if (inlineOverflow) {
            log.warn(
                    "artifact_ref by_value total exceeds limit: requested={} bytes (~{} tokens), limit={} tokens (~{} bytes). Fallback to by_ref for {} artifact(s)",
                    totalInlineBytes,
                    approxTokens(totalInlineBytes),
                    maxInlineArtifactTokens,
                    maxInlineArtifactBytes,
                    inlineCandidates.size());
        }
        for (InlineArtifactContext candidate : inlineCandidates) {
            if (inlineOverflow) {
                resolved.add(byRefArtifactContext(candidate.path(), candidate.artifactKey(), candidate.sourceNodeId()));
                continue;
            }
            String content = readInlineArtifactContent(candidate.path());
            resolved.add(Map.of(
                    "type", "artifact_ref",
                    "artifact_key", candidate.artifactKey(),
                    "path", candidate.path().toString(),
                    "source_node_id", candidate.sourceNodeId(),
                    "transfer_mode", "by_value",
                    "content", content,
                    "content_checksum", ChecksumUtil.sha256(content),
                    "size_bytes", candidate.sizeBytes(),
                    "size_tokens_approx", approxTokens(candidate.sizeBytes())));
        }
        return resolved;
    }

    private Map<String, Object> byRefArtifactContext(Path path, String artifactKey, String sourceNodeId) {
        return Map.of(
                "type", "artifact_ref",
                "artifact_key", artifactKey,
                "path", path.toString(),
                "source_node_id", sourceNodeId,
                "transfer_mode", "by_ref");
    }

    private String readInlineArtifactContent(Path path) {
        try {
            return workspacePort.readString(path, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            log.warn("Failed to read inline artifact content: path={}", path, ex);
            return "";
        }
    }

    private void applyTransition(
            RunEntity run,
            NodeExecutionEntity execution,
            GateInstanceEntity gate,
            String targetNodeId,
            String transitionLabel) {
        if (targetNodeId == null || targetNodeId.isBlank()) {
            throw new NodeFailureException(
                    "INVALID_TRANSITION",
                    "Transition target is missing for " + transitionLabel,
                    false);
        }
        FlowModel flowModel = parseFlowSnapshot(run);
        requireNode(flowModel, targetNodeId);
        runtimeStepTxService.applyTransition(
                run.getId(),
                execution == null ? null : execution.getId(),
                gate == null ? null : gate.getId(),
                targetNodeId,
                transitionLabel);
    }

    private void failRun(RunEntity run, String errorCode, String message) {
        runtimeStepTxService.failRun(run.getId(), errorCode, message);
    }

    private NodeExecutionEntity createNodeExecution(RunEntity run, NodeModel node, String nodeKind) {
        int attempt = nodeExecutionRepository.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(), node.getId())
                .map(NodeExecutionEntity::getAttemptNo)
                .orElse(0) + 1;
        return runtimeStepTxService.createNodeExecution(run.getId(), node.getId(), nodeKind, attempt);
    }

    private ReworkContext resolveReworkContext(RunEntity run, NodeModel node, FlowModel flowModel) {
        String currentNodeId = node.getId();

        // Check if any gate whose on_rework targets this node recently decided "on_rework"
        for (NodeModel flowNode : flowModel.getNodes()) {
            if (flowNode == null) continue;
            String kind = normalizeNodeKind(flowNode);
            if (!"human_approval".equals(kind) && !"human_input".equals(kind)) continue;
            if (!currentNodeId.equals(flowNode.getHandlerTransition("on_rework"))) continue;

            NodeExecutionEntity latestGateExec = nodeExecutionRepository
                    .findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
                            run.getId(), flowNode.getId(), NodeExecutionStatus.SUCCEEDED)
                    .orElse(null);
            if (latestGateExec == null || latestGateExec.getStepSummaryJson() == null) continue;

            if (!"on_rework".equals(extractStepSummaryRoute(latestGateExec.getStepSummaryJson()))) continue;

            String reworkInstruction = extractStringFromJson(latestGateExec.getStepSummaryJson(), "rework_instruction");
            String sessionPolicy = extractStringFromJson(latestGateExec.getStepSummaryJson(), "session_policy");
            return new ReworkContext(reworkInstruction, sessionPolicy);
        }

        // Check if any AI node (including self) used a custom handler to route to this node
        for (NodeModel flowNode : flowModel.getNodes()) {
            if (flowNode == null) continue;
            if (!"ai".equals(normalizeNodeKind(flowNode))) continue;

            for (Map.Entry<String, HandlerConfig> entry : flowNode.getHandlers().entrySet()) {
                String handlerName = entry.getKey();
                if ("on_success".equals(handlerName) || "on_failure".equals(handlerName)) continue;
                if (!currentNodeId.equals(entry.getValue().getTransition())) continue;

                NodeExecutionEntity latestExec = nodeExecutionRepository
                        .findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
                                run.getId(), flowNode.getId(), NodeExecutionStatus.SUCCEEDED)
                        .orElse(null);
                if (latestExec == null) continue;
                if (!handlerName.equals(extractStepSummaryRoute(latestExec.getStepSummaryJson()))) continue;

                String sessionPolicy = trimToNull(entry.getValue().getSessionPolicy());
                if (sessionPolicy == null) sessionPolicy = "resume_previous_session";
                return new ReworkContext(null, sessionPolicy);
            }
        }

        return null;
    }

    private String extractStepSummaryRoute(String stepSummaryJson) {
        return stepSummaryService.extractStepSummaryRoute(stepSummaryJson);
    }

    private String extractStringFromJson(String json, String field) {
        return stepSummaryService.extractStringFromJson(json, field);
    }

    private AgentSessionSelection selectAgentSession(RunEntity run, NodeModel node, ReworkContext reworkContext) {
        AiSessionMode runSessionMode = run.getAiSessionMode() == null
                ? AiSessionMode.ISOLATED_ATTEMPT_SESSIONS
                : run.getAiSessionMode();

        if (runSessionMode == AiSessionMode.SHARED_RUN_SESSION) {
            String runSessionId = trimToNull(run.getRunSessionId());
            if (runSessionId == null) {
                throw new NodeFailureException(
                        "RUN_SESSION_NOT_INITIALIZED",
                        "shared_run_session requires run_session_id",
                        false
                );
            }
            AgentSessionCommandMode commandMode = nodeExecutionRepository.existsByRunIdAndAgentSessionId(run.getId(), runSessionId)
                    ? AgentSessionCommandMode.RESUME_PREVIOUS_SESSION
                    : AgentSessionCommandMode.NEW_SESSION;
            return new AgentSessionSelection(runSessionMode, commandMode, runSessionId);
        }

        // Determine session mode from rework context (resolved from source step-summary / handler config)
        if (reworkContext != null && "resume_previous_session".equals(reworkContext.sessionPolicy())) {
            String previousSessionId = nodeExecutionRepository
                    .findFirstByRunIdAndNodeIdAndAgentSessionIdIsNotNullOrderByAttemptNoDesc(run.getId(), node.getId())
                    .map(NodeExecutionEntity::getAgentSessionId)
                    .map(this::trimToNull)
                    .orElse(null);
            if (previousSessionId == null) {
                throw new NodeFailureException(
                        "AGENT_SESSION_RESUME_FAILED",
                        "Requested resume_previous_session, but previous agent session was not found for node: " + node.getId(),
                        false
                );
            }
            return new AgentSessionSelection(
                    runSessionMode,
                    AgentSessionCommandMode.RESUME_PREVIOUS_SESSION,
                    previousSessionId
            );
        }

        return new AgentSessionSelection(
                runSessionMode,
                AgentSessionCommandMode.NEW_SESSION,
                UUID.randomUUID().toString()
        );
    }

    private void createCheckpointBeforeExecution(
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution,
            String nodeKind) {
        nodeCheckpointService.createCheckpointBeforeExecution(run, node, execution, nodeKind);
    }

    private List<HumanInputEditableArtifact> resolveHumanInputEditableArtifacts(
            RunEntity run,
            NodeModel humanInputNode,
            NodeExecutionEntity execution) {
        return humanInputArtifactResolver.resolve(run, humanInputNode, execution);
    }

    private boolean isProducedArtifactDeclared(NodeModel sourceNode, String artifactPath, String scope) {
        return artifactPathResolver.isProducedArtifactDeclared(sourceNode, artifactPath, scope);
    }

    private FlowModel parseFlowSnapshot(RunEntity run) {
        try {
            return objectMapper.readValue(run.getFlowSnapshotJson(), FlowModel.class);
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Invalid run flow_snapshot_json");
        }
    }

    private NodeModel requireNode(FlowModel flowModel, String nodeId) {
        if (flowModel.getNodes() == null) {
            throw new ValidationException("Flow nodes are empty");
        }
        for (NodeModel node : flowModel.getNodes()) {
            if (nodeId != null && nodeId.equals(node.getId())) {
                return node;
            }
        }
        throw new NodeFailureException("INVALID_TRANSITION", "Node not found in flow: " + nodeId, false);
    }

    private RunEntity getRunEntity(UUID runId) {
        return runRepository.findById(runId)
                .orElseThrow(() -> new ValidationException("Run not found: " + runId));
    }

    private Path resolveRunWorkspaceRoot(String workspaceRoot, UUID runId) {
        return runWorkspacePaths.resolveRunWorkspaceRoot(workspaceRoot, runId);
    }

    private Path resolveProjectScopeRoot(Path runWorkspaceRoot) {
        return runWorkspacePaths.resolveProjectScopeRoot(runWorkspaceRoot);
    }

    private Path resolveRunScopeRoot(Path runWorkspaceRoot) {
        return runWorkspacePaths.resolveRunScopeRoot(runWorkspaceRoot);
    }

    private Path resolveRunWorkspaceRoot(RunEntity run) {
        return runWorkspacePaths.resolveRunWorkspaceRoot(run);
    }

    private Path resolveProjectRoot(RunEntity run) {
        return runWorkspacePaths.resolveProjectRoot(run);
    }

    private Path resolveNodeExecutionRoot(RunEntity run, NodeExecutionEntity execution) {
        return runWorkspacePaths.resolveNodeExecutionRoot(run, execution);
    }

    private Path resolvePath(RunEntity run, String scopeRaw, String value) {
        return runWorkspacePaths.resolvePath(run, scopeRaw, value);
    }

    private boolean isGlobPattern(String path) {
        return runWorkspacePaths.isGlobPattern(path);
    }

    private Path resolveGlobBase(RunEntity run, NodeExecutionEntity execution, String scopeRaw) {
        return runWorkspacePaths.resolveGlobBase(run, execution, scopeRaw);
    }

    private Path resolveProducedArtifactPath(RunEntity run, NodeExecutionEntity execution, String scopeRaw,
            String fileName) {
        return artifactPathResolver.resolveProducedArtifactPath(run, execution, scopeRaw, fileName);
    }

    private Path resolveArtifactRefPath(RunEntity run, String sourceNodeId, String scopeRaw, String fileName) {
        return artifactPathResolver.resolveArtifactRefPath(run, sourceNodeId, scopeRaw, fileName);
    }

    private Path resolveArtifactRefGlobMatch(Path base, String pattern) {
        return artifactPathResolver.resolveArtifactRefGlobMatch(base, pattern);
    }

    private String fileChecksumOrNull(Path path) {
        return workspaceFs.fileChecksumOrNull(path);
    }

    private long fileSize(Path path) {
        return workspaceFs.fileSize(path);
    }

    private void writeFile(Path path, byte[] bytes) {
        workspaceFs.writeFile(path, bytes);
    }

    private void createDirectories(Path path) {
        workspaceFs.createDirectories(path);
    }

    private ArtifactScope toArtifactScope(String scopeRaw) {
        return artifactPathResolver.toArtifactScope(scopeRaw);
    }

    private String defaultScope(String scopeRaw) {
        return artifactPathResolver.defaultScope(scopeRaw);
    }

    private String firstAllowedRole(List<String> allowedRoles) {
        if (allowedRoles == null || allowedRoles.isEmpty()) {
            return DEFAULT_GATE_ASSIGNEE_ROLE;
        }
        for (String role : allowedRoles) {
            if (role != null && !role.isBlank()) {
                return role;
            }
        }
        return DEFAULT_GATE_ASSIGNEE_ROLE;
    }

    private boolean isRunCancelled(UUID runId) {
        return runRepository.findById(runId)
                .map((runEntity) -> runEntity.getStatus() == RunStatus.CANCELLED)
                .orElse(false);
    }

    private boolean isRunTerminal(RunStatus status) {
        return status == RunStatus.COMPLETED || status == RunStatus.FAILED || status == RunStatus.CANCELLED;
    }

    private String normalizeNodeKind(NodeModel node) {
        String kind = trimToNull(node.getNodeKind());
        if (kind == null) {
            kind = trimToNull(node.getType());
        }
        if (kind == null && node.getGateKind() != null) {
            kind = node.getGateKind();
        }
        if (kind == null) {
            return "";
        }
        String normalized = normalize(kind);
        if ("external_command".equals(normalized)) {
            return "command";
        }
        return normalized;
    }

    private String artifactKeyForPath(String path) {
        return artifactPathResolver.artifactKeyForPath(path);
    }

    private String artifactKeyForGlobMatch(String relativePath) {
        return artifactPathResolver.artifactKeyForGlobMatch(relativePath);
    }

    private Map<String, Object> mapOf(Object... keyValues) {
        return jsonPayloads.mapOf(keyValues);
    }

    private String normalize(String value) {
        return TextUtil.normalize(value);
    }

    private String normalizeTransferMode(String value) {
        String normalized = normalize(trimToNull(value));
        if ("by_value".equals(normalized)) {
            return "by_value";
        }
        return "by_ref";
    }

    private int normalizeMaxInlineArtifactTokens(Integer configuredValue) {
        if (configuredValue == null || configuredValue <= 0) {
            return DEFAULT_MAX_INLINE_ARTIFACT_TOKENS;
        }
        return configuredValue;
    }

    private long toApproxBytes(int tokenCount) {
        return (long) tokenCount * APPROX_BYTES_PER_TOKEN;
    }

    private long approxTokens(long bytes) {
        if (bytes <= 0) {
            return 0;
        }
        return Math.max(1, Math.round((double) bytes / APPROX_BYTES_PER_TOKEN));
    }

    private String capitalize(String value) {
        String normalized = trimToNull(value);
        if (normalized == null) {
            return "Agent";
        }
        return Character.toUpperCase(normalized.charAt(0)) + normalized.substring(1);
    }

    private String trimToNull(String value) {
        return TextUtil.trimToNull(value);
    }

    private String toJson(Object value) {
        return jsonPayloads.toJson(value);
    }

    private record InlineArtifactContext(
            String artifactKey,
            Path path,
            String sourceNodeId,
            long sizeBytes) {
    }

    private record RetryPolicy(
            int attempts,
            Set<String> onErrors) {
    }

    public static class NodeFailureException extends RuntimeException {
        private final String errorCode;
        private final String auditEventType;
        private final Map<String, Object> details;

        public NodeFailureException(String errorCode, String message, boolean validationFailure) {
            this(errorCode, message, validationFailure, Map.of());
        }

        public NodeFailureException(String errorCode, String message, boolean validationFailure,
                Map<String, Object> details) {
            super(message);
            this.errorCode = errorCode;
            this.auditEventType = validationFailure ? "node_validation_failed" : "node_execution_failed";
            this.details = details == null ? Map.of() : details;
        }

        public String getErrorCode() {
            return errorCode;
        }

        public String getAuditEventType() {
            return auditEventType;
        }

        public Map<String, Object> getDetails() {
            return details;
        }
    }

    private List<AgentPromptBuilder.WorkflowProgressEntry> loadWorkflowProgress(UUID runId) {
        List<NodeExecutionEntity> executions = nodeExecutionRepository
                .findByRunIdAndNodeKindAndStatusAndStepSummaryJsonIsNotNullOrderByStartedAtAsc(
                        runId, "ai", NodeExecutionStatus.SUCCEEDED);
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

    private String extractStepSummary(RunEntity run, NodeExecutionEntity execution, String stdout) {
        return stepSummaryService.extractStepSummary(run, execution, stdout);
    }

    private Path resolveStepSummaryPath(RunEntity run, NodeExecutionEntity execution) {
        return stepSummaryService.resolveStepSummaryPath(run, execution);
    }

    private void validateStepSummaryOrThrow(String stepSummaryJson, String nodeKind, String nodeId, int attemptNo) {
        stepSummaryService.validateStepSummaryOrThrow(stepSummaryJson, nodeKind, nodeId, attemptNo);
    }

    private record AgentSessionSelection(
            AiSessionMode sessionMode,
            AgentSessionCommandMode commandMode,
            String sessionId
    ) {}

    private record ReworkContext(
            String reworkInstruction,
            String sessionPolicy
    ) {}

    private static class RunCancelledException extends RuntimeException {
        private RunCancelledException(String message) {
            super(message);
        }
    }
}
