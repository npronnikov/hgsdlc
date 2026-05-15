package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.CatalogContentResolver;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.support.*;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;

import java.util.*;

@Service
public class RunLifecycleService {
    private static final Logger log = LoggerFactory.getLogger(RunLifecycleService.class);
    private static final List<RunStatus> ACTIVE_RUN_STATUSES = List.of(
            RunStatus.CREATED,
            RunStatus.RUNNING,
            RunStatus.WAITING_GATE,
            RunStatus.WAITING_PUBLISH,
            RunStatus.PUBLISH_FAILED
    );

    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final WorkflowRepository flowVersionRepository;
    private final RunStateTxService runStateTxService;
    private final AuditTxService auditTxService;
    private final RunStepService runStepService;
    private final FlowYamlParser flowYamlParser;
    private final ObjectMapper objectMapper;
    private final SettingsService settingsService;
    private final CatalogContentResolver catalogContentResolver;
    private final ClockPort clockPort;
    private final IdentityPort identityPort;
    private final RunPublishService runPublishService;
    private final JsonPayloads jsonPayloads;
    private final RunWorkspacePaths runWorkspacePaths;
    private final WorkspaceFs workspaceFs;
    private final CreateRunValidator createRunValidator;
    private final RunWorkspaceBootstrap runWorkspaceBootstrap;
    private final ProjectRepository projectRepository;

    public RunLifecycleService(
            ExecutionRunRepository runRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            WorkflowRepository flowVersionRepository,
            RunStateTxService runStateTxService,
            AuditTxService auditTxService,
            RunStepService runStepService,
            FlowYamlParser flowYamlParser,
            ObjectMapper objectMapper,
            SettingsService settingsService,
            CatalogContentResolver catalogContentResolver,
            ClockPort clockPort,
            IdentityPort identityPort,
            RunPublishService runPublishService,
            JsonPayloads jsonPayloads,
            RunWorkspacePaths runWorkspacePaths,
            WorkspaceFs workspaceFs,
            CreateRunValidator createRunValidator,
            RunWorkspaceBootstrap runWorkspaceBootstrap,
            ProjectRepository projectRepository
    ) {
        this.runRepository = runRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.flowVersionRepository = flowVersionRepository;
        this.runStateTxService = runStateTxService;
        this.auditTxService = auditTxService;
        this.runStepService = runStepService;
        this.flowYamlParser = flowYamlParser;
        this.objectMapper = objectMapper;
        this.settingsService = settingsService;
        this.catalogContentResolver = catalogContentResolver;
        this.clockPort = clockPort;
        this.identityPort = identityPort;
        this.runPublishService = runPublishService;
        this.jsonPayloads = jsonPayloads;
        this.runWorkspacePaths = runWorkspacePaths;
        this.workspaceFs = workspaceFs;
        this.createRunValidator = createRunValidator;
        this.runWorkspaceBootstrap = runWorkspaceBootstrap;
        this.projectRepository = projectRepository;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RunEntity createRun(CreateRunCommand command, User user) {
        createRunValidator.validateCreateRunCommand(command);
        var project = projectRepository.findById(command.projectId())
                .orElseThrow(() -> new NotFoundException("Project not found: " + command.projectId()));
        if (project.getStatus() != ProjectStatus.ACTIVE) {
            throw new ValidationException("Project is archived and cannot be launched: " + command.projectId());
        }
        FlowVersion flowVersion = flowVersionRepository.findFirstByCanonicalName(command.flowCanonicalName())
                .orElseThrow(() -> new NotFoundException("Flow not found: " + command.flowCanonicalName()));
        boolean debugMode = Boolean.TRUE.equals(command.debugMode());
        if (flowVersion.getStatus() != FlowStatus.PUBLISHED) {
            boolean draftDebugOk = debugMode && flowVersion.getStatus() == FlowStatus.DRAFT;
            if (!draftDebugOk) {
                throw new ValidationException("Flow is not published: " + command.flowCanonicalName());
            }
        }
        if (flowVersion.getLifecycleStatus() != null && flowVersion.getLifecycleStatus() != FlowLifecycleStatus.ACTIVE) {
            throw new ValidationException("Flow is deprecated and cannot be launched: " + command.flowCanonicalName());
        }
        FlowModel flowModel = flowYamlParser.parse(catalogContentResolver.resolveFlowYaml(flowVersion));
        if (flowModel.getNodes() == null || flowModel.getNodes().isEmpty()) {
            throw new ValidationException("Flow has no nodes");
        }
        if (flowModel.getStartNodeId() == null || flowModel.getStartNodeId().isBlank()) {
            throw new ValidationException("Flow start_node_id is required");
        }
        flowModel.setCodingAgent(flowVersion.getCodingAgent());

        String normalizedBranch = createRunValidator.normalizeBranch(command.targetBranch());
        if (!debugMode && !settingsService.isAllowParallelRuns()) {
            boolean activeRunExists = runRepository.existsActiveNonBenchmarkNonDebugRunByProjectBranchAndStatuses(
                    project.getId(), normalizedBranch, ACTIVE_RUN_STATUSES
            );
            if (activeRunExists) {
                throw new ConflictException("Active run already exists for project and target branch");
            }
        }

        UUID runId = UUID.randomUUID();
        AiSessionMode aiSessionMode = createRunValidator.resolveAiSessionMode(command.aiSessionMode());
        String runSessionId = aiSessionMode == AiSessionMode.SHARED_RUN_SESSION ? UUID.randomUUID().toString() : null;
        RunPublishMode publishMode = createRunValidator.resolvePublishMode(command.publishMode());
        createRunValidator.validatePublishModeAvailability(publishMode);
        PrCommitStrategy prCommitStrategy = createRunValidator.resolvePrCommitStrategy(publishMode, command.prCommitStrategy());
        String workBranch = createRunValidator.resolveWorkBranch(runId, command.workBranch(), command.targetBranch());
        RunPublishStatus initialPublishStatus = RunPublishStatus.PENDING;
        RunPublishStatus initialPushStatus = switch (publishMode) {
            case PR, BRANCH -> RunPublishStatus.PENDING;
            case LOCAL -> RunPublishStatus.SKIPPED;
        };
        RunPublishStatus initialPrStatus = publishMode == RunPublishMode.PR
                ? RunPublishStatus.PENDING
                : RunPublishStatus.SKIPPED;

        var runWorkspaceRoot = runWorkspacePaths.resolveRunWorkspaceRoot(settingsService.getWorkspaceRoot(), runId);
        workspaceFs.createDirectories(runWorkspaceRoot);

        List<String> manifestEntries = List.of();
        return runStateTxService.createRun(
                runId,
                project.getId(),
                normalizedBranch,
                flowVersion.getCanonicalName(),
                jsonPayloads.toJson(flowModel),
                aiSessionMode,
                runSessionId,
                publishMode,
                workBranch,
                prCommitStrategy,
                initialPublishStatus,
                initialPushStatus,
                initialPrStatus,
                flowModel.getStartNodeId(),
                command.featureRequest().trim(),
                jsonPayloads.toJson(manifestEntries),
                runWorkspaceRoot.toString(),
                identityPort.resolveActorId(user),
                clockPort.now(),
                createRunValidator.resolveSkipGates(user),
                debugMode
        );
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void startRun(UUID runId) {
        RunEntity run = getRunEntity(runId);
        if (run.getStatus() == RunStatus.CREATED) {
            run = runStateTxService.markRunStarted(runId, clockPort.now());
        }
        if (run.getStatus() == RunStatus.RUNNING) {
            runWorkspaceBootstrap.ensureWorkspacePrepared(run);
            runTickSafely(runId);
        }
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RunEntity resumeRun(UUID runId) {
        RunEntity run = getRunEntity(runId);
        if (run.getStatus() == RunStatus.CREATED || run.getStatus() == RunStatus.RUNNING) {
            startRun(runId);
        } else if (run.getStatus() == RunStatus.WAITING_PUBLISH) {
            runPublishService.dispatchPublish(runId);
        }
        return getRunEntity(runId);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RunEntity cancelRun(UUID runId, User user) {
        return runStateTxService.cancelRun(runId, identityPort.resolveActorId(user));
    }

    private static final Set<String> RETRYABLE_AGENT_ERROR_CODES = Set.of(
            "AGENT_EXECUTION_FAILED", "AGENT_SESSION_RESUME_FAILED"
    );

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RunEntity retryRun(UUID runId, User user) {
        RunEntity run = getRunEntity(runId);
        if (run.getStatus() != RunStatus.FAILED) {
            throw new ConflictException("Retry is allowed only for failed runs");
        }
        String actorId = identityPort.resolveActorId(user);
        if ("NODE_VALIDATION_FAILED".equals(run.getErrorCode())) {
            NodeExecutionEntity failedAi = nodeExecutionRepository
                    .findFirstByRunIdAndNodeIdAndNodeKindAndStatusAndErrorCodeOrderByAttemptNoDesc(
                            run.getId(),
                            run.getCurrentNodeId(),
                            "ai",
                            NodeExecutionStatus.FAILED,
                            "NODE_VALIDATION_FAILED"
                    )
                    .orElseThrow(() -> new ConflictException("No failed AI validation execution found for retry"));
            runStateTxService.resetRunForValidationRetry(run.getId(), failedAi.getNodeId(), actorId, failedAi.getAttemptNo());
        } else if (RETRYABLE_AGENT_ERROR_CODES.contains(run.getErrorCode())) {
            NodeExecutionEntity failedExecution = nodeExecutionRepository
                    .findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
                            run.getId(),
                            run.getCurrentNodeId(),
                            NodeExecutionStatus.FAILED
                    )
                    .orElseThrow(() -> new ConflictException("No failed execution found for retry"));
            runStateTxService.resetRunForAgentRetry(run.getId(), failedExecution.getNodeId(), actorId,
                    failedExecution.getAttemptNo(), run.getErrorCode());
        } else {
            throw new ConflictException("Retry is not supported for error code: " + run.getErrorCode());
        }
        return getRunEntity(runId);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RunEntity giveUpRun(UUID runId, User user) {
        RunEntity run = getRunEntity(runId);
        if (run.getStatus() != RunStatus.FAILED || !"NODE_VALIDATION_FAILED".equals(run.getErrorCode())) {
            throw new ConflictException("Give up is allowed only for failed AI node validation");
        }
        FlowModel flowModel = parseFlowSnapshot(run);
        NodeModel node = flowModel.getNodes() == null ? null
                : flowModel.getNodes().stream()
                        .filter(n -> run.getCurrentNodeId().equals(n.getId()))
                        .findFirst()
                        .orElse(null);
        String onFailureTarget = node == null ? null : node.getHandlerTransition("on_failure");
        if (onFailureTarget == null || onFailureTarget.isBlank()) {
            throw new ConflictException("Current node does not support retry/give-up: no on_failure handler defined");
        }
        boolean targetExists = flowModel.getNodes().stream()
                .anyMatch(n -> onFailureTarget.equals(n.getId()));
        if (!targetExists) {
            throw new ConflictException("on_failure target node not found in flow: " + onFailureTarget);
        }
        String actorId = identityPort.resolveActorId(user);
        runStateTxService.giveUpRun(run.getId(), onFailureTarget, run.getCurrentNodeId(), actorId);
        return getRunEntity(runId);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void recoverActiveRuns() {
        List<RunEntity> activeRuns = runRepository.findByStatusInOrderByCreatedAtAsc(
                List.of(RunStatus.RUNNING, RunStatus.WAITING_GATE, RunStatus.WAITING_PUBLISH)
        );
        for (RunEntity run : activeRuns) {
            auditTxService.appendAudit(run.getId(), null, null, "run_recovered", ActorType.SYSTEM, "runtime", Map.of());
            if (run.getStatus() == RunStatus.RUNNING) {
                runTickSafely(run.getId());
            } else if (run.getStatus() == RunStatus.WAITING_PUBLISH) {
                runPublishService.dispatchPublish(run.getId());
            }
        }
    }

    private void runTickSafely(UUID runId) {
        try {
            runStepService.processRunStep(runId);
        } catch (RuntimeException ex) {
            log.error("runtime tick failed after commit for run_id={}", runId, ex);
            throw ex;
        }
    }

    private RunEntity getRunEntity(UUID runId) {
        return runRepository.findById(runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }

    private FlowModel parseFlowSnapshot(RunEntity run) {
        String json = run.getFlowSnapshotJson();
        if (json == null || json.isBlank()) {
            throw new ConflictException("Run has no flow snapshot");
        }
        try {
            return objectMapper.readValue(json, FlowModel.class);
        } catch (JsonProcessingException ex) {
            throw new ConflictException("Failed to parse flow snapshot: " + ex.getMessage());
        }
    }

}
