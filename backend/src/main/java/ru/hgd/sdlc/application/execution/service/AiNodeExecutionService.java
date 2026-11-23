package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.HandlerConfig;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.AgentInvocationContext;
import ru.hgd.sdlc.application.execution.AgentPromptBuilder;
import ru.hgd.sdlc.application.execution.acp.AcpSessionOperation;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.ExecutionTraceBuilder;
import ru.hgd.sdlc.application.execution.support.AiClarificationForm;
import ru.hgd.sdlc.application.execution.support.AiClarificationPaths;
import ru.hgd.sdlc.application.execution.support.AiClarificationPolicy;
import ru.hgd.sdlc.application.execution.support.AttemptArtifactPolicy;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.TokenUsageCaptureService;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.mcp.McpWorkspaceMaterializer;
import ru.hgd.sdlc.application.execution.mcp.RenderedMcpConfig;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentPort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.ReworkAuditSourceResolver;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.execution.exception.CapacityUnavailableException;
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
import java.nio.file.Path;
import java.time.Duration;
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
    private final AuditTxService auditTxService;
    private final ExecutionTraceBuilder executionTraceBuilder;
    private final AcpRuntimePort acpRuntimePort;
    private final SettingsService settingsService;
    private final RunModelResolutionService runModelResolutionService;
    private final RunWorkspacePaths runWorkspacePaths;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionRunRepository runRepository;
    private final JsonPayloads jsonPayloads;
    private final ObjectMapper objectMapper;
    private final RevisitOrchestrationService revisitOrchestrationService;
    private final TokenUsageCaptureService tokenUsageCaptureService;
    private final RunWorkspaceBootstrap runWorkspaceBootstrap;
    private final McpWorkspaceMaterializer mcpWorkspaceMaterializer;
    private final Map<String, CodingAgentPort> codingAgentStrategiesByAgentId;
    private ReworkAuditSourceResolver reworkSources;
    private AiClarificationPaths clarificationPaths;
    private AiClarificationGateService clarificationGates;

    @Autowired
    void setClarificationSupport(AiClarificationPaths paths, AiClarificationGateService gates) {
        this.clarificationPaths = paths;
        this.clarificationGates = gates;
    }

    @Autowired
    public void setReworkSources(ReworkAuditSourceResolver reworkSources) {
        this.reworkSources = reworkSources;
    }

    @Autowired
    public AiNodeExecutionService(
            InstructionTemplateRenderer instructionTemplateRenderer,
            StepContextResolver stepContextResolver,
            NodeExecutionSupportService nodeExecutionSupportService,
            NodeExecutionTxService nodeExecutionTxService,
            AuditTxService auditTxService,
            ExecutionTraceBuilder executionTraceBuilder,
            AcpRuntimePort acpRuntimePort,
            SettingsService settingsService,
            RunModelResolutionService runModelResolutionService,
            RunWorkspacePaths runWorkspacePaths,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            ExecutionRunRepository runRepository,
            JsonPayloads jsonPayloads,
            ObjectMapper objectMapper,
            RevisitOrchestrationService revisitOrchestrationService,
            TokenUsageCaptureService tokenUsageCaptureService,
            RunWorkspaceBootstrap runWorkspaceBootstrap,
            McpWorkspaceMaterializer mcpWorkspaceMaterializer,
            List<CodingAgentPort> codingAgentStrategies
    ) {
        this.instructionTemplateRenderer = instructionTemplateRenderer;
        this.stepContextResolver = stepContextResolver;
        this.nodeExecutionSupportService = nodeExecutionSupportService;
        this.nodeExecutionTxService = nodeExecutionTxService;
        this.auditTxService = auditTxService;
        this.executionTraceBuilder = executionTraceBuilder;
        this.acpRuntimePort = acpRuntimePort;
        this.settingsService = settingsService;
        this.runModelResolutionService = runModelResolutionService;
        this.runWorkspacePaths = runWorkspacePaths;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.runRepository = runRepository;
        this.jsonPayloads = jsonPayloads;
        this.objectMapper = objectMapper;
        this.revisitOrchestrationService = revisitOrchestrationService;
        this.tokenUsageCaptureService = tokenUsageCaptureService;
        this.runWorkspaceBootstrap = runWorkspaceBootstrap;
        this.mcpWorkspaceMaterializer = mcpWorkspaceMaterializer;
        this.codingAgentStrategiesByAgentId = (codingAgentStrategies == null ? List.<CodingAgentPort>of()
                : codingAgentStrategies)
                .stream()
                .collect(java.util.stream.Collectors.toUnmodifiableMap(
                        strategy -> TextUtil.normalize(strategy.codingAgent()),
                        Function.identity(),
                        (left, right) -> left));
    }

    public AiNodeExecutionService(
            InstructionTemplateRenderer instructionTemplateRenderer,
            StepContextResolver stepContextResolver,
            NodeExecutionSupportService nodeExecutionSupportService,
            NodeExecutionTxService nodeExecutionTxService,
            AuditTxService auditTxService,
            ExecutionTraceBuilder executionTraceBuilder,
            AcpRuntimePort acpRuntimePort,
            SettingsService settingsService,
            RunModelResolutionService runModelResolutionService,
            RunWorkspacePaths runWorkspacePaths,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            ExecutionRunRepository runRepository,
            JsonPayloads jsonPayloads,
            ObjectMapper objectMapper,
            RevisitOrchestrationService revisitOrchestrationService,
            TokenUsageCaptureService tokenUsageCaptureService,
            RunWorkspaceBootstrap runWorkspaceBootstrap,
            List<CodingAgentPort> codingAgentStrategies
    ) {
        this(
                instructionTemplateRenderer,
                stepContextResolver,
                nodeExecutionSupportService,
                nodeExecutionTxService,
                auditTxService,
                executionTraceBuilder,
                acpRuntimePort,
                settingsService,
                runModelResolutionService,
                runWorkspacePaths,
                nodeExecutionRepository,
                runRepository,
                jsonPayloads,
                objectMapper,
                revisitOrchestrationService,
                tokenUsageCaptureService,
                runWorkspaceBootstrap,
                null,
                codingAgentStrategies
        );
    }

    public boolean execute(RunStepService stepService, RunEntity run, NodeModel node, NodeExecutionEntity execution) {
        FlowModel flowModel = parseFlowSnapshot(run);
        renderAiNodeInstructionTemplate(run, flowModel, node);
        boolean clarificationAvailable = AiClarificationPolicy.isAvailable(run, node);
        ReworkContext reworkContext = resolveReworkContext(run, node, flowModel, execution);
        AttemptArtifactPolicy attemptArtifactPolicy = nodeExecutionSupportService.resolveAttemptArtifactPolicy(run, node, execution);
        nodeExecutionSupportService.carryForwardRunScopedProducedArtifacts(run, node, execution, attemptArtifactPolicy);
        prepareTurn(run, execution, clarificationAvailable);
        List<Map<String, Object>> resolvedContext = nodeExecutionSupportService.resolveExecutionContext(run, node);
        List<AgentPromptBuilder.WorkflowProgressEntry> workflowProgress = loadWorkflowProgress(run);
        CodingAgentPort strategy = resolveCodingAgentStrategy(flowModel);
        AgentSessionSelection agentSessionSelection = selectAgentSession(run, node, strategy.codingAgent(), reworkContext);
        AgentInvocationContext agentInvocationContext;
        Path projectRoot = runWorkspacePaths.resolveProjectRoot(run);
        Path workingRoot = runWorkspacePaths.resolveAgentWorkingDirectory(run);
        Path runWorkspaceRoot = runWorkspacePaths.resolveRunWorkspaceRoot(run);
        materializeWorkspaceSettings(run, workingRoot);
        RenderedMcpConfig mcpConfig = materializeMcpConfig(run, flowModel, node, projectRoot, workingRoot);
        try {
            agentInvocationContext = strategy.materializeWorkspace(new CodingAgentPort.MaterializationRequest(
                    run,
                    flowModel,
                    node,
                    execution,
                    resolvedContext,
                    projectRoot,
                    workingRoot,
                    runWorkspacePaths.resolveNodeExecutionRoot(run, execution),
                    workflowProgress,
                    node.getModel(),
                    clarificationAvailable));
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
                        agentSessionSelection.sessionMode().apiValue(),
                        agentSessionSelection.sessionId(),
                        agentSessionSelection.resumeStrategy(),
                        agentSessionSelection.sessionLookup()));

        AttemptState baseline = new AttemptState(
                nodeExecutionSupportService.snapshotMutations(run, node.getExpectedMutations()),
                nodeExecutionSupportService.snapshotGlobProducedArtifacts(run, execution, node.getProducedArtifacts()),
                nodeExecutionSupportService.snapshotExplicitProducedArtifacts(run, execution, node.getProducedArtifacts()),
                attemptArtifactPolicy, 0
        );
        if (clarificationAvailable && !persistAttemptState(run, execution, baseline)) {
            return false;
        }
        return executeTurn(stepService, run, node, execution, strategy.codingAgent(), agentSessionSelection,
                runWorkspaceRoot, agentInvocationContext.promptPath(), agentInvocationContext.stdoutPath(),
                agentInvocationContext.stderrPath(), agentInvocationContext.promptPackage().promptChecksum(),
                mcpConfig, baseline, clarificationAvailable, 1, null);
    }

    public boolean continueClarification(
            RunStepService stepService, RunEntity run, NodeModel node, NodeExecutionEntity execution,
            int answeredTurnNo, String reply
    ) {
        if (!AiClarificationForm.hasAnswerText(reply)) {
            throw clarificationFailure("Saved clarification answer is empty");
        }
        if (!AiClarificationPolicy.isAvailable(run, node)) {
            throw clarificationFailure("Clarification is disabled for this node");
        }
        String sessionId = TextUtil.trimToNull(execution.getAgentSessionId());
        if (sessionId == null) {
            throw clarificationFailure("AI attempt session is missing");
        }
        AttemptState baseline;
        try {
            baseline = objectMapper.readValue(execution.getClarificationStateJson(), AttemptState.class);
        } catch (JsonProcessingException | IllegalArgumentException ex) {
            throw clarificationFailure("AI attempt baseline is unavailable");
        }
        prepareTurn(run, execution, true);
        FlowModel flow = parseFlowSnapshot(run);
        String codingAgent = resolveCodingAgentStrategy(flow).codingAgent();
        Path runWorkspaceRoot = runWorkspacePaths.resolveRunWorkspaceRoot(run);
        Path attempt = runWorkspacePaths.nodeExecutionRoot(run, execution);
        Path workingRoot = runWorkspacePaths.resolveAgentWorkingDirectory(run);
        RenderedMcpConfig mcpConfig = materializeMcpConfig(
                run, flow, node, runWorkspacePaths.resolveProjectRoot(run), workingRoot);
        AiSessionMode mode = run.getAiSessionMode() == null
                ? AiSessionMode.ISOLATED_ATTEMPT_SESSIONS : run.getAiSessionMode();
        AgentSessionSelection selection = new AgentSessionSelection(
                mode, AcpSessionOperation.LOAD_SESSION, sessionId, "explicit", "ai_clarification");
        auditTxService.appendAudit(run.getId(), execution.getId(), null, "agent_invocation_started",
                ActorType.SYSTEM, "runtime", jsonPayloads.mapOf(
                        "node_id", node.getId(), "session_id", sessionId, "turn_no", answeredTurnNo + 1));
        return executeTurn(stepService, run, node, execution, codingAgent, selection,
                runWorkspaceRoot, null, attempt.resolve("agent.stdout.log"), attempt.resolve("agent.stderr.log"),
                null, mcpConfig, baseline, true, answeredTurnNo + 1, reply);
    }

    private boolean executeTurn(
            RunStepService stepService, RunEntity run, NodeModel node, NodeExecutionEntity execution,
            String codingAgent, AgentSessionSelection agentSessionSelection, Path runWorkspaceRoot,
            Path promptPath, Path stdoutPath, Path stderrPath, String promptChecksum, RenderedMcpConfig mcpConfig,
            AttemptState baseline, boolean clarificationAvailable, int turnNo, String reply
    ) {
        boolean resuming = reply != null;
        long stdoutOffset = resuming ? clarificationPaths.logSize(stdoutPath) : 0;
        long stderrOffset = resuming ? clarificationPaths.logSize(stderrPath) : 0;
        long startedNanos = System.nanoTime();
        AcpRuntimePort.TurnContinuation clarificationTurn = null;
        if (clarificationAvailable) {
            long remaining = Duration.ofSeconds(settingsService.getAiTimeoutSeconds()).toNanos()
                    - baseline.activeNanos();
            if (remaining <= 0) {
                throw new RunStepService.NodeFailureException("ACP_TIMEOUT", "The AI attempt has exhausted its active timeout", false);
            }
            clarificationTurn = new AcpRuntimePort.TurnContinuation(
                    turnNo, startedNanos + remaining, reply,
                    sessionId -> nodeExecutionTxService.rememberAgentSession(
                            run.getId(), execution.getId(), agentSessionSelection.sessionMode(), sessionId));
        }
        AcpTurnResult agentResult;
        try {
            agentResult = acpRuntimePort.executeNodeTurn(new AcpRuntimePort.NodeTurnRequest(
                    run,
                    node,
                    execution,
                    codingAgent,
                    runWorkspaceRoot,
                    promptPath,
                    stdoutPath,
                    stderrPath,
                    node.getModel(),
                    agentSessionSelection.sessionMode(),
                    agentSessionSelection.operation(),
                    agentSessionSelection.sessionId(),
                    agentSessionSelection.resumeStrategy(),
                    agentSessionSelection.sessionLookup(),
                    mcpConfig.additionalCliArgs(),
                    mcpConfig.environment(),
                    mcpConfig.fingerprint(),
                    List.of(),
                    clarificationTurn
            ));
        } catch (AcpProcessLimitReachedException ex) {
            if (resuming) {
                throw new RunStepService.NodeFailureException("ACP_CAPACITY_UNAVAILABLE", ex.getMessage(), false, ex.getDetails());
            }
            throw new CapacityUnavailableException(ex.getMessage(), ex.getDetails());
        } catch (AcpRuntimeException ex) {
            if (clarificationAvailable) {
                persistAttemptState(run, execution, baseline.withActiveNanos(
                        baseline.activeNanos() + (System.nanoTime() - startedNanos)));
            }
            captureTurnUsage(run, execution, codingAgent, stdoutPath, stderrPath, null, turnNo, stdoutOffset, stderrOffset);
            if (isRunCancelled(run.getId())) {
                return false;
            }
            if ("RUN_MODEL_UNAVAILABLE".equals(ex.getErrorCode())) {
                runModelResolutionService.invalidateModels(codingAgent);
                throw new RunStepService.NodeFailureException(
                        ex.getErrorCode(),
                        ex.getMessage(),
                        false,
                        ex.getDetails()
                );
            }
            if (ex.getErrorCode().startsWith("ACP_COMPLETION_")) {
                throw new RunStepService.NodeFailureException(ex.getErrorCode(), ex.getMessage(), false, ex.getDetails());
            }
            boolean replyTimeout = resuming && "ACP_TIMEOUT".equals(ex.getErrorCode());
            if (agentSessionSelection.operation() == AcpSessionOperation.LOAD_SESSION && !replyTimeout) {
                auditTxService.appendAudit(
                        run.getId(),
                        execution.getId(),
                        null,
                        "agent_session_load_failed",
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
                throw new RunStepService.NodeFailureException("AGENT_SESSION_RESUME_FAILED", ex.getMessage(), false, ex.getDetails());
            }
            throw new RunStepService.NodeFailureException(ex.getErrorCode(), ex.getMessage(), false, ex.getDetails());
        } catch (RuntimeException ex) {
            if (!resuming) {
                throw ex;
            }
            log.warn("AI clarification continuation failed for execution {}", execution.getId(), ex);
            persistAttemptState(run, execution, baseline.withActiveNanos(
                    baseline.activeNanos() + (System.nanoTime() - startedNanos)));
            throw new RunStepService.NodeFailureException("AGENT_INVOCATION_FAILED", "Cannot execute the AI continuation", false);
        }
        long activeNanos = baseline.activeNanos() + (System.nanoTime() - startedNanos);
        if (isRunCancelled(run.getId())) {
            return false;
        }
        nodeExecutionTxService.assignAgentSessionAndModel(
                run.getId(),
                execution.getId(),
                agentSessionSelection.sessionMode(),
                agentResult.sessionId(),
                agentResult.modelSelection() == null ? node.getModel() : agentResult.modelSelection().requestedModel(),
                agentResult.modelSelection() == null ? node.getModel() : agentResult.modelSelection().effectiveModel(),
                agentResult.modelSelection() == null ? null : agentResult.modelSelection().selectionReason()
        );
        captureTurnUsage(run, execution, codingAgent, stdoutPath, stderrPath, 0, turnNo, stdoutOffset, stderrOffset);
        if (isRunCancelled(run.getId())) {
            return false;
        }

        auditTxService.appendAudit(
                run.getId(),
                execution.getId(),
                null,
                "agent_invocation_finished",
                ActorType.AGENT,
                codingAgent,
                jsonPayloads.mapOf(
                        "node_id", node.getId(),
                        "prompt_checksum", promptChecksum,
                        "status", "ok",
                        "turn_no", turnNo,
                        "active_duration_ms", Duration.ofNanos(activeNanos - baseline.activeNanos()).toMillis(),
                        "stop_reason", agentResult.stopReason(),
                        "stdout_path", stdoutPath.toString(),
                        "stderr_path", stderrPath.toString(),
                        "stdout", TextUtil.truncate(agentResult.text(), 12000),
                        "stderr", ""));

        if (clarificationAvailable && !persistAttemptState(run, execution, baseline.withActiveNanos(activeNanos))) {
            return false;
        }
        JsonNode currentFileSummary = readTurnSummary(run, execution, clarificationAvailable);
        String stepSummaryJson = currentFileSummary == null
                ? nodeExecutionSupportService.extractStepSummaryFromStdout(agentResult.text())
                : currentFileSummary.toString();
        JsonNode summary = currentFileSummary == null ? readSummary(stepSummaryJson) : currentFileSummary;
        if (summary != null && "needs_input".equals(summary.path("status").textValue())) {
            if (clarificationAvailable) {
                openClarification(run, node, execution, turnNo, currentFileSummary, stepSummaryJson);
                return false;
            }
            if (summary.path("clarification").has("form")) {
                throw clarificationFailure("Clarification is disabled for this node");
            }
        }

        nodeExecutionSupportService.validateNodeOutputs(
                run, node, execution, baseline.mutations(), baseline.globProduced(), baseline.explicitProduced(), baseline.policy());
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

    private void prepareTurn(RunEntity run, NodeExecutionEntity execution, boolean clarificationAvailable) {
        try {
            clarificationPaths.prepareTurn(run, execution);
        } catch (ValidationException ex) {
            throw clarificationAvailable ? clarificationFailure(ex.getMessage())
                    : new RunStepService.NodeFailureException("AGENT_WORKSPACE_FAILED", ex.getMessage(), false);
        }
    }

    private JsonNode readTurnSummary(RunEntity run, NodeExecutionEntity execution, boolean clarificationAvailable) {
        try {
            return clarificationPaths.readSummaryIfPresent(run, execution);
        } catch (ValidationException ex) {
            throw clarificationAvailable ? clarificationFailure(ex.getMessage())
                    : new RunStepService.NodeFailureException("NODE_SUMMARY_VALIDATION_FAILED", ex.getMessage(), false);
        }
    }

    private void openClarification(RunEntity run, NodeModel node, NodeExecutionEntity execution, int turnNo,
                                   JsonNode summary, String stepSummaryJson) {
        if (summary == null) {
            throw clarificationFailure("Clarification must be written to the current step-summary.json");
        }
        JsonNode attempt = summary.path("attempt");
        if (!node.getId().equals(summary.path("step_id").textValue()) || !attempt.isIntegralNumber()
                || !attempt.canConvertToInt() || execution.getAttemptNo() != attempt.intValue()) {
            throw clarificationFailure("The summary must identify this AI attempt");
        }
        JsonNode form = summary.path("clarification").path("form");
        try {
            AiClarificationForm.validate(form);
        } catch (ValidationException ex) {
            throw clarificationFailure(ex.getMessage());
        }
        nodeExecutionSupportService.validateStepSummaryOrThrow(
                stepSummaryJson, NodeKind.AI, node.getId(), execution.getAttemptNo());
        var assignee = AiClarificationPolicy.assignee(node);
        clarificationGates.open(run.getId(), execution.getId(), turnNo,
                assignee == null ? null : assignee.name(), form, summary);
    }

    private boolean persistAttemptState(RunEntity run, NodeExecutionEntity execution, AttemptState state) {
        try {
            return nodeExecutionTxService.saveClarificationState(
                    run.getId(), execution.getId(), objectMapper.writeValueAsString(state),
                    Duration.ofNanos(state.activeNanos()).toMillis());
        } catch (JsonProcessingException ex) {
            throw clarificationFailure("Cannot save the AI attempt baseline");
        }
    }

    private JsonNode readSummary(String summary) {
        if (summary == null) {
            return null;
        }
        try {
            return objectMapper.readTree(summary);
        } catch (JsonProcessingException ex) {
            return null;
        }
    }

    private RunStepService.NodeFailureException clarificationFailure(String reason) {
        return new RunStepService.NodeFailureException("AI_CLARIFICATION_INVALID", reason, false);
    }

    private void captureTurnUsage(
            RunEntity run, NodeExecutionEntity execution, String codingAgent, Path stdout, Path stderr,
            Integer exitCode, int turnNo, long stdoutOffset, long stderrOffset
    ) {
        if (turnNo == 1) {
            tokenUsageCaptureService.captureAfterAiInvocation(run, execution, codingAgent, stdout, stderr, exitCode);
        } else {
            tokenUsageCaptureService.captureAfterAiTurn(
                    run, execution, codingAgent, stdout, stderr, exitCode, turnNo, stdoutOffset, stderrOffset);
        }
    }

    private record AttemptState(
            Map<String, Map<String, String>> mutations,
            Map<String, Map<String, String>> globProduced,
            Map<String, String> explicitProduced,
            AttemptArtifactPolicy policy,
            long activeNanos
    ) {
        AttemptState withActiveNanos(long value) {
            return new AttemptState(mutations, globProduced, explicitProduced, policy, value);
        }
    }

    private RenderedMcpConfig materializeMcpConfig(
            RunEntity run,
            FlowModel flowModel,
            NodeModel node,
            Path projectRoot,
            Path workingRoot
    ) {
        if (mcpWorkspaceMaterializer == null) {
            return new RenderedMcpConfig(Map.of(), List.of(), Map.of());
        }
        try {
            return mcpWorkspaceMaterializer.materialize(run, flowModel, node, projectRoot, workingRoot);
        } catch (ValidationException ex) {
            throw new RunStepService.NodeFailureException(
                    "MCP_CONFIG_MATERIALIZATION_FAILED",
                    ex.getMessage(),
                    false
            );
        }
    }

    private String normalizeRoutingType(String routingType) {
        if (routingType == null) {
            return null;
        }
        return routingType.trim().toLowerCase().replace(' ', '_').replace('-', '_');
    }

    private NodeExecutionEntity latestRuntimeSucceeded(RunEntity run, String nodeId) {
        return (run.usesPerAttemptCheckpoints()
                ? nodeExecutionRepository.findFirstByRunIdAndNodeIdAndCurrentLineTrueAndStatusOrderByAttemptNoDesc(
                        run.getId(), nodeId, NodeExecutionStatus.SUCCEEDED)
                : nodeExecutionRepository.findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
                        run.getId(), nodeId, NodeExecutionStatus.SUCCEEDED)).orElse(null);
    }

    private ReworkContext resolveReworkContext(
            RunEntity run,
            NodeModel node,
            FlowModel flowModel,
            NodeExecutionEntity execution
    ) {
        String currentNodeId = node.getId();
        if (run.usesPerAttemptCheckpoints() && reworkSources != null) {
            return reworkSources.forAttempt(run.getId(), currentNodeId, execution.getId())
                    .map(source -> new ReworkContext(source.sessionPolicy(), source.targetExecutionId()))
                    .orElse(null);
        }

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

            NodeExecutionEntity latestGateExec = latestRuntimeSucceeded(run, flowNode.getId());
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

                NodeExecutionEntity latestExec = latestRuntimeSucceeded(run, flowNode.getId());
                if (latestExec == null) {
                    continue;
                }
                if (!handlerName.equals(nodeExecutionSupportService.extractStepSummaryRoute(latestExec.getStepSummaryJson()))) {
                    continue;
                }

                String sessionPolicy = TextUtil.trimToNull(entry.getValue().getSessionPolicy());
                if (sessionPolicy == null) {
                    sessionPolicy = "new_session";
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
        if (run.isDebugNewSessionPending()) {
            return new AgentSessionSelection(runSessionMode, AcpSessionOperation.NEW_SESSION,
                    null, null, "debug_continuation");
        }
        if (runSessionMode == AiSessionMode.SHARED_RUN_SESSION) {
            String runSessionId = TextUtil.trimToNull(run.getRunSessionId());
            return new AgentSessionSelection(
                    runSessionMode,
                    runSessionId == null ? AcpSessionOperation.NEW_SESSION : AcpSessionOperation.LOAD_SESSION,
                    runSessionId,
                    runSessionId == null ? null : "explicit",
                    "run_session"
            );
        }

        if (reworkContext != null && "resume_previous_session".equals(reworkContext.sessionPolicy())) {
            String previousSessionId = (run.usesPerAttemptCheckpoints()
                    ? (reworkContext.targetExecutionId() == null ? java.util.Optional.<NodeExecutionEntity>empty()
                            : nodeExecutionRepository.findById(reworkContext.targetExecutionId()))
                            .filter(candidate -> run.getId().equals(candidate.getRunId())
                                    && node.getId().equals(candidate.getNodeId())
                                    && candidate.getStatus() == NodeExecutionStatus.SUCCEEDED)
                    : nodeExecutionRepository.findFirstByRunIdAndNodeIdAndStatusAndAgentSessionIdIsNotNullOrderByAttemptNoDesc(
                            run.getId(), node.getId(), NodeExecutionStatus.SUCCEEDED))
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
            return new AgentSessionSelection(
                    runSessionMode,
                    AcpSessionOperation.LOAD_SESSION,
                    previousSessionId,
                    "explicit",
                    "previous_execution"
            );
        }

        return new AgentSessionSelection(
                runSessionMode,
                AcpSessionOperation.NEW_SESSION,
                null,
                null,
                null
        );
    }

    private List<AgentPromptBuilder.WorkflowProgressEntry> loadWorkflowProgress(RunEntity run) {
        List<NodeExecutionEntity> executions = nodeExecutionRepository
                .findByRunIdAndNodeKindAndStatusAndStepSummaryJsonIsNotNullOrderByStartedAtAsc(
                        run.getId(), NodeKind.AI, NodeExecutionStatus.SUCCEEDED);
        List<AgentPromptBuilder.WorkflowProgressEntry> result = new ArrayList<>();
        for (int i = 0; i < executions.size(); i++) {
            NodeExecutionEntity exec = executions.get(i);
            if (run.usesPerAttemptCheckpoints() && !Boolean.TRUE.equals(exec.getCurrentLine())) {
                continue;
            }
            String summary = extractFirstAction(exec.getStepSummaryJson());
            if (summary != null) {
                int stepNo = run.usesPerAttemptCheckpoints() ? result.size() + 1 : i + 1;
                result.add(new AgentPromptBuilder.WorkflowProgressEntry(stepNo, exec.getNodeId(), summary));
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
            return ReworkSessionPolicy.NEW_SESSION;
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
            AcpSessionOperation operation,
            String sessionId,
            String resumeStrategy,
            String sessionLookup
    ) {}

    record ReworkContext(String sessionPolicy, UUID targetExecutionId) {
        ReworkContext(String sessionPolicy) { this(sessionPolicy, null); }
    }
}
