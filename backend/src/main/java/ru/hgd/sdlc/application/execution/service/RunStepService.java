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
    private static final String DEFAULT_GATE_ASSIGNEE_ROLE = Role.TECH_APPROVER.name();
    private static final Set<String> FAILURE_TRANSITIONS = Set.of("on_failure");

    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionArtifactVersionRepository artifactVersionRepository;
    private final ExecutionAuditEventRepository auditEventRepository;
    private final RunStateTxService runStateTxService;
    private final NodeExecutionTxService nodeExecutionTxService;
    private final GateTxService gateTxService;
    private final PublishPipelineTxService publishPipelineTxService;
    private final AuditTxService auditTxService;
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
    @Autowired JsonPayloads jsonPayloads;
    @Autowired RunWorkspacePaths runWorkspacePaths;
    @Autowired WorkspaceFs workspaceFs;
    @Autowired ArtifactPathResolver artifactPathResolver;
    @Autowired HumanInputArtifactResolver humanInputArtifactResolver;
    @Autowired StepSummaryService stepSummaryService;
    @Autowired NodeCheckpointService nodeCheckpointService;
    @Autowired GatePayloadBuilder gatePayloadBuilder;
    @Autowired ArtifactMaterializer artifactMaterializer;
    @Autowired NodeExecutionSupportService nodeExecutionSupportService;
    private final AiNodeExecutionService aiNodeExecutionService = new AiNodeExecutionService();
    private final CommandNodeExecutionService commandNodeExecutionService = new CommandNodeExecutionService();

    public RunStepService(
            ExecutionRunRepository runRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            ExecutionArtifactVersionRepository artifactVersionRepository,
            ExecutionAuditEventRepository auditEventRepository,
            RunStateTxService runStateTxService,
            NodeExecutionTxService nodeExecutionTxService,
            GateTxService gateTxService,
            PublishPipelineTxService publishPipelineTxService,
            AuditTxService auditTxService,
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
            @Value("${runtime.max-tick-iterations:128}") Integer maxTickIterations) {
        this.runRepository = runRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.artifactVersionRepository = artifactVersionRepository;
        this.auditEventRepository = auditEventRepository;
        this.runStateTxService = runStateTxService;
        this.nodeExecutionTxService = nodeExecutionTxService;
        this.gateTxService = gateTxService;
        this.publishPipelineTxService = publishPipelineTxService;
        this.auditTxService = auditTxService;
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
            nodeExecutionTxService.markNodeExecutionFailed(run.getId(), execution.getId(), ex.errorCode, ex.getMessage(),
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

        String normalizedErrorCode = TextUtil.normalize(TextUtil.trimToNull(errorCode));
        if (normalizedErrorCode.isBlank() || !retryPolicy.onErrors().contains(normalizedErrorCode)) {
            return false;
        }

        int consecutiveFailures = countConsecutiveRetryableFailures(run.getId(), node.getId(), retryPolicy.onErrors());
        int usedRetries = Math.max(0, consecutiveFailures - 1);
        if (usedRetries >= retryPolicy.attempts()) {
            auditTxService.appendAudit(
                    run.getId(),
                    execution.getId(),
                    null,
                    "node_auto_retry_exhausted",
                    ActorType.SYSTEM,
                    "runtime",
                    jsonPayloads.mapOf(
                            "node_id", node.getId(),
                            "error_code", errorCode,
                            "attempts", retryPolicy.attempts(),
                            "used_retries", usedRetries
                    ));
            return false;
        }

        int retryNo = usedRetries + 1;
        auditTxService.appendAudit(
                run.getId(),
                execution.getId(),
                null,
                "node_auto_retry_scheduled",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf(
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
            String normalizedErrorCode = TextUtil.normalize(TextUtil.trimToNull(candidate.getErrorCode()));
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
            String normalizedErrorCode = TextUtil.normalize(TextUtil.trimToNull(onErrorNode.asText(null)));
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
        return aiNodeExecutionService.execute(this, run, node, execution);
    }

    void renderAiNodeInstructionTemplate(RunEntity run, FlowModel flowModel, NodeModel node) {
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
        return commandNodeExecutionService.execute(this, run, node, execution);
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
        gateTxService.openGate(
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
            auditTxService.appendAudit(
                    run.getId(),
                    execution.getId(),
                    null,
                    "gate_auto_skipped",
                    ActorType.SYSTEM,
                    "runtime",
                    jsonPayloads.mapOf(
                            "node_id", node.getId(),
                            "gate_kind", gateKind.name().toLowerCase(Locale.ROOT),
                            "allowed_roles", node.getAllowedRoles() == null ? List.of() : node.getAllowedRoles()
                    ));
            if (gateKind == GateKind.HUMAN_INPUT) {
                createHumanInputOutputFiles(run, node, execution);
                nodeExecutionTxService.markNodeExecutionSucceeded(run.getId(), execution.getId(), node.getId(), null);
                applyTransition(run, execution, null, node.getHandlerTransition("on_submit"), "auto_on_submit");
            } else {
                nodeExecutionTxService.markNodeExecutionSucceeded(run.getId(), execution.getId(), node.getId(), null);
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
            runStateTxService.completeRun(run.getId(), execution.getId(), node.getId(), RunStatus.FAILED);
            return false;
        }
        publishPipelineTxService.markRunWaitingPublish(run.getId(), execution.getId(), node.getId());
        runPublishService.dispatchPublish(run.getId());
        return false;
    }

    CodingAgentPort resolveCodingAgentStrategy(FlowModel flowModel) {
        String flowCodingAgent = TextUtil.normalize(TextUtil.trimToNull(flowModel.getCodingAgent()));
        String runtimeCodingAgent = TextUtil.normalize(TextUtil.trimToNull(settingsService.getRuntimeCodingAgent()));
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
        String instruction = TextUtil.trimToNull(node.getInstruction());
        if (instruction == null) {
            return null;
        }
        return List.of("bash", "-lc", instruction);
    }

    CommandResult executeCommand(RunEntity run, NodeModel node, Path stdoutPath, Path stderrPath) {
        List<String> command = resolveCommandArgs(node);
        if (command == null) {
            workspaceFs.writeFile(stdoutPath, new byte[0]);
            workspaceFs.writeFile(stderrPath, new byte[0]);
            return new CommandResult(0, "", "", stdoutPath.toString(), stderrPath.toString());
        }
        String instruction = TextUtil.trimToNull(node.getInstruction());
        Path workingDirectory = runWorkspacePaths.resolveProjectScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run));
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
                        jsonPayloads.mapOf(
                                "exit_code", exitCode,
                                "stdout", TextUtil.truncate(commandResult.stdout(), 4000),
                                "stderr", TextUtil.truncate(commandResult.stderr(), 4000),
                                "instruction", TextUtil.truncate(instruction, 1000)));
            }
            return commandResult;
        } catch (ProcessExecutionPort.ProcessCancelledException ex) {
            throw new RunCancelledException(ex.getMessage());
        } catch (IOException ex) {
            throw new NodeFailureException("COMMAND_EXECUTION_FAILED", ex.getMessage(), false);
        }
    }

    CommandResult runProcess(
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

    void materializeDeclaredArtifacts(
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution,
            String nodeKind,
            CommandResult commandResult) {
        nodeExecutionSupportService.materializeDeclaredArtifacts(run, node, execution, nodeKind, commandResult);
    }

    void validateNodeOutputs(
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution,
            Map<String, String> beforeMutations,
            Map<String, Map<String, String>> beforeGlobProduced) {
        nodeExecutionSupportService.validateNodeOutputs(run, node, execution, beforeMutations, beforeGlobProduced);
    }

    Map<String, String> snapshotMutations(RunEntity run, List<PathRequirement> mutations) {
        return nodeExecutionSupportService.snapshotMutations(run, mutations);
    }

    Map<String, Map<String, String>> snapshotGlobProducedArtifacts(
            RunEntity run, NodeExecutionEntity execution, List<PathRequirement> produced) {
        return nodeExecutionSupportService.snapshotGlobProducedArtifacts(run, execution, produced);
    }

    List<Map<String, Object>> resolveExecutionContext(RunEntity run, NodeModel node) {
        return nodeExecutionSupportService.resolveExecutionContext(run, node);
    }

    void applyTransition(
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
        runStateTxService.applyTransition(
                run.getId(),
                execution == null ? null : execution.getId(),
                gate == null ? null : gate.getId(),
                targetNodeId,
                transitionLabel);
    }

    private void failRun(RunEntity run, String errorCode, String message) {
        runStateTxService.failRun(run.getId(), errorCode, message);
    }

    private NodeExecutionEntity createNodeExecution(RunEntity run, NodeModel node, String nodeKind) {
        int attempt = nodeExecutionRepository.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(), node.getId())
                .map(NodeExecutionEntity::getAttemptNo)
                .orElse(0) + 1;
        return nodeExecutionTxService.createNodeExecution(run.getId(), node.getId(), nodeKind, attempt);
    }


    String extractStepSummaryRoute(String stepSummaryJson) {
        return stepSummaryService.extractStepSummaryRoute(stepSummaryJson);
    }

    String extractStringFromJson(String json, String field) {
        return stepSummaryService.extractStringFromJson(json, field);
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

    FlowModel parseFlowSnapshot(RunEntity run) {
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

    Path resolveProjectRoot(RunEntity run) {
        return nodeExecutionSupportService.resolveProjectRoot(run);
    }

    Path resolveNodeExecutionRoot(RunEntity run, NodeExecutionEntity execution) {
        return nodeExecutionSupportService.resolveNodeExecutionRoot(run, execution);
    }

    private Path resolvePath(RunEntity run, String scopeRaw, String value) {
        return nodeExecutionSupportService.resolvePath(run, scopeRaw, value);
    }

    private boolean isGlobPattern(String path) {
        return nodeExecutionSupportService.isGlobPattern(path);
    }

    private Path resolveGlobBase(RunEntity run, NodeExecutionEntity execution, String scopeRaw) {
        return nodeExecutionSupportService.resolveGlobBase(run, execution, scopeRaw);
    }

    private Path resolveProducedArtifactPath(RunEntity run, NodeExecutionEntity execution, String scopeRaw,
            String fileName) {
        return nodeExecutionSupportService.resolveProducedArtifactPath(run, execution, scopeRaw, fileName);
    }

    private Path resolveArtifactRefPath(RunEntity run, String sourceNodeId, String scopeRaw, String fileName) {
        return nodeExecutionSupportService.resolveArtifactRefPath(run, sourceNodeId, scopeRaw, fileName);
    }

    private Path resolveArtifactRefGlobMatch(Path base, String pattern) {
        return nodeExecutionSupportService.resolveArtifactRefGlobMatch(base, pattern);
    }

    private String fileChecksumOrNull(Path path) {
        return nodeExecutionSupportService.fileChecksumOrNull(path);
    }

    private long fileSize(Path path) {
        return nodeExecutionSupportService.fileSize(path);
    }

    private ArtifactScope toArtifactScope(String scopeRaw) {
        return nodeExecutionSupportService.toArtifactScope(scopeRaw);
    }

    private String defaultScope(String scopeRaw) {
        return nodeExecutionSupportService.defaultScope(scopeRaw);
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

    boolean isRunCancelled(UUID runId) {
        return runRepository.findById(runId)
                .map((runEntity) -> runEntity.getStatus() == RunStatus.CANCELLED)
                .orElse(false);
    }

    private boolean isRunTerminal(RunStatus status) {
        return status == RunStatus.COMPLETED || status == RunStatus.FAILED || status == RunStatus.CANCELLED;
    }

    String normalizeNodeKind(NodeModel node) {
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
        if ("external_command".equals(normalized)) {
            return "command";
        }
        return normalized;
    }

    private String artifactKeyForPath(String path) {
        return nodeExecutionSupportService.artifactKeyForPath(path);
    }

    private String artifactKeyForGlobMatch(String relativePath) {
        return nodeExecutionSupportService.artifactKeyForGlobMatch(relativePath);
    }


    AuditTxService auditTxService() {
        return auditTxService;
    }

    NodeExecutionTxService nodeExecutionTxService() {
        return nodeExecutionTxService;
    }

    ExecutionTraceBuilder executionTraceBuilder() {
        return executionTraceBuilder;
    }

    JsonPayloads jsonPayloads() {
        return jsonPayloads;
    }

    SettingsService settingsService() {
        return settingsService;
    }

    ExecutionNodeExecutionRepository nodeExecutionRepository() {
        return nodeExecutionRepository;
    }

    ObjectMapper objectMapper() {
        return objectMapper;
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

    String extractStepSummary(RunEntity run, NodeExecutionEntity execution, String stdout) {
        return nodeExecutionSupportService.extractStepSummary(run, execution, stdout);
    }

    Path resolveStepSummaryPath(RunEntity run, NodeExecutionEntity execution) {
        return nodeExecutionSupportService.resolveStepSummaryPath(run, execution);
    }

    void validateStepSummaryOrThrow(String stepSummaryJson, String nodeKind, String nodeId, int attemptNo) {
        nodeExecutionSupportService.validateStepSummaryOrThrow(stepSummaryJson, nodeKind, nodeId, attemptNo);
    }

    record AgentSessionSelection(
            AiSessionMode sessionMode,
            AgentSessionCommandMode commandMode,
            String sessionId
    ) {}

    record ReworkContext(
            String reworkInstruction,
            String sessionPolicy
    ) {}

    static class RunCancelledException extends RuntimeException {
        private RunCancelledException(String message) {
            super(message);
        }
    }
}
