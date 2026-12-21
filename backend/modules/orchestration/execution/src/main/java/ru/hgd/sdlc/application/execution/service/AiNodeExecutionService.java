package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.HandlerConfig;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.exception.NodeFailureException;
import ru.hgd.sdlc.application.execution.config.AiRetryContinuationProperties;
import ru.hgd.sdlc.application.execution.AgentInvocationContext;
import ru.hgd.sdlc.application.execution.AgentPromptBuilder;
import ru.hgd.sdlc.application.execution.acp.AcpSessionOperation;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.ExecutionTraceBuilder;
import ru.hgd.sdlc.application.execution.support.AiClarificationPaths;
import ru.hgd.sdlc.application.execution.support.AiClarificationPolicy;
import ru.hgd.sdlc.application.execution.support.AttemptArtifactPolicy;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.TokenUsageCaptureService;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.mcp.McpWorkspaceMaterializer;
import ru.hgd.sdlc.application.execution.mcp.RenderedMcpConfig;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentPort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.result.StepResult;
import ru.hgd.sdlc.application.execution.support.AcpRuntimeSnapshots;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.ReworkAuditSourceResolver;
import ru.hgd.sdlc.application.execution.port.out.AiNodeExecutionSettings;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RevisitDecision;
import ru.hgd.sdlc.domain.execution.ReworkSessionPolicy;
import ru.hgd.sdlc.domain.execution.RunEntity;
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
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

@Service
public class AiNodeExecutionService {

    private static final Logger log = LoggerFactory.getLogger(AiNodeExecutionService.class);

    private final InstructionTemplateRenderer instructionTemplateRenderer;
    private final StepContextResolver stepContextResolver;
    private final NodeExecutionSupportService nodeExecutionSupportService;
    private final NodeExecutionTxService nodeExecutionTxService;
    private final AuditTxService auditTxService;
    private final ExecutionTraceBuilder executionTraceBuilder;
    private final AiNodeExecutionSettings settings;
    private final RunModelResolutionService runModelResolutionService;
    private final RunWorkspacePaths runWorkspacePaths;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final JsonPayloads jsonPayloads;
    private final ObjectMapper objectMapper;
    private final TokenUsageCaptureService tokenUsageCaptureService;
    private final RunWorkspaceBootstrap runWorkspaceBootstrap;
    private final McpWorkspaceMaterializer mcpWorkspaceMaterializer;
    private final Map<String, CodingAgentPort> codingAgentStrategiesByAgentId;
    private final OwnedStepTransitions transitions;
    private final AcpProcessLifecyclePort acpProcessLifecyclePort;
    private final OwnedAcpAttemptStart starter;
    private final OwnedAcpClarification clarification;
    private ReworkAuditSourceResolver reworkSources;
    private AiClarificationPaths clarificationPaths;
    private AiClarificationGateService clarificationGates;
    private AiRetryContinuationProperties retryContinuationProperties = new AiRetryContinuationProperties();

    @Autowired
    void setClarificationSupport(AiClarificationPaths paths, AiClarificationGateService gates) {
        this.clarificationPaths = paths;
        this.clarificationGates = gates;
    }

    @Autowired
    public void setRetryContinuationProperties(AiRetryContinuationProperties retryContinuationProperties) {
        this.retryContinuationProperties = retryContinuationProperties;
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
            AiNodeExecutionSettings settings,
            RunModelResolutionService runModelResolutionService,
            RunWorkspacePaths runWorkspacePaths,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            JsonPayloads jsonPayloads,
            ObjectMapper objectMapper,
            TokenUsageCaptureService tokenUsageCaptureService,
            RunWorkspaceBootstrap runWorkspaceBootstrap,
            McpWorkspaceMaterializer mcpWorkspaceMaterializer,
            List<CodingAgentPort> codingAgentStrategies,
            OwnedStepTransitions transitions,
            AcpProcessLifecyclePort acpProcessLifecyclePort,
            OwnedAcpAttemptStart starter,
            OwnedAcpClarification clarification
    ) {
        this.instructionTemplateRenderer = instructionTemplateRenderer;
        this.stepContextResolver = stepContextResolver;
        this.nodeExecutionSupportService = nodeExecutionSupportService;
        this.nodeExecutionTxService = nodeExecutionTxService;
        this.auditTxService = auditTxService;
        this.executionTraceBuilder = executionTraceBuilder;
        this.settings = settings;
        this.runModelResolutionService = runModelResolutionService;
        this.runWorkspacePaths = runWorkspacePaths;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.jsonPayloads = jsonPayloads;
        this.objectMapper = objectMapper;
        this.tokenUsageCaptureService = tokenUsageCaptureService;
        this.runWorkspaceBootstrap = runWorkspaceBootstrap;
        this.mcpWorkspaceMaterializer = mcpWorkspaceMaterializer;
        this.transitions = transitions;
        this.acpProcessLifecyclePort = acpProcessLifecyclePort;
        this.starter = starter;
        this.clarification = clarification;
        this.codingAgentStrategiesByAgentId = (codingAgentStrategies == null ? List.<CodingAgentPort>of()
                : codingAgentStrategies)
                .stream()
                .collect(java.util.stream.Collectors.toUnmodifiableMap(
                        strategy -> TextUtil.normalize(strategy.codingAgent()),
                        Function.identity(),
                        (left, right) -> left));
    }

    /** Executes an initial AI turn while the owner's writer registration is held. */
    public StepResult execute(OwnedNodeStep step) {
        var run = step.run();
        var node = step.node();
        var attempt = step.attempt();
        var preparedAttempt = starter.prepareAttempt(step.queued(), run, attempt);
        var turn = prepareInitialTurn(run, node, attempt);
        var baseline = snapshotBeforeTurn(run, node, attempt, turn.artifactPolicy());
        // начало первого turn-а записывает стартёр после фиксации попытки: без фиксации начала нет
        var startWritten = new java.util.concurrent.atomic.AtomicBoolean();
        var invocation = prepareOwnedInvocation(run, node, attempt, turn, baseline, startWritten);
        var paths = turn.invocation();
        var context = new OwnedTurnContext(run, node, turn.codingAgent(), paths.stdoutPath(), paths.stderrPath(),
                paths.promptPackage().promptChecksum(), turn.clarificationAvailable(), 1, baseline, attempt.getId(),
                startWritten);
        return executeOwnedTurn(context, () -> starter.execute(preparedAttempt, invocation));
    }

    public StepResult continueOwned(RunWork queued, UUID gateId, RunEntity run, NodeModel node,
            NodeExecutionEntity execution) {
        if (!AiClarificationPolicy.isAvailable(run, node)) {
            throw clarificationFailure("Clarification is disabled for this node");
        }
        var pending = clarificationGates.readOwnedReply(queued, gateId);
        if (pending.isEmpty()) {
            return StepResult.NO_CONFIRMED_ADVANCE;
        }
        var reply = pending.get();
        AttemptState baseline = readAttemptState(execution);
        var flow = parseFlowSnapshot(run);
        String codingAgent = resolveCodingAgentStrategy(flow).codingAgent();
        Path attemptRoot = runWorkspacePaths.nodeExecutionRoot(run, execution);
        int turnNo = reply.answer().answeredTurnNo() + 1;
        var context = new OwnedTurnContext(run, node, codingAgent, attemptRoot.resolve("agent.stdout.log"),
                attemptRoot.resolve("agent.stderr.log"), null, true, turnNo, baseline, execution.getId(),
                new java.util.concurrent.atomic.AtomicBoolean(true));
        // продолжение по ответу на уточнение — отдельный вызов агента: у него своё начало
        auditContinuationStarted(run, execution.getId(), node, codingAgent, turnNo, null,
                TextUtil.trimToNull(execution.getAgentSessionId()));
        return executeOwnedTurn(context, () -> clarification.resume(queued, gateId, reply, saved -> {
            prepareTurn(run, execution, true);
            Path workingRoot = runWorkspacePaths.resolveAgentWorkingDirectory(run);
            var mcp = materializeMcpConfig(run, flow, node, runWorkspacePaths.resolveProjectRoot(run), workingRoot);
            return new AcpRuntimePort.NodeTurnRequest(AcpRuntimeSnapshots.run(run), AcpRuntimeSnapshots.node(node),
                    AcpRuntimeSnapshots.attempt(execution), codingAgent,
                    runWorkspacePaths.resolveRunWorkspaceRoot(run), null, context.stdout(), context.stderr(),
                    execution.getRequestedModel(), run.getAiSessionMode(), AcpSessionOperation.LOAD_SESSION,
                    saved.sessionId(), "explicit", "ai_clarification", mcp.additionalCliArgs(), mcp.environment(),
                    mcp.fingerprint(), List.of(), ownedContinuation(turnNo, saved.answer().reply(), baseline));
        }));
    }

    private StepResult executeOwnedTurn(OwnedTurnContext context,
            Supplier<Optional<OwnedAcpAttemptStart.StartedTurn>> invoke) {
        OwnedRepair repair = null;
        while (true) {
            long stdoutOffset = context.turnNo() == 1 ? 0 : logSize(context.stdout());
            long stderrOffset = context.turnNo() == 1 ? 0 : logSize(context.stderr());
            if (repair != null) {
                // продолжающий turn — отдельный вызов агента: у него своё начало
                auditContinuationStarted(context.run(), context.executionId(), context.node(), context.codingAgent(),
                        context.turnNo(), repair.number(), null);
                context.startWritten().set(true);
            }
            Optional<OwnedAcpAttemptStart.StartedTurn> started;
            try {
                started = invoke.get();
            } catch (OwnedAcpAttemptStart.PromptFailure failure) {
                var work = failure.work();
                if (!transitions.isCurrentOwnedRun(work)) {
                    auditTurnFinished(context.run(), context.executionId(), context.node(), context.codingAgent(),
                            context.turnNo(), "cancelled", null, null);
                    return StepResult.NO_CONFIRMED_ADVANCE;
                }
                var execution = nodeExecutionRepository.findByIdAndRunId(work.attemptId(), work.runId()).orElseThrow();
                tokenUsageCaptureService.captureOwnedAiTurn(work, execution, context.codingAgent(),
                        context.stdout(), context.stderr(), null, context.turnNo(), stdoutOffset, stderrOffset);
                var error = failure.error();
                auditTurnFinished(context.run(), execution, context.node(), context.codingAgent(), context.turnNo(),
                        "failed", error.getErrorCode(), error.getMessage());
                if ("RUN_MODEL_UNAVAILABLE".equals(error.getErrorCode())) {
                    runModelResolutionService.reportUnavailableModel(context.run(), context.codingAgent(), error);
                }
                if (repair != null) {
                    return failOwnedRepair(context, repair, error);
                }
                return transitions.finishOwnedFailure(work, new NodeFailureException(error.getErrorCode(),
                        error.getMessage(), false, error.getDetails()));
            } catch (RuntimeException failure) {
                // начало turn-а записано — конец обязан быть; сбой самой записи не подменяет причину отказа
                if (context.startWritten().get()) {
                    auditTurnFinished(context.run(), context.executionId(), context.node(), context.codingAgent(),
                            context.turnNo(), "failed", errorCode(failure), failure.getMessage());
                }
                if (repair != null) {
                    return failOwnedRepair(context, repair, failure);
                }
                throw failure;
            }
            if (started.isEmpty() || !transitions.isCurrentOwnedRun(started.get().work())) {
                // у первого turn-а начало пишет стартёр после фиксации попытки: нет фиксации — нет и начала
                if (context.startWritten().get()) {
                    auditTurnFinished(context.run(), context.executionId(), context.node(), context.codingAgent(),
                            context.turnNo(), "cancelled", null, null);
                }
                return StepResult.NO_CONFIRMED_ADVANCE;
            }
            var completed = started.get();
            var work = completed.work();
            var execution = nodeExecutionRepository.findByIdAndRunId(work.attemptId(), work.runId()).orElseThrow();
            tokenUsageCaptureService.captureOwnedAiTurn(work, execution, context.codingAgent(),
                    context.stdout(), context.stderr(), 0, context.turnNo(), stdoutOffset, stderrOffset);
            var baseline = context.baseline().withActiveNanos(context.baseline().activeNanos() + completed.activeNanos());
            String clarificationState = context.clarificationAvailable() ? jsonPayloads.toJson(baseline) : null;
            if (!nodeExecutionTxService.recordOwnedTurnFinished(work, clarificationState,
                    Duration.ofNanos(baseline.activeNanos()).toMillis(), context.codingAgent(),
                    finishedInvocationPayload(context.node(), context.promptChecksum(), context.stdout(),
                            context.stderr(), context.turnNo(), completed.result(), completed.activeNanos(),
                            context.codingAgent()))) {
                // агент ответил, но запуск или попытка уже не текущие: успешного конца у вызова нет
                auditTurnFinished(context.run(), execution, context.node(), context.codingAgent(),
                        context.turnNo(), "cancelled", null, null);
                return StepResult.NO_CONFIRMED_ADVANCE;
            }
            var previous = repair == null ? null : repair.previousSummary();
            TurnPreparation result = null;
            List<Map<String, Object>> unsatisfied = new ArrayList<>();
            try {
                result = prepareTurnResult(context.run(), execution, context.clarificationAvailable(), completed.result(),
                        previous == null ? null : previous.fileSummary(), previous == null ? null : previous.stepSummaryJson());
                StepResult stepResult = completeOwnedTurn(context, execution, work, result, unsatisfied);
                if (stepResult.confirmedAdvance() && repair != null) {
                    auditOwnedRepairSucceeded(context, repair);
                }
                return stepResult;
            } catch (NodeFailureException ex) {
                if (repair != null && "AI_CLARIFICATION_INVALID".equals(ex.getErrorCode())) {
                    return failOwnedRepair(context, repair, ex);
                }
                if (!transitions.isCurrentOwnedRun(work)) {
                    return StepResult.NO_CONFIRMED_ADVANCE;
                }
                int repairs = repair == null ? 0 : repair.number();
                var next = planOwnedRepair(context, baseline, completed, execution, result, ex, unsatisfied, repairs);
                if (next.isEmpty()) {
                    return transitions.finishOwnedFailure(work, ex);
                }
                context = next.get().context();
                invoke = next.get().invoke();
                repair = next.get().repair();
            }
        }
    }

    private Optional<OwnedRetry> planOwnedRepair(OwnedTurnContext context,
            AttemptState baseline, OwnedAcpAttemptStart.StartedTurn completed, NodeExecutionEntity execution,
            TurnPreparation result, NodeFailureException failure, List<Map<String, Object>> unsatisfied,
            int repairs) {
        var work = completed.work();
        if (!completed.prepared().canFollowup()) {
            return Optional.empty();
        }
        String reply = planContinuation(context.run(), context.node(), execution, failure,
                execution.getAgentSessionId(), context.turnNo(), repairs, unsatisfied);
        if (reply == null) {
            return Optional.empty();
        }
        var previous = "NODE_VALIDATION_FAILED".equals(failure.getErrorCode()) ? result : null;
        var repair = new OwnedRepair(work, repairs + 1, failure, previous);
        var next = new OwnedTurnContext(context.run(), context.node(), context.codingAgent(), context.stdout(),
                context.stderr(), null, context.clarificationAvailable(), context.turnNo() + 1, baseline,
                context.executionId(), context.startWritten());
        return Optional.of(new OwnedRetry(next, () -> {
            var continuation = ownedContinuation(next.turnNo(), reply, baseline);
            var followup = completed.prepared().followup(next.turnNo(), continuation.deadlineNanos(), reply);
            try (var prepared = followup.orElseThrow()) {
                if (!transitions.isCurrentOwnedRun(work)) {
                    return Optional.empty();
                }
                prepareTurn(context.run(), execution, context.clarificationAvailable());
                if (!transitions.isCurrentOwnedRun(work)) {
                    return Optional.empty();
                }
                return Optional.of(OwnedAcpAttemptStart.prompt(completed.acp(), prepared, work));
            }
        }, repair));
    }

    private StepResult failOwnedRepair(OwnedTurnContext context, OwnedRepair repair,
            RuntimeException failure) {
        if (!transitions.isCurrentOwnedRun(repair.work())) {
            return StepResult.NO_CONFIRMED_ADVANCE;
        }
        var execution = nodeExecutionRepository.findByIdAndRunId(repair.work().attemptId(), repair.work().runId())
                .orElseThrow();
        auditContinuationFailed(context.run(), execution, context.node(), context.turnNo(), repair.number(),
                repair.originalFailure(), failure);
        if (failure instanceof AcpRuntimeException acpFailure
                && "ACP_COMPLETION_STOP_UNCONFIRMED".equals(acpFailure.getErrorCode())) {
            return transitions.finishOwnedFailure(repair.work(), new NodeFailureException(
                    acpFailure.getErrorCode(), acpFailure.getMessage(), false, acpFailure.getDetails()));
        }
        return transitions.finishOwnedFailure(repair.work(), repair.originalFailure());
    }

    private void auditOwnedRepairSucceeded(OwnedTurnContext context, OwnedRepair repair) {
        auditTxService.appendAudit(repair.work().runId(), repair.work().attemptId(), null,
                "ai_retry_continuation_succeeded", ActorType.SYSTEM, "runtime",
                jsonPayloads.mapOf("node_id", context.node().getId(), "turn_no", context.turnNo(),
                        "continuation_no", repair.number(), "error_code", repair.originalFailure().getErrorCode()));
    }

    private record OwnedRetry(OwnedTurnContext context, Supplier<Optional<OwnedAcpAttemptStart.StartedTurn>> invoke,
                              OwnedRepair repair) {}

    private record OwnedRepair(RunWork work, int number, NodeFailureException originalFailure,
                               TurnPreparation previousSummary) {}

    private StepResult completeOwnedTurn(OwnedTurnContext turn, NodeExecutionEntity execution, RunWork work,
            TurnPreparation result, List<Map<String, Object>> unsatisfied) {
        var run = turn.run();
        var node = turn.node();
        String summary = result.stepSummaryJson();
        JsonNode parsed = result.fileSummary() == null ? readSummary(summary) : result.fileSummary();
        if (parsed != null && "needs_input".equals(parsed.path("status").textValue())) {
            if (turn.clarificationAvailable()) {
                return openOwnedClarification(turn, execution, work, result);
            }
            if (parsed.path("clarification").has("form")) {
                throw clarificationFailure("Clarification is disabled for this node");
            }
        }
        var baseline = turn.baseline();
        nodeExecutionSupportService.validateNodeOutputsCollectingFailures(run, node, execution, baseline.mutations(),
                baseline.globProduced(), baseline.explicitProduced(), baseline.policy(), unsatisfied);
        String handlerName = resolveRoute(run, node, execution, summary);
        var handler = node.getHandler(handlerName);
        enforceLoopLimit(run, node, execution, handlerName, handler, 1);
        if (requiresRevisit(handler, handlerName)) {
            return transitions.completeOwnedRevisit(work, run, revisitDecision(node, handlerName, summary), summary);
        }
        return transitions.completeOwnedNode(work, handlerName, summary);
    }

    private StepResult openOwnedClarification(OwnedTurnContext turn, NodeExecutionEntity execution, RunWork work,
            TurnPreparation result) {
        if (result.fileSummary() == null) {
            throw clarificationFailure("Clarification must be written to the current step-summary.json");
        }
        nodeExecutionSupportService.validateStepSummaryOrThrow(result.stepSummaryJson(), NodeKind.AI,
                turn.node().getId(), execution.getAttemptNo());
        try {
            if (clarificationGates.openOwned(work, turn.turnNo(), result.fileSummary()).isEmpty()) {
                return StepResult.NO_CONFIRMED_ADVANCE;
            }
        } catch (ValidationException ex) {
            throw clarificationFailure(ex.getMessage());
        }
        acpProcessLifecyclePort.stop(work.runId(), "wait for AI clarification answer");
        return StepResult.WAITING_FOR_GATE;
    }

    /** {@code startWritten} — записано ли начало текущего turn-а: тогда любой выход из него пишет конец. */
    private record OwnedTurnContext(RunEntity run, NodeModel node, String codingAgent, Path stdout, Path stderr,
                                    String promptChecksum, boolean clarificationAvailable, int turnNo,
                                    AttemptState baseline, UUID executionId,
                                    java.util.concurrent.atomic.AtomicBoolean startWritten) {}

    /** Builds the normal prompt package after the owner has frozen the attempt checkpoint. */
    public OwnedAcpAttemptStart.PreparedInvocation prepareOwnedTurn(RunEntity run, NodeModel node,
            NodeExecutionEntity execution) {
        var turn = prepareInitialTurn(run, node, execution);
        return prepareOwnedInvocation(run, node, execution, turn,
                snapshotBeforeTurn(run, node, execution, turn.artifactPolicy()),
                new java.util.concurrent.atomic.AtomicBoolean());
    }

    private OwnedAcpAttemptStart.PreparedInvocation prepareOwnedInvocation(RunEntity run, NodeModel node,
            NodeExecutionEntity execution, InitialTurn turn, AttemptState attemptBaseline,
            java.util.concurrent.atomic.AtomicBoolean startWritten) {
        var invocation = turn.invocation();
        var selection = turn.session();
        var mcp = turn.mcpConfig();
        String baseline = null;
        AcpRuntimePort.TurnContinuation continuation = null;
        if (turn.clarificationAvailable()) {
            baseline = jsonPayloads.toJson(attemptBaseline);
            continuation = ownedContinuation(1, null, attemptBaseline);
        }
        var request = new AcpRuntimePort.NodeTurnRequest(AcpRuntimeSnapshots.run(run), AcpRuntimeSnapshots.node(node),
                    AcpRuntimeSnapshots.attempt(execution), turn.codingAgent(),
                turn.runWorkspaceRoot(), invocation.promptPath(), invocation.stdoutPath(), invocation.stderrPath(),
                node.getModel(), selection.sessionMode(), selection.operation(), selection.sessionId(),
                selection.resumeStrategy(), selection.sessionLookup(), mcp.additionalCliArgs(), mcp.environment(),
                mcp.fingerprint(), List.of(), continuation);
        return new OwnedAcpAttemptStart.PreparedInvocation(request, baseline, () -> {
            traceInitialTurn(run, node, execution, turn);
            startWritten.set(true);
        });
    }

    private AcpRuntimePort.TurnContinuation ownedContinuation(int turnNo, String reply, AttemptState baseline) {
        long remaining = Duration.ofSeconds(settings.getAiTimeoutSeconds()).toNanos() - baseline.activeNanos();
        if (remaining <= 0) {
            throw new NodeFailureException("ACP_TIMEOUT", "The AI attempt has no active timeout", false);
        }
        return new AcpRuntimePort.TurnContinuation(turnNo, System.nanoTime() + remaining, reply, ignored -> {});
    }

    private InitialTurn prepareInitialTurn(RunEntity run, NodeModel node, NodeExecutionEntity execution) {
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
            throw new NodeFailureException(ex.getErrorCode(), ex.getMessage(), false, ex.getDetails());
        }
        return new InitialTurn(flowModel, strategy.codingAgent(), runWorkspaceRoot, agentInvocationContext,
                resolvedContext, agentSessionSelection, mcpConfig, attemptArtifactPolicy, clarificationAvailable);
    }

    private void traceInitialTurn(RunEntity run, NodeModel node, NodeExecutionEntity execution, InitialTurn turn) {
        var agentInvocationContext = turn.invocation();
        var agentSessionSelection = turn.session();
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
                        turn.context(),
                        turn.flow(),
                        agentInvocationContext.promptPath().toString(),
                        agentInvocationContext.skillsRoot().toString()));
        Map<String, Object> started = executionTraceBuilder.agentInvocationStartedPayload(
                node,
                agentInvocationContext.promptPackage().promptChecksum(),
                agentInvocationContext.workingDirectory().toString(),
                agentSessionSelection.sessionMode().apiValue(),
                agentSessionSelection.sessionId(),
                agentSessionSelection.resumeStrategy(),
                agentSessionSelection.sessionLookup());
        started.put("turn_no", 1);
        started.put("coding_agent", turn.codingAgent());
        auditTxService.appendAudit(run.getId(), execution.getId(), null, "agent_invocation_started",
                ActorType.SYSTEM, "runtime", started);

    }

    private AttemptState snapshotBeforeTurn(RunEntity run, NodeModel node, NodeExecutionEntity execution,
            AttemptArtifactPolicy policy) {
        return new AttemptState(
                nodeExecutionSupportService.snapshotMutations(run, node.getExpectedMutations()),
                nodeExecutionSupportService.snapshotGlobProducedArtifacts(run, execution, node.getProducedArtifacts()),
                nodeExecutionSupportService.snapshotExplicitProducedArtifacts(run, execution, node.getProducedArtifacts()),
                policy, 0);
    }

    private record InitialTurn(FlowModel flow, String codingAgent, Path runWorkspaceRoot,
                               AgentInvocationContext invocation, List<Map<String, Object>> context,
                               AgentSessionSelection session, RenderedMcpConfig mcpConfig,
                               AttemptArtifactPolicy artifactPolicy, boolean clarificationAvailable) {}

    private AttemptState readAttemptState(NodeExecutionEntity execution) {
        try {
            return objectMapper.readValue(execution.getClarificationStateJson(), AttemptState.class);
        } catch (JsonProcessingException | IllegalArgumentException ex) {
            throw clarificationFailure("AI attempt baseline is unavailable");
        }
    }

    private record TurnPreparation(JsonNode fileSummary, String stepSummaryJson) {
    }

    /** Summary попытки после turn-а: файл, затем stdout; на продолжении — summary предыдущего turn-а. */
    private TurnPreparation prepareTurnResult(
            RunEntity run, NodeExecutionEntity execution, boolean clarificationAvailable, AcpTurnResult agentResult,
            JsonNode previousFileSummary, String previousStepSummaryJson
    ) {
        JsonNode currentFileSummary = readTurnSummary(run, execution, clarificationAvailable);
        String stepSummaryJson = currentFileSummary == null
                ? nodeExecutionSupportService.extractStepSummaryFromStdout(agentResult.text())
                : currentFileSummary.toString();
        if (stepSummaryJson == null && previousStepSummaryJson != null) {
            // Продолжающий turn не обязан повторять summary: итог попытки уже определён
            return new TurnPreparation(previousFileSummary, previousStepSummaryJson);
        }
        return new TurnPreparation(currentFileSummary, stepSummaryJson);
    }

    /**
     * Ретрай-продолжение: если код ошибки входит в настроенные и сессия попытки известна, агенту
     * отправляется короткий запрос с описанием ошибки в той же сессии (без отката workspace).
     * Возвращает {@code null}, когда продолжение неприменимо.
     */
    private String planContinuation(
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution,
            NodeFailureException failure,
            String sessionId,
            int turnNo,
            int continuations,
            List<Map<String, Object>> unsatisfied
    ) {
        if (sessionId == null || continuations >= retryContinuationProperties.getMaxAttempts()
                || !retryContinuationProperties.continuesOn(failure.getErrorCode())) {
            return null;
        }
        // NODE_VALIDATION_FAILED без собранных требований не имеет ремедиации: продолжать нечем
        if (AiRetryContinuationProperties.NODE_VALIDATION_FAILED.equals(failure.getErrorCode())
                && (unsatisfied == null || unsatisfied.isEmpty())) {
            return null;
        }
        String reply;
        switch (failure.getErrorCode()) {
            case AiRetryContinuationProperties.NODE_VALIDATION_FAILED -> reply = AiRetryContinuationPrompts.unsatisfiedRequirements(node.getId(), unsatisfied);
            case AiRetryContinuationProperties.NODE_SUMMARY_VALIDATION_FAILED -> reply = AiRetryContinuationPrompts.invalidSummary(
                    node.getId(), nodeExecutionSupportService.resolveStepSummaryPath(run, execution).toString(),
                    failure.getMessage());
            case AiRetryContinuationProperties.TRANSITION_NOT_FOUND -> reply = routePrompt(run, node, execution, failure);
            case AiRetryContinuationProperties.ACP_TIMEOUT -> reply = AiRetryContinuationPrompts.interruptedTurn(node.getId(), "timeout");
            default -> reply = AiRetryContinuationPrompts.interruptedTurn(node.getId(),
                    "completion could not be confirmed: " + failure.getErrorCode());
        }
        int continuationNo = continuations + 1;
        auditTxService.appendAudit(
                run.getId(), execution.getId(), null,
                "ai_retry_continuation_requested", ActorType.SYSTEM, "runtime",
                jsonPayloads.mapOf(
                        "node_id", node.getId(),
                        "turn_no", turnNo,
                        "continuation_no", continuationNo,
                        "max_attempts", retryContinuationProperties.getMaxAttempts(),
                        "session_id", sessionId,
                        "error_code", failure.getErrorCode(),
                        "error_message", TextUtil.truncate(failure.getMessage(), 1000),
                        "unsatisfied_outputs", unsatisfied == null ? List.of() : List.copyOf(unsatisfied)));
        return reply;
    }
    private String routePrompt(RunEntity run, NodeModel node, NodeExecutionEntity execution,
                               NodeFailureException failure) {
        String summaryPath = nodeExecutionSupportService.resolveStepSummaryPath(run, execution).toString();
        List<String> availableRoutes = new ArrayList<>(node.getHandlers() == null ? List.<String>of() : node.getHandlers().keySet());
        if (failure.getDetails() != null && failure.getDetails().get("requested_route") instanceof String requested) {
            return AiRetryContinuationPrompts.unknownRoute(node.getId(), requested, summaryPath, availableRoutes);
        }
        return AiRetryContinuationPrompts.missingRoute(node.getId(), summaryPath, availableRoutes);
    }

    private void auditContinuationFailed(
            RunEntity run, NodeExecutionEntity execution, NodeModel node, int turnNo, int continuations,
            NodeFailureException pendingFailure, RuntimeException cause) {
        // Продолжающий turn не удался (агент, сессия, таймаут): попытка падает исходной ошибкой
        log.warn("AI retry continuation failed for node {} turn {}", node.getId(), turnNo, cause);
        auditTxService.appendAudit(
                run.getId(), execution.getId(), null,
                "ai_retry_continuation_failed", ActorType.SYSTEM, "runtime",
                jsonPayloads.mapOf(
                        "node_id", node.getId(),
                        "turn_no", turnNo,
                        "continuation_no", continuations,
                        "error_code", pendingFailure.getErrorCode(),
                        "reason", TextUtil.truncate(cause.getMessage(), 1000)));
    }

    private Object finishedInvocationPayload(NodeModel node, String promptChecksum, Path stdout, Path stderr,
            int turnNo, AcpTurnResult result, long activeNanos, String codingAgent) {
        return jsonPayloads.mapOf(
                "node_id", node.getId(), "prompt_checksum", promptChecksum, "status", "ok", "turn_no", turnNo,
                "active_duration_ms", Duration.ofNanos(activeNanos).toMillis(), "stop_reason", result.stopReason(),
                "stdout_path", stdout.toString(), "stderr_path", stderr.toString(),
                "stdout", TextUtil.truncate(result.text(), 12000), "stderr", "", "coding_agent", codingAgent);
    }


    /**
     * Конец вызова, не записанный как успех: начало turn-а уже записано, и без конца начало
     * остаётся без пары. Пишется на выходе из ошибки: сбой самой записи не должен подменить
     * причину, по которой работают retry_policy и повтор узла.
     */
    private void auditTurnFinished(RunEntity run, NodeExecutionEntity execution, NodeModel node, String codingAgent,
                                   int turnNo, String status, String errorCode, String errorMessage) {
        auditTurnFinished(run, execution.getId(), node, codingAgent, turnNo, status, errorCode, errorMessage);
    }

    private void auditTurnFinished(RunEntity run, UUID executionId, NodeModel node, String codingAgent,
                                   int turnNo, String status, String errorCode, String errorMessage) {
        try {
            auditTxService.appendAudit(
                    run.getId(),
                    executionId,
                    null,
                    "agent_invocation_finished",
                    ActorType.AGENT,
                    codingAgent,
                    jsonPayloads.mapOf(
                            "node_id", node.getId(),
                            "coding_agent", codingAgent,
                            "status", status,
                            "turn_no", turnNo,
                            "error_code", errorCode,
                            "error_message", TextUtil.truncate(errorMessage, 1000)));
        } catch (RuntimeException auditFailure) {
            log.warn("agent_invocation_finish_audit_failed run_id={} node_id={} turn_no={}",
                    run.getId(), node.getId(), turnNo, auditFailure);
        }
    }

    /**
     * Начало продолжающего turn-а владельского пути записывается до вызова агента — как начало
     * каждого turn-а остального пути выполнения. {@code continuationNo} — номер повтора по ошибке,
     * {@code sessionId} — продолжение по ответу на уточнение; у другого вида продолжения ключа нет.
     */
    private void auditContinuationStarted(RunEntity run, UUID executionId, NodeModel node, String codingAgent,
                                          int turnNo, Integer continuationNo, String sessionId) {
        AiSessionMode mode = run.getAiSessionMode() == null ? AiSessionMode.ISOLATED_ATTEMPT_SESSIONS : run.getAiSessionMode();
        Map<String, Object> started = jsonPayloads.mapOf(
                "node_id", node.getId(),
                "node_model", node.getModel(),
                "session_mode", mode.apiValue(),
                "coding_agent", codingAgent,
                "turn_no", turnNo);
        if (continuationNo != null) {
            started.put("continuation_no", continuationNo);
        }
        if (sessionId != null) {
            started.put("session_id", sessionId);
        }
        auditTxService.appendAudit(run.getId(), executionId, null, "agent_invocation_started",
                ActorType.SYSTEM, "runtime", started);
    }

    private static String errorCode(RuntimeException failure) {
        if (failure instanceof AcpRuntimeException acp) {
            return acp.getErrorCode();
        }
        if (failure instanceof NodeFailureException node) {
            return node.getErrorCode();
        }
        return failure.getClass().getSimpleName();
    }

    private long logSize(Path path) {
        return clarificationPaths == null ? 0 : clarificationPaths.logSize(path);
    }

    /**
     * Проверка step summary и выбор маршрута ноды. Бросает {@code NODE_SUMMARY_VALIDATION_FAILED}
     * или {@code TRANSITION_NOT_FOUND} — оба лечатся продолжением в той же сессии.
     */
    private String resolveRoute(RunEntity run, NodeModel node, NodeExecutionEntity execution, String stepSummaryJson) {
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
                throw new NodeFailureException(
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
            throw new NodeFailureException(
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
            throw new NodeFailureException(
                    "TRANSITION_NOT_FOUND",
                    "Requested route not declared in flow: " + handlerName + " on node " + node.getId(),
                    false,
                    jsonPayloads.mapOf("requested_route", handlerName, "available_routes", availableRoutes)
            );
        }
        return handlerName;
    }

    private void materializeWorkspaceSettings(RunEntity run, Path projectRoot) {
        try {
            runWorkspaceBootstrap.materializeAgentSettingsJson(run, projectRoot);
        } catch (ValidationException ex) {
            throw new NodeFailureException("AGENT_WORKSPACE_FAILED", ex.getMessage(), false);
        } catch (RuntimeException ex) {
            throw new NodeFailureException("AGENT_WORKSPACE_FAILED", ex.getMessage(), false);
        }
    }

    private void enforceLoopLimit(RunEntity run, NodeModel node, NodeExecutionEntity execution,
            String handlerName, HandlerConfig handler, int additionalCompletions) {
        Integer maxLoopCount = handler.getMaxLoopCount();
        if (maxLoopCount == null) {
            return;
        }
        int completedCount = nodeExecutionRepository.countByRunIdAndNodeIdAndStatus(
                run.getId(), node.getId(), NodeExecutionStatus.SUCCEEDED) + additionalCompletions;
        if (completedCount <= maxLoopCount) {
            return;
        }
        var details = jsonPayloads.mapOf("node_id", node.getId(), "handler", handlerName,
                "completed_count", completedCount, "max_loop_count", maxLoopCount);
        auditTxService.appendAudit(run.getId(), execution.getId(), null, "ai_rework_loop_exhausted",
                ActorType.SYSTEM, "runtime", details);
        throw new NodeFailureException("MAX_LOOP_COUNT_EXCEEDED",
                "Max loop count exceeded for handler " + handlerName + " on node " + node.getId(), false, details);
    }

    private boolean requiresRevisit(HandlerConfig handler, String handlerName) {
        return TransitionName.ON_REWORK.equals(handlerName)
                || handler.getKeepChanges() != null || handler.getSessionPolicy() != null;
    }

    private RevisitDecision revisitDecision(NodeModel node, String handlerName, String summary) {
        var handler = node.getHandler(handlerName);
        return new RevisitDecision(node.getId(), handlerName, handler.getTransition(),
                !Boolean.FALSE.equals(handler.getKeepChanges()),
                resolveReworkSessionPolicy(handler, node.getId(), handlerName),
                nodeExecutionSupportService.extractStringFromJson(summary, "rework_instruction"), null);
    }

    private void prepareTurn(RunEntity run, NodeExecutionEntity execution, boolean clarificationAvailable) {
        try {
            clarificationPaths.prepareTurn(run, execution);
        } catch (ValidationException ex) {
            throw clarificationAvailable ? clarificationFailure(ex.getMessage())
                    : new NodeFailureException("AGENT_WORKSPACE_FAILED", ex.getMessage(), false);
        }
    }

    private JsonNode readTurnSummary(RunEntity run, NodeExecutionEntity execution, boolean clarificationAvailable) {
        try {
            return clarificationPaths.readSummaryIfPresent(run, execution);
        } catch (ValidationException ex) {
            throw clarificationAvailable ? clarificationFailure(ex.getMessage())
                    : new NodeFailureException("NODE_SUMMARY_VALIDATION_FAILED", ex.getMessage(), false);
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

    private NodeFailureException clarificationFailure(String reason) {
        return new NodeFailureException("AI_CLARIFICATION_INVALID", reason, false);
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
        try {
            return mcpWorkspaceMaterializer.materialize(run, flowModel, node, projectRoot, workingRoot);
        } catch (ValidationException ex) {
            throw new NodeFailureException(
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
            return reworkSources.forAttempt(run, currentNodeId, execution)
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
                throw new NodeFailureException(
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
        String runtimeCodingAgent = TextUtil.normalize(TextUtil.trimToNull(settings.getRuntimeCodingAgent()));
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

    private ReworkSessionPolicy resolveReworkSessionPolicy(HandlerConfig handler, String nodeId, String handlerName) {
        String rawPolicy = TextUtil.trimToNull(handler.getSessionPolicy());
        if (rawPolicy == null) {
            return ReworkSessionPolicy.NEW_SESSION;
        }
        try {
            return ReworkSessionPolicy.fromApiValue(rawPolicy);
        } catch (IllegalArgumentException ex) {
            throw new NodeFailureException(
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
