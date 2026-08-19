package ru.hgd.sdlc.application.execution.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.CatalogContentResolver;
import ru.hgd.sdlc.application.execution.config.RuntimeRetryProperties;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.command.RunOutboundHookEntry;
import ru.hgd.sdlc.application.execution.command.RunModelReplacementEntry;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshotService;
import ru.hgd.sdlc.application.execution.model.RunModelResolution;
import ru.hgd.sdlc.application.execution.support.*;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.ScmProviderUsageService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.webhook.service.HookDispatchService;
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
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.project.RepositoryAlias;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;

import java.time.Instant;
import java.util.*;

@Service
public class RunLifecycleService {
    private static final Logger log = LoggerFactory.getLogger(RunLifecycleService.class);

    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final WorkflowRepository flowVersionRepository;
    private final RunStateTxService runStateTxService;
    private final AuditTxService auditTxService;
    private final RunStepService runStepService;
    private final FlowYamlParser flowYamlParser;
    private final SettingsService settingsService;
    private final CatalogContentResolver catalogContentResolver;
    private final ClockPort clockPort;
    private final IdentityPort identityPort;
    private final RunPublishService runPublishService;
    private final JsonPayloads jsonPayloads;
    private final RunWorkspacePaths runWorkspacePaths;
    private final WorkspaceFs workspaceFs;
    private final FlowSnapshotPathNormalizer flowSnapshotPathNormalizer;
    private final CreateRunValidator createRunValidator;
    private final RunWorkspaceBootstrap runWorkspaceBootstrap;
    private final RevisitWorkspaceService revisitWorkspaceService;
    private final ProjectRepository projectRepository;
    private final AiInstructionEnvVarScanner aiInstructionEnvVarScanner;
    private final HookDispatchService hookDispatchService;
    private final AuthorizationService authorizationService;
    private final RunRepositorySelectionService runRepositorySelectionService;
    private final MultirepoFlowPathService multirepoFlowPathService;
    private final RunRepositoryRepository runRepositoryRepository;
    private final AcpProcessLifecyclePort acpProcessLifecyclePort;
    private final ScmProviderUsageService scmProviderUsageService;
    private final McpRunSnapshotService mcpRunSnapshotService;
    private final RuntimeRetryProperties runtimeRetryProperties;
    private final RunModelResolutionService runModelResolutionService;

    public RunLifecycleService(
            ExecutionRunRepository runRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            WorkflowRepository flowVersionRepository,
            RunStateTxService runStateTxService,
            AuditTxService auditTxService,
            RunStepService runStepService,
            FlowYamlParser flowYamlParser,
            SettingsService settingsService,
            CatalogContentResolver catalogContentResolver,
            ClockPort clockPort,
            IdentityPort identityPort,
            RunPublishService runPublishService,
            JsonPayloads jsonPayloads,
            RunWorkspacePaths runWorkspacePaths,
            WorkspaceFs workspaceFs,
            FlowSnapshotPathNormalizer flowSnapshotPathNormalizer,
            CreateRunValidator createRunValidator,
            RunWorkspaceBootstrap runWorkspaceBootstrap,
            RevisitWorkspaceService revisitWorkspaceService,
            ProjectRepository projectRepository,
            AiInstructionEnvVarScanner aiInstructionEnvVarScanner,
            HookDispatchService hookDispatchService,
            AuthorizationService authorizationService,
            RunRepositorySelectionService runRepositorySelectionService,
            MultirepoFlowPathService multirepoFlowPathService,
            RunRepositoryRepository runRepositoryRepository,
            AcpProcessLifecyclePort acpProcessLifecyclePort,
            ScmProviderUsageService scmProviderUsageService,
            McpRunSnapshotService mcpRunSnapshotService,
            RuntimeRetryProperties runtimeRetryProperties
    ) {
        this(
                runRepository, nodeExecutionRepository, flowVersionRepository, runStateTxService,
                auditTxService, runStepService, flowYamlParser, settingsService, catalogContentResolver,
                clockPort, identityPort, runPublishService, jsonPayloads, runWorkspacePaths, workspaceFs,
                flowSnapshotPathNormalizer, createRunValidator, runWorkspaceBootstrap, revisitWorkspaceService,
                projectRepository, aiInstructionEnvVarScanner, hookDispatchService, authorizationService,
                runRepositorySelectionService, multirepoFlowPathService, runRepositoryRepository,
                acpProcessLifecyclePort, scmProviderUsageService, mcpRunSnapshotService,
                runtimeRetryProperties, null
        );
    }

    @Autowired
    public RunLifecycleService(
            ExecutionRunRepository runRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            WorkflowRepository flowVersionRepository,
            RunStateTxService runStateTxService,
            AuditTxService auditTxService,
            RunStepService runStepService,
            FlowYamlParser flowYamlParser,
            SettingsService settingsService,
            CatalogContentResolver catalogContentResolver,
            ClockPort clockPort,
            IdentityPort identityPort,
            RunPublishService runPublishService,
            JsonPayloads jsonPayloads,
            RunWorkspacePaths runWorkspacePaths,
            WorkspaceFs workspaceFs,
            FlowSnapshotPathNormalizer flowSnapshotPathNormalizer,
            CreateRunValidator createRunValidator,
            RunWorkspaceBootstrap runWorkspaceBootstrap,
            RevisitWorkspaceService revisitWorkspaceService,
            ProjectRepository projectRepository,
            AiInstructionEnvVarScanner aiInstructionEnvVarScanner,
            HookDispatchService hookDispatchService,
            AuthorizationService authorizationService,
            RunRepositorySelectionService runRepositorySelectionService,
            MultirepoFlowPathService multirepoFlowPathService,
            RunRepositoryRepository runRepositoryRepository,
            AcpProcessLifecyclePort acpProcessLifecyclePort,
            ScmProviderUsageService scmProviderUsageService,
            McpRunSnapshotService mcpRunSnapshotService,
            RuntimeRetryProperties runtimeRetryProperties,
            RunModelResolutionService runModelResolutionService
    ) {
        this.runRepository = runRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.flowVersionRepository = flowVersionRepository;
        this.runStateTxService = runStateTxService;
        this.auditTxService = auditTxService;
        this.runStepService = runStepService;
        this.flowYamlParser = flowYamlParser;
        this.settingsService = settingsService;
        this.catalogContentResolver = catalogContentResolver;
        this.clockPort = clockPort;
        this.identityPort = identityPort;
        this.runPublishService = runPublishService;
        this.jsonPayloads = jsonPayloads;
        this.runWorkspacePaths = runWorkspacePaths;
        this.workspaceFs = workspaceFs;
        this.flowSnapshotPathNormalizer = flowSnapshotPathNormalizer;
        this.createRunValidator = createRunValidator;
        this.runWorkspaceBootstrap = runWorkspaceBootstrap;
        this.revisitWorkspaceService = revisitWorkspaceService;
        this.projectRepository = projectRepository;
        this.aiInstructionEnvVarScanner = aiInstructionEnvVarScanner;
        this.hookDispatchService = hookDispatchService;
        this.authorizationService = authorizationService;
        this.runRepositorySelectionService = runRepositorySelectionService;
        this.multirepoFlowPathService = multirepoFlowPathService;
        this.runRepositoryRepository = runRepositoryRepository;
        this.acpProcessLifecyclePort = acpProcessLifecyclePort;
        this.scmProviderUsageService = scmProviderUsageService;
        this.mcpRunSnapshotService = mcpRunSnapshotService;
        this.runtimeRetryProperties = runtimeRetryProperties;
        this.runModelResolutionService = runModelResolutionService;
    }

    public RunLifecycleService(
            ExecutionRunRepository runRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            WorkflowRepository flowVersionRepository,
            RunStateTxService runStateTxService,
            AuditTxService auditTxService,
            RunStepService runStepService,
            FlowYamlParser flowYamlParser,
            SettingsService settingsService,
            CatalogContentResolver catalogContentResolver,
            ClockPort clockPort,
            IdentityPort identityPort,
            RunPublishService runPublishService,
            JsonPayloads jsonPayloads,
            RunWorkspacePaths runWorkspacePaths,
            WorkspaceFs workspaceFs,
            FlowSnapshotPathNormalizer flowSnapshotPathNormalizer,
            CreateRunValidator createRunValidator,
            RunWorkspaceBootstrap runWorkspaceBootstrap,
            RevisitWorkspaceService revisitWorkspaceService,
            ProjectRepository projectRepository,
            AiInstructionEnvVarScanner aiInstructionEnvVarScanner,
            HookDispatchService hookDispatchService,
            AuthorizationService authorizationService,
            RunRepositorySelectionService runRepositorySelectionService,
            MultirepoFlowPathService multirepoFlowPathService,
            RunRepositoryRepository runRepositoryRepository,
            AcpProcessLifecyclePort acpProcessLifecyclePort,
            ScmProviderUsageService scmProviderUsageService,
            RuntimeRetryProperties runtimeRetryProperties
    ) {
        this(
                runRepository,
                nodeExecutionRepository,
                flowVersionRepository,
                runStateTxService,
                auditTxService,
                runStepService,
                flowYamlParser,
                settingsService,
                catalogContentResolver,
                clockPort,
                identityPort,
                runPublishService,
                jsonPayloads,
                runWorkspacePaths,
                workspaceFs,
                flowSnapshotPathNormalizer,
                createRunValidator,
                runWorkspaceBootstrap,
                revisitWorkspaceService,
                projectRepository,
                aiInstructionEnvVarScanner,
                hookDispatchService,
                authorizationService,
                runRepositorySelectionService,
                multirepoFlowPathService,
                runRepositoryRepository,
                acpProcessLifecyclePort,
                scmProviderUsageService,
                null,
                runtimeRetryProperties,
                null
        );
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RunEntity createRun(CreateRunCommand command, User user) {
        createRunValidator.validateCreateRunCommand(command);
        RunLaunchSource launchSource = createRunValidator.resolveLaunchSource(command.launchSource());
        var project = user == null
                ? projectRepository.findById(command.projectId())
                    .orElseThrow(() -> new NotFoundException("Project not found: " + command.projectId()))
                : switch (launchSource) {
                    case PRODUCT_UI -> authorizationService.requireLaunchFromProductUi(command.projectId(), user);
                    case RUN_CONSOLE, FLOW_DEBUGGER -> authorizationService.requireLaunchFromRunConsole(
                            command.projectId(), user
                    );
                    case SCHEDULE, EXTERNAL_API, BENCHMARK -> throw new ValidationException(
                            "Automated launch source requires a system context: " + launchSource.apiValue()
                    );
                };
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
        String modelResolutionJson = null;
        if (runModelResolutionService != null && hasAiNodes(flowModel)) {
            boolean interactiveRunConsoleLaunch = launchSource == RunLaunchSource.RUN_CONSOLE && user != null;
            RunModelResolution modelResolution = runModelResolutionService.resolve(
                    flowModel,
                    flowVersion.getCodingAgent(),
                    command.runModel(),
                    false
            );
            if (interactiveRunConsoleLaunch) {
                modelResolution = runModelResolutionService.confirmReplacements(
                        modelResolution,
                        Boolean.TRUE.equals(command.confirmModelReplacements())
                                ? allReplacements(modelResolution)
                                : command.confirmedModelReplacements()
                );
            }
            flowModel = modelResolution.resolvedFlow();
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("version", 1);
            metadata.put("selected_model", modelResolution.selectedModel());
            metadata.put("available_models", modelResolution.availableModelIds());
            metadata.put("defaulted_node_ids", modelResolution.defaultedNodeIds());
            metadata.put("replacements", modelResolution.replacements());
            metadata.put("confirmation", modelResolution.confirmation().name().toLowerCase(Locale.ROOT));
            modelResolutionJson = jsonPayloads.toJson(metadata);
        }
        Set<String> requiredEnvVars = aiInstructionEnvVarScanner.collectRequiredEnvVars(flowModel);
        Set<String> providedEnvVars = collectProvidedEnvVars(command.env());
        Set<String> missingEnvVars = new TreeSet<>(requiredEnvVars);
        missingEnvVars.removeAll(providedEnvVars);
        if (!missingEnvVars.isEmpty()) {
            throw new ValidationException("Missing env variables: " + String.join(", ", missingEnvVars));
        }
        List<ProjectRepositoryEntity> selectedRepositories =
                runRepositorySelectionService.resolveSelectedRepositories(project.getId(), command.repositoryAliases());
        RunPublishMode publishMode = createRunValidator.resolvePublishMode(command.publishMode());
        scmProviderUsageService.validateProjectRun(project, selectedRepositories, publishMode);
        Set<String> selectedAliases = selectedRepositories.stream()
                .map(ProjectRepositoryEntity::getAlias)
                .collect(java.util.stream.Collectors.toCollection(TreeSet::new));
        Set<String> flowAliases = multirepoFlowPathService.extractProjectPathAliases(flowModel);

        if (flowModel.isMultirepositoryEnabled()) {
            Map<String, String> mapping = command.repositoryAliasMapping();
            if (flowAliases.equals(selectedAliases) && mapping.isEmpty()) {
                mapping = flowAliases.stream().collect(java.util.stream.Collectors.toMap(alias -> alias, alias -> alias));
            }
            multirepoFlowPathService.validateAliasMapping(flowAliases, selectedAliases, mapping);
            multirepoFlowPathService.applyAliasMappingAndNormalizeSnapshot(flowModel, mapping);
        }

        String flowRepositoryAlias = resolveFlowRepositoryAlias(flowModel, selectedAliases, command.flowRepositoryAlias());
        Map<String, String> effectiveBranches = resolveEffectiveBranches(selectedRepositories, command);
        String legacyMirrorAlias = flowModel.isMultirepositoryEnabled()
                ? selectedRepositories.getFirst().getAlias()
                : flowRepositoryAlias;
        String normalizedBranch = effectiveBranches.get(legacyMirrorAlias);
        if (TextUtil.trimToNull(normalizedBranch) == null) {
            throw new ValidationException("primary repository target branch is required");
        }
        if (!debugMode && !settingsService.isAllowParallelRuns()) {
            Optional<ExecutionRunRepository.BlockingRun> blockingRun = runRepository.findLatestActiveNonBenchmarkNonDebugRunByProjectBranchAndStatuses(
                    project.getId(), normalizedBranch, RunStatus.parallelBlockingStatuses()
            );
            if (blockingRun.isPresent()) {
                throw new ConflictException(blockingRunMessage(blockingRun.get()));
            }
        }

        UUID runId = UUID.randomUUID();
        AiSessionMode aiSessionMode = createRunValidator.resolveAiSessionMode(command.aiSessionMode());
        String runSessionId = null;
        RunGateMode gateMode = createRunValidator.resolveGateMode(command.gateMode());
        PrCommitStrategy prCommitStrategy = createRunValidator.resolvePrCommitStrategy(publishMode, command.prCommitStrategy());
        String workBranch = createRunValidator.resolveWorkBranch(runId, command.workBranch(), normalizedBranch);
        RunPublishStatus initialPublishStatus = RunPublishStatus.PENDING;
        RunPublishStatus initialPushStatus = switch (publishMode) {
            case PR, BRANCH, DIRECT_PUSH -> RunPublishStatus.PENDING;
            case LOCAL -> RunPublishStatus.SKIPPED;
        };
        RunPublishStatus initialPrStatus = publishMode == RunPublishMode.PR
                ? RunPublishStatus.PENDING
                : RunPublishStatus.SKIPPED;

        var runWorkspaceRoot = runWorkspacePaths.resolveRunWorkspaceRoot(settingsService.getWorkspaceRoot(), runId);
        workspaceFs.createDirectories(runWorkspaceRoot);

        String environmentJson = jsonPayloads.toJson(command.env() == null ? Map.of() : command.env());
        String launchParamsJson = jsonPayloads.toJson(new RunLaunchSnapshot(
                command.featureRequest().trim(),
                aiSessionMode.apiValue(),
                publishMode.apiValue(),
                gateMode.name().toLowerCase(Locale.ROOT),
                prCommitStrategy == null ? null : prCommitStrategy.name().toLowerCase(Locale.ROOT),
                debugMode,
                command.env() == null ? Map.of() : command.env(),
                command.outboundHooks().stream().map(RunOutboundHookEntry::hookId).toList(),
                command.repositoryAliases(),
                flowRepositoryAlias,
                command.repositoryAliasMapping(),
                command.repositoryBranchOverrides(),
                command.runModel()
        ));
        List<String> manifestEntries = List.of();
        if (flowModel.isMultirepositoryEnabled()) {
            flowSnapshotPathNormalizer.normalize(flowModel);
        } else {
            flowSnapshotPathNormalizer.normalize(flowModel, flowRepositoryAlias);
        }
        McpRunSnapshot mcpSnapshot = mcpRunSnapshotService == null
                ? null
                : mcpRunSnapshotService.createSnapshot(
                        flowModel,
                        flowVersion.getCodingAgent(),
                        stringifyEnv(command.env())
                );
        Instant createdAt = clockPort.now();
        String flowSnapshotJson = jsonPayloads.toJson(flowModel);
        String manifestJson = jsonPayloads.toJson(manifestEntries);
        String createdBy = identityPort.resolveActorId(user);
        RunEntity run = runStateTxService.createRun(
                runId,
                project.getId(),
                normalizedBranch,
                flowVersion.getCanonicalName(),
                flowSnapshotJson,
                modelResolutionJson,
                launchSource,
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
                environmentJson,
                launchParamsJson,
                manifestJson,
                runWorkspaceRoot.toString(),
                createdBy,
                createdAt,
                gateMode,
                gateMode == RunGateMode.SKIP_ALL_GATES,
                debugMode,
                command.scheduleId(),
                command.scheduledFor()
        );
        if (mcpRunSnapshotService != null && mcpSnapshot != null) {
            String serializedMcpSnapshot = mcpRunSnapshotService.serialize(mcpSnapshot);
            run = runStateTxService.updateMcpSnapshot(runId, serializedMcpSnapshot);
        }
        java.util.concurrent.atomic.AtomicInteger selectionOrder = new java.util.concurrent.atomic.AtomicInteger();
        runRepositoryRepository.saveAll(selectedRepositories.stream()
                .<RunRepositoryEntity>map(projectRepo -> RunRepositoryEntity.builder()
                        .id(UUID.randomUUID())
                        .runId(runId)
                        .projectRepositoryId(projectRepo.getId())
                        .alias(projectRepo.getAlias())
                        .repoUrl(projectRepo.getRepoUrl())
                        .targetBranch(effectiveBranches.get(projectRepo.getAlias()))
                        .workBranch(workBranch)
                        .selectionOrder(selectionOrder.getAndIncrement())
                        .publishStatus(initialPublishStatus)
                        .pushStatus(initialPushStatus)
                        .prStatus(initialPrStatus)
                        .createdAt(createdAt)
                        .updatedAt(createdAt)
                        .build())
                .toList());
        hookDispatchService.registerRunHooks(
                run.getId(),
                command.outboundHooks().stream().map(RunOutboundHookEntry::hookId).toList()
        );
        return run;
    }

    private boolean hasAiNodes(FlowModel flowModel) {
        List<NodeModel> nodes = flowModel.getNodes() == null ? List.of() : flowModel.getNodes();
        return nodes.stream().anyMatch(this::isAiNode);
    }

    private boolean isAiNode(NodeModel node) {
        if (node == null) {
            return false;
        }
        String kind = TextUtil.trimToNull(node.getNodeKind());
        if (kind == null) {
            kind = TextUtil.trimToNull(node.getType());
        }
        return "ai".equalsIgnoreCase(kind);
    }

    private List<RunModelReplacementEntry> allReplacements(RunModelResolution resolution) {
        return resolution.replacements().stream()
                .filter(Objects::nonNull)
                .map(replacement -> new RunModelReplacementEntry(
                        replacement.nodeId(),
                        replacement.configuredModel(),
                        replacement.effectiveModel()
                ))
                .toList();
    }

    private Map<String, String> stringifyEnv(Map<String, Object> env) {
        Map<String, String> result = new LinkedHashMap<>();
        if (env != null) {
            env.forEach((key, value) -> {
                if (key != null) {
                    result.put(key, value == null ? "" : String.valueOf(value));
                }
            });
        }
        return result;
    }

    private String resolveFlowRepositoryAlias(FlowModel flowModel, Set<String> selectedAliases, String requestedAlias) {
        if (flowModel.isMultirepositoryEnabled()) {
            return null;
        }
        if (selectedAliases == null || selectedAliases.isEmpty()) {
            throw new ValidationException("repository_aliases must select at least one repository");
        }
        String normalized = TextUtil.trimToNull(requestedAlias);
        if (normalized == null) {
            if (selectedAliases.size() == 1) {
                return selectedAliases.iterator().next();
            }
            throw new ValidationException("flow_repository_alias is required when single-repository flow selects multiple repositories");
        }
        normalized = RepositoryAlias.requireValid(normalized);
        if (!selectedAliases.contains(normalized)) {
            throw new ValidationException("flow_repository_alias must be one of selected repository aliases");
        }
        return normalized;
    }

    private Map<String, String> resolveEffectiveBranches(
            List<ProjectRepositoryEntity> selectedRepositories,
            CreateRunCommand command
    ) {
        Map<String, ProjectRepositoryEntity> selectedByAlias = selectedRepositories.stream()
                .collect(java.util.stream.Collectors.toMap(ProjectRepositoryEntity::getAlias, repo -> repo));
        Map<String, String> overrides = new HashMap<>();
        for (Map.Entry<String, String> entry : command.repositoryBranchOverrides().entrySet()) {
            String alias = TextUtil.trimToNull(entry.getKey());
            String branch = TextUtil.trimToNull(entry.getValue());
            if (branch == null) {
                continue;
            }
            if (alias == null || !selectedByAlias.containsKey(alias)) {
                throw new ValidationException("repository_branch_overrides contains unselected alias: " + entry.getKey());
            }
            overrides.put(alias, createRunValidator.normalizeBranch(branch));
        }
        Map<String, String> effectiveBranches = new HashMap<>();
        for (ProjectRepositoryEntity repository : selectedRepositories) {
            String defaultBranch = createRunValidator.normalizeBranch(repository.getDefaultBranch());
            effectiveBranches.put(repository.getAlias(), overrides.getOrDefault(repository.getAlias(), defaultBranch));
        }
        return effectiveBranches;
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
        RunEntity run = runStateTxService.cancelRun(runId, identityPort.resolveActorId(user));
        if (run.getStatus() == RunStatus.CANCELLED) {
            acpProcessLifecyclePort.stop(runId, "run cancelled");
        }
        return run;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RunEntity retryRun(UUID runId, User user) {
        RunEntity run = getRunEntity(runId);
        if (run.getStatus() != RunStatus.FAILED) {
            throw new ConflictException("Retry is allowed only for failed runs");
        }
        if (!retryableNodeErrorCodes().contains(TextUtil.normalize(TextUtil.trimToNull(run.getErrorCode())))) {
            throw new ConflictException("Retry is not supported for error code: " + run.getErrorCode());
        }
        String actorId = identityPort.resolveActorId(user);
        NodeExecutionEntity failedExecution = findLatestRetryableFailedExecution(run.getId(), run.getErrorCode())
                .orElseThrow(() -> new ConflictException("No failed node execution found for retry"));
        RevisitWorkspaceService.RevisitWorkspaceResult workspaceResult = revisitWorkspaceService.rollbackFailedExecution(
                run,
                failedExecution.getId()
        );
        if (workspaceResult.preAttemptSha() != null) {
            auditTxService.appendAudit(
                    run.getId(),
                    failedExecution.getId(),
                    null,
                    "workspace_rollback_applied",
                    ActorType.SYSTEM,
                    "runtime",
                    jsonPayloads.mapOf(
                            "target_node_id", failedExecution.getNodeId(),
                            "target_node_kind", failedExecution.getNodeKind(),
                            "pre_attempt_sha", workspaceResult.preAttemptSha(),
                            "checkpoint_ref", workspaceResult.checkpointRef(),
                            "invalidated_execution_ids", workspaceResult.invalidatedExecutionIds(),
                            "invalidated_node_ids", workspaceResult.invalidatedNodeIds()
                    )
            );
        }
        runStateTxService.resetRunForManualAiRetry(
                run.getId(),
                failedExecution.getNodeId(),
                actorId,
                failedExecution.getAttemptNo(),
                failedExecution.getErrorCode()
        );
        return getRunEntity(runId);
    }

    private Set<String> retryableNodeErrorCodes() {
        return runtimeRetryProperties == null ? Set.of() : runtimeRetryProperties.retryableNodeErrorCodeSet();
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void recoverActiveRuns() {
        List<RunEntity> activeRuns = runRepository.findByStatusInOrderByCreatedAtAsc(
                RunStatus.restartRecoveryStatuses()
        );
        for (RunEntity run : activeRuns) {
            if (run.getStatus() == RunStatus.RUNNING) {
                runStateTxService.markRunCrashed(run.getId(), "backend_restart_reconciliation");
            } else if (run.getStatus() == RunStatus.WAITING_PUBLISH) {
                runPublishService.markInterruptedPublishFailed(run.getId());
            }
        }
        cleanupRecordedAcpProcesses();
    }

    private void cleanupRecordedAcpProcesses() {
        List<RunEntity> runs = Optional.ofNullable(runRepository.findByAcpProcessStatusInAndAcpProcessPidIsNotNull(
                List.of(AcpProcessStatus.ACTIVE, AcpProcessStatus.IDLE)
        )).orElse(List.of());
        for (RunEntity run : runs) {
            AcpProcessLifecyclePort.CleanupResult cleanupResult = acpProcessLifecyclePort.cleanupOrphan(
                    run.getId(),
                    run.getAcpProcessPid(),
                    run.getAcpProcessStartedAt(),
                    run.getAcpProcessCommand()
            );
            if (cleanupResult != AcpProcessLifecyclePort.CleanupResult.CLEANED) {
                continue;
            }
            run.setAcpProcessPid(null);
            run.setAcpProcessStatus(run.getStatus().isTerminal()
                    ? AcpProcessStatus.STOPPED
                    : AcpProcessStatus.SUSPENDED);
            runRepository.save(run);
        }
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RunEntity recoverCrashedRun(UUID runId, User user) {
        RunEntity run = getRunEntity(runId);
        if (run.getStatus() != RunStatus.CRASHED) {
            throw new ConflictException("Recovery is allowed only for crashed runs");
        }
        String actorId = identityPort.resolveActorId(user);
        runStateTxService.resetCrashedRunForRecovery(runId, actorId);
        return getRunEntity(runId);
    }

    private String blockingRunMessage(ExecutionRunRepository.BlockingRun run) {
        return "Cannot start run for target branch '" + run.targetBranch()
                + "': blocking run " + run.id()
                + " is in status " + run.status().name().toLowerCase(Locale.ROOT)
                + ". Retry publish or cancel the blocking run, then start a new run.";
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

    private Set<String> collectProvidedEnvVars(Map<String, Object> env) {
        if (env == null || env.isEmpty()) {
            return Set.of();
        }
        TreeSet<String> provided = new TreeSet<>();
        for (String key : env.keySet()) {
            String normalized = TextUtil.trimToNull(key);
            if (normalized != null) {
                provided.add(normalized);
            }
        }
        return provided;
    }

    private Optional<NodeExecutionEntity> findLatestRetryableFailedExecution(UUID runId, String errorCode) {
        List<NodeExecutionEntity> executions = nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId);
        for (int i = executions.size() - 1; i >= 0; i--) {
            NodeExecutionEntity execution = executions.get(i);
            if (execution.getStatus() != NodeExecutionStatus.FAILED) {
                continue;
            }
            if (errorCode != null && !errorCode.equals(execution.getErrorCode())) {
                continue;
            }
            return Optional.of(execution);
        }
        return Optional.empty();
    }
}
