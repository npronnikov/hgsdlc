package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.HandlerConfig;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.execution.support.AttemptArtifactPolicy;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RevisitDecision;
import ru.hgd.sdlc.domain.execution.ReworkSessionPolicy;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

@Service
public class CommandNodeExecutionService {

    private final InstructionTemplateRenderer instructionTemplateRenderer;
    private final StepContextResolver stepContextResolver;
    private final NodeExecutionSupportService nodeExecutionSupportService;
    private final AuditTxService auditTxService;
    private final JsonPayloads jsonPayloads;
    private final NodeExecutionTxService nodeExecutionTxService;
    private final ProcessExecutionPort processExecutionPort;
    private final SettingsService settingsService;
    private final RunWorkspacePaths runWorkspacePaths;
    private final RunRepositoryWorkspaceService runRepositoryWorkspaceService;
    private final WorkspaceFs workspaceFs;
    private final RevisitOrchestrationService revisitOrchestrationService;
    private final ObjectMapper objectMapper;
    private final RunWorkerQueueRepository workerQueue;
    private final AcpProcessLifecyclePort acpProcesses;

    public CommandNodeExecutionService(
            InstructionTemplateRenderer instructionTemplateRenderer,
            StepContextResolver stepContextResolver,
            NodeExecutionSupportService nodeExecutionSupportService,
            AuditTxService auditTxService,
            JsonPayloads jsonPayloads,
            NodeExecutionTxService nodeExecutionTxService,
            ProcessExecutionPort processExecutionPort,
            SettingsService settingsService,
            RunWorkspacePaths runWorkspacePaths,
            RunRepositoryWorkspaceService runRepositoryWorkspaceService,
            WorkspaceFs workspaceFs,
            RevisitOrchestrationService revisitOrchestrationService,
            ObjectMapper objectMapper,
            RunWorkerQueueRepository workerQueue,
            AcpProcessLifecyclePort acpProcesses
    ) {
        this.instructionTemplateRenderer = instructionTemplateRenderer;
        this.stepContextResolver = stepContextResolver;
        this.nodeExecutionSupportService = nodeExecutionSupportService;
        this.auditTxService = auditTxService;
        this.jsonPayloads = jsonPayloads;
        this.nodeExecutionTxService = nodeExecutionTxService;
        this.processExecutionPort = processExecutionPort;
        this.settingsService = settingsService;
        this.runWorkspacePaths = runWorkspacePaths;
        this.runRepositoryWorkspaceService = runRepositoryWorkspaceService;
        this.workspaceFs = workspaceFs;
        this.revisitOrchestrationService = revisitOrchestrationService;
        this.objectMapper = objectMapper;
        this.workerQueue = workerQueue;
        this.acpProcesses = acpProcesses;
    }

    public boolean execute(RunStepService stepService, RunEntity run, NodeModel node, NodeExecutionEntity execution) {
        CommandOutput output;
        try {
            output = invoke(run, node, execution, () -> !stepService.isRunCancelled(run.getId()));
        } catch (RunCancelledException ex) {
            nodeExecutionTxService.markNodeExecutionCancelled(run.getId(), execution.getId(), ex.getMessage());
            return false;
        }
        String stepSummaryJson = output.stepSummaryJson();
        String route = output.route();
        if (stepSummaryJson != null) {
            HandlerConfig handler = node.getHandler(route);
            nodeExecutionTxService.markNodeExecutionSucceeded(run.getId(), execution.getId(), node.getId(), stepSummaryJson);
            enforceLoopLimit(stepService, run, node, execution, route, handler, 0);
            if (requiresRevisit(route, handler)) {
                revisitOrchestrationService.revisit(run, execution.getId(), null, revisitDecision(node, output));
                return true;
            }
            stepService.applyTransition(run, execution, null, handler.getTransition(), route);
            return true;
        }
        nodeExecutionTxService.markNodeExecutionSucceeded(run.getId(), execution.getId(), node.getId(), stepSummaryJson);
        stepService.applyTransition(run, execution, null, node.getHandlerTransition(TransitionName.ON_SUCCESS), TransitionName.ON_SUCCESS);
        return true;
    }

    boolean completeOwned(RunStepService steps, RunWork work, RunEntity run, NodeModel node,
            NodeExecutionEntity execution, CommandOutput output) {
        if (output.stepSummaryJson() != null) {
            var handler = node.getHandler(output.route());
            enforceLoopLimit(steps, run, node, execution, output.route(), handler, 1);
            if (requiresRevisit(output.route(), handler)) {
                return steps.completeOwnedRevisit(work, run, revisitDecision(node, output), output.stepSummaryJson());
            }
        }
        return steps.completeOwnedNode(work, output.route(), output.stepSummaryJson());
    }

    private void enforceLoopLimit(RunStepService steps, RunEntity run, NodeModel node, NodeExecutionEntity execution,
            String route, HandlerConfig handler, int additionalCompletions) {
        Integer maxLoopCount = handler.getMaxLoopCount();
        if (maxLoopCount == null) {
            return;
        }
        int completedCount = steps.nodeExecutionRepository().countByRunIdAndNodeIdAndStatus(
                run.getId(), node.getId(), NodeExecutionStatus.SUCCEEDED) + additionalCompletions;
        if (completedCount <= maxLoopCount) {
            return;
        }
        var details = jsonPayloads.mapOf("node_id", node.getId(), "handler", route,
                "completed_count", completedCount, "max_loop_count", maxLoopCount);
        auditTxService.appendAudit(run.getId(), execution.getId(), null, "rework_loop_exhausted",
                ActorType.SYSTEM, "runtime", details);
        throw new RunStepService.NodeFailureException("MAX_LOOP_COUNT_EXCEEDED",
                "Max loop count exceeded for handler " + route + " on node " + node.getId(), false, details);
    }

    private boolean requiresRevisit(String route, HandlerConfig handler) {
        return TransitionName.ON_REWORK.equals(route)
                || handler.getKeepChanges() != null || handler.getSessionPolicy() != null;
    }

    private RevisitDecision revisitDecision(NodeModel node, CommandOutput output) {
        var handler = node.getHandler(output.route());
        return new RevisitDecision(node.getId(), output.route(), handler.getTransition(),
                !Boolean.FALSE.equals(handler.getKeepChanges()),
                resolveReworkSessionPolicy(handler, node.getId(), output.route()),
                nodeExecutionSupportService.extractStringFromJson(output.stepSummaryJson(), "rework_instruction"),
                null);
    }

    /** Executes an already committed attempt on its owner. The caller publishes the selected route. */
    @Transactional(propagation = Propagation.NEVER)
    public Optional<CommandOutput> invokeOwned(RunWork work, RunEntity run, NodeModel node, NodeExecutionEntity execution) {
        if (work.attemptId() == null || !work.attemptId().equals(execution.getId())
                || !work.runId().equals(run.getId()) || !work.runId().equals(execution.getRunId())
                || !work.nodeId().equals(node.getId()) || !work.nodeId().equals(execution.getNodeId())
                || run.getResourceVersion() != work.resourceVersion()
                || execution.getStatus() != NodeExecutionStatus.RUNNING
                || !NodeKind.COMMAND.equals(execution.getNodeKind()) || !isCurrentOwnedAttempt(work)) {
            return Optional.empty();
        }
        try {
            acpProcesses.stop(work.runId(), "leave AI section for shell command");
        } catch (AcpRuntimeException failure) {
            throw new RunStepService.NodeFailureException("ACP_COMPLETION_STOP_UNCONFIRMED", failure.getMessage(),
                    false, failure.getDetails());
        }
        if (!isCurrentOwnedAttempt(work)) {
            return Optional.empty();
        }
        try {
            return Optional.of(invoke(run, node, execution, () -> isCurrentOwnedAttempt(work)));
        } catch (RunCancelledException stopped) {
            return Optional.empty();
        }
    }

    private boolean isCurrentOwnedAttempt(RunWork work) {
        return workerQueue.findOwnedRun(new Identity(work.workerId(), work.incarnationId()), work.runId())
                .filter(row -> row.status() == RunStatus.RUNNING && work.equals(row.fence())).isPresent();
    }

    private CommandOutput invoke(RunEntity run, NodeModel node, NodeExecutionEntity execution,
            BooleanSupplier stillCurrent) {
        AttemptArtifactPolicy attemptArtifactPolicy = nodeExecutionSupportService.resolveAttemptArtifactPolicy(run, node, execution);
        nodeExecutionSupportService.carryForwardRunScopedProducedArtifacts(run, node, execution, attemptArtifactPolicy);
        List<Map<String, Object>> resolvedContext = nodeExecutionSupportService.resolveExecutionContext(run, node);
        FlowModel flowModel = parseFlowSnapshot(run);
        renderCommandTemplate(run, flowModel, node);
        Path nodeExecutionDir = runWorkspacePaths.resolveNodeExecutionRoot(run, execution);
        Path stdoutPath = nodeExecutionDir.resolve("command.stdout.log");
        Path stderrPath = nodeExecutionDir.resolve("command.stderr.log");
        auditTxService.appendAudit(
                run.getId(),
                execution.getId(),
                null,
                "command_invocation_started",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf("node_id", node.getId(), "execution_context", resolvedContext));

        Map<String, Map<String, String>> beforeMutations = nodeExecutionSupportService.snapshotMutations(run, node.getExpectedMutations());
        Map<String, Map<String, String>> beforeGlobProduced = nodeExecutionSupportService.snapshotGlobProducedArtifacts(
                run,
                execution,
                node.getProducedArtifacts());
        Map<String, String> beforeExplicitProduced = nodeExecutionSupportService.snapshotExplicitProducedArtifacts(
                run,
                execution,
                node.getProducedArtifacts());
        List<String> command = resolveCommandArgs(node);
        CommandResult commandResult = executeCommand(run, flowModel, node, command, stdoutPath, stderrPath);
        if (!stillCurrent.getAsBoolean()) {
            throw new RunCancelledException("Run cancelled by user");
        }
        nodeExecutionSupportService.materializeDeclaredArtifacts(
                run, node, execution, NodeKind.COMMAND, commandResult, beforeExplicitProduced, attemptArtifactPolicy);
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
                "command_invocation_finished",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf(
                        "exit_code", commandResult.exitCode(),
                        "stdout_path", commandResult.stdoutPath(),
                        "stderr_path", commandResult.stderrPath(),
                        "stdout", TextUtil.truncate(commandResult.stdout(), 12000),
                        "stderr", TextUtil.truncate(commandResult.stderr(), 12000)));

        String stepSummaryJson = nodeExecutionSupportService.extractStepSummary(run, execution, commandResult.stdout());
        if (stepSummaryJson != null) {
            nodeExecutionSupportService.validateStepSummaryOrThrow(stepSummaryJson, NodeKind.COMMAND, node.getId(), execution.getAttemptNo());
        }
        if (stepSummaryJson == null) {
            return new CommandOutput(TransitionName.ON_SUCCESS, null);
        }
        String route = nodeExecutionSupportService.extractStepSummaryRoute(stepSummaryJson);
        if (route == null) {
            throw new RunStepService.NodeFailureException(
                    "NODE_SUMMARY_VALIDATION_FAILED",
                    "step-summary route is required for command node: " + node.getId(),
                    false,
                    jsonPayloads.mapOf(
                            "node_id", node.getId(),
                            "attempt", execution.getAttemptNo(),
                            "required_field", "route"
                    )
            );
        }
        HandlerConfig handler = node.getHandler(route);
        if (handler == null) {
            List<String> availableRoutes = new ArrayList<>(node.getHandlers().keySet());
            auditTxService.appendAudit(
                    run.getId(), execution.getId(), null,
                    "transition_not_found", ActorType.SYSTEM, "runtime",
                    jsonPayloads.mapOf("node_id", node.getId(), "requested_route", route, "available_routes", availableRoutes)
            );
            throw new RunStepService.NodeFailureException(
                    "TRANSITION_NOT_FOUND",
                    "Requested route not declared in flow: " + route + " on node " + node.getId(),
                    false,
                    jsonPayloads.mapOf("requested_route", route, "available_routes", availableRoutes)
            );
        }
        return new CommandOutput(route, stepSummaryJson);
    }

    public record CommandOutput(String route, String stepSummaryJson) {}

    private List<String> resolveCommandArgs(NodeModel node) {
        var spec = node.getCommandSpec();
        if (spec != null && spec.has("args") && spec.get("args").isArray()) {
            String shell = spec.has("shell") ? spec.get("shell").asText("bash") : "bash";
            var argsNode = spec.get("args");
            List<String> command = new ArrayList<>();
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

    private CommandResult executeCommand(
            RunEntity run,
            FlowModel flowModel,
            NodeModel node,
            List<String> command,
            Path stdoutPath,
            Path stderrPath
    ) {
        if (command == null) {
            workspaceFs.writeFile(stdoutPath, new byte[0]);
            workspaceFs.writeFile(stderrPath, new byte[0]);
            return new CommandResult(0, "", "", stdoutPath.toString(), stderrPath.toString());
        }
        String instruction = TextUtil.trimToNull(node.getInstruction());
        Path workingDirectory = resolveWorkingDirectory(run, flowModel, command);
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
                throw new RunStepService.NodeFailureException(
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
            throw new RunStepService.NodeFailureException("COMMAND_EXECUTION_FAILED", ex.getMessage(), false);
        }
    }

    private Path resolveWorkingDirectory(
            RunEntity run,
            FlowModel flowModel,
            List<String> command
    ) {
        Path runRoot = runWorkspacePaths.resolveRunWorkspaceRoot(run);
        if (flowModel != null && flowModel.isMultirepositoryEnabled()) {
            return runRoot;
        }
        String commandText = String.join(" ", command);
        if (referencesRunWorkspace(commandText)) {
            return runRoot;
        }
        // Primary-репозиторий лежит в <runRoot>/<alias>, а alias не обязан быть "main"
        // (проект из URL репозитория получает alias из имени репозитория) — резолвим
        // корень по фактическим repo-биндингам рана, а не по жёсткому slug.
        return runRepositoryWorkspaceService.primaryRepositoryRoot(run);
    }

    private boolean referencesRunWorkspace(String commandText) {
        String normalized = commandText == null ? "" : commandText.replace('\\', '/');
        return normalized.contains(RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG + "/")
                || normalized.contains(".hgsdlc/");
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

    private static class RunCancelledException extends RuntimeException {
        private RunCancelledException(String message) {
            super(message);
        }
    }

    private FlowModel parseFlowSnapshot(RunEntity run) {
        try {
            return objectMapper.readValue(run.getFlowSnapshotJson(), FlowModel.class);
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Invalid run flow_snapshot_json");
        }
    }

    private void renderCommandTemplate(RunEntity run, FlowModel flowModel, NodeModel node) {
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
}
