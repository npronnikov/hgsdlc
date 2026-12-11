package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.execution.RunWork;

import ru.hgd.sdlc.domain.execution.RunStartFailure;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import ru.hgd.sdlc.application.execution.CatalogContentResolver;
import ru.hgd.sdlc.application.execution.exception.RunParallelismConflictException;
import ru.hgd.sdlc.application.execution.config.RuntimeRetryProperties;
import ru.hgd.sdlc.application.execution.result.CleanupWorkspaceResult;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunCreationPreparation;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.command.RunOutboundHookEntry;
import ru.hgd.sdlc.application.execution.command.RunModelReplacementEntry;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshotService;
import ru.hgd.sdlc.application.execution.model.RunModelResolution;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.CatalogModels;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.*;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.ScmProviderUsageService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.project.ProjectArchivedException;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.project.RepositoryAlias;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;

@Service
@RequiredArgsConstructor
public class RunLifecycleService implements RunCreationPreparation {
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
    private final AuthorizationService authorizationService;
    private final ru.hgd.sdlc.application.externalgate.service.ExternalGateBindingService externalGateBindingService;
    private final RunRepositorySelectionService runRepositorySelectionService;
    private final MultirepoFlowPathService multirepoFlowPathService;
    private final AcpProcessLifecyclePort acpProcessLifecyclePort;
    private final ScmProviderUsageService scmProviderUsageService;
    private final McpRunSnapshotService mcpRunSnapshotService;
    private final RuntimeRetryProperties runtimeRetryProperties;
    private final RunModelResolutionService runModelResolutionService;
    private final RunWorkspaceCleanupService runWorkspaceCleanupService;
    private final RunUserFilePreparation runUserFilePreparation;
    private final RunUserFileService runUserFileService;
    private final WorkspacePort workspacePort;
    private final RunWorkflowLockService runWorkflowLockService;
    private final DebugWorkerEpochService workerEpochs;
    @org.springframework.beans.factory.annotation.Autowired
    private RuntimeStartupAdmission startupAdmission;
    private final Set<UUID> activeStarts = ConcurrentHashMap.newKeySet();
    private ExecutionAuditEventRepository continuationAudits;
    private RunRepositoryRepository continuationRepositories;
    private DebugContinuationTxService continuationTx;
    private ObjectProvider<OwnedRunStopService> ownedStops;
    private ObjectProvider<OwnedRunAdmission> ownedAdmission;

    @org.springframework.beans.factory.annotation.Autowired
    void setOwnedRunAdmission(ObjectProvider<OwnedRunAdmission> ownedAdmission) {
        this.ownedAdmission = ownedAdmission;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setOwnedRunStopService(ObjectProvider<OwnedRunStopService> ownedStops) {
        this.ownedStops = ownedStops;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setDebugPublishStopGuard(ExecutionAuditEventRepository continuationAudits,
            RunRepositoryRepository continuationRepositories, DebugContinuationTxService continuationTx) {
        this.continuationAudits = continuationAudits;
        this.continuationRepositories = continuationRepositories;
        this.continuationTx = continuationTx;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RunEntity createRun(CreateRunCommand command, User user) {
        try (PreparedRunCreation prepared = prepareRun(command, user)) {
            return prepared.persist();
        }
    }

    /** Prepares files and snapshots without holding the finalization transaction. */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public PreparedRunCreation prepareRun(CreateRunCommand command, User user) {
        return prepareRun(command, user, null);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public PreparedRunCreation prepareBenchmarkRun(CreateRunCommand command, Identity owner) {
        return prepareRun(command, null, java.util.Objects.requireNonNull(owner));
    }

    private PreparedRunCreation prepareRun(CreateRunCommand command, User user, Identity benchmarkOwner) {
        if (startupAdmission != null) startupAdmission.requireReady();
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
            throw new ProjectArchivedException(command.projectId());
        }
        var admission = ownedAdmission == null ? null : ownedAdmission.getIfAvailable();
        if (benchmarkOwner != null && (admission == null || launchSource != RunLaunchSource.BENCHMARK
                || !command.userFiles().isEmpty())) {
            throw new ValidationException("An owned benchmark candidate requires benchmark launch without user files");
        }
        var preflight = admission == null ? null : admission.preflight();
        FlowVersion flowVersion = flowVersionRepository.findFirstByCanonicalName(command.flowCanonicalName())
                .orElseThrow(() -> new NotFoundException("Flow not found: " + command.flowCanonicalName()));
        boolean debugMode = Boolean.TRUE.equals(command.debugMode());
        if (debugMode && command.expectedDraftResourceVersion() != null
                && (flowVersion.getStatus() != FlowStatus.DRAFT
                || flowVersion.getResourceVersion() != command.expectedDraftResourceVersion())) {
            throw new ru.hgd.sdlc.domain.shared.ConflictException("Draft changed before debug launch; refresh launch parameters");
        }
        if (flowVersion.getStatus() != FlowStatus.PUBLISHED) {
            boolean draftLaunchOk = flowVersion.getStatus() == FlowStatus.DRAFT
                    && (debugMode || launchSource == RunLaunchSource.BENCHMARK);
            if (!draftLaunchOk) {
                throw new ValidationException("Flow is not published: " + command.flowCanonicalName());
            }
        }
        if (flowVersion.getLifecycleStatus() != null && flowVersion.getLifecycleStatus() != FlowLifecycleStatus.ACTIVE) {
            throw new ValidationException("Flow is deprecated and cannot be launched: " + command.flowCanonicalName());
        }
        String flowYaml = admission == null
                ? catalogContentResolver.resolveFlowYaml(flowVersion)
                : catalogContentResolver.resolveRuntimeFlowYaml(flowVersion);
        String debugFlowBaselineJson = debugMode
                ? jsonPayloads.toJson(flowYamlParser.parseNormalizedTree(flowYaml))
                : null;
        FlowModel flowModel = flowYamlParser.parse(flowYaml);
        if (flowModel.getNodes() == null || flowModel.getNodes().isEmpty()) {
            throw new ValidationException("Flow has no nodes");
        }
        if (flowModel.getStartNodeId() == null || flowModel.getStartNodeId().isBlank()) {
            throw new ValidationException("Flow start_node_id is required");
        }
        flowModel.setCodingAgent(flowVersion.getCodingAgent());
        String modelResolutionJson = null;
        var modelCatalogConfirmation = command.modelCatalogConfirmation();
        CatalogModels confirmedCatalog = null;
        if (modelCatalogConfirmation != null && (admission == null || runModelResolutionService == null)) {
            throw RunModelException.confirmationStale();
        }
        if (runModelResolutionService != null && (hasAiNodes(flowModel) || modelCatalogConfirmation != null)) {
            boolean interactiveRunConsoleLaunch = (launchSource == RunLaunchSource.RUN_CONSOLE
                    || launchSource == RunLaunchSource.FLOW_DEBUGGER) && user != null;
            RunModelResolution modelResolution = modelCatalogConfirmation == null
                    ? runModelResolutionService.resolve(flowModel, flowVersion.getCodingAgent(), command.runModel(), false)
                    : runModelResolutionService.resolve(flowModel, flowVersion.getCodingAgent(), command.runModel(), false,
                            modelCatalogConfirmation);
            if (interactiveRunConsoleLaunch) {
                modelResolution = runModelResolutionService.confirmReplacements(
                        modelResolution,
                        launchSource == RunLaunchSource.FLOW_DEBUGGER || modelCatalogConfirmation != null
                                ? command.confirmedModelReplacements()
                                : Boolean.TRUE.equals(command.confirmModelReplacements())
                                ? allReplacements(modelResolution)
                                : command.confirmedModelReplacements()
                );
            }
            var catalog = modelResolution.catalog();
            if (catalog != null && preflight != null && (catalog.settingsRevision() != preflight.settingsRevision()
                    || !catalog.executionProfileKey().equals(preflight.profileKey()))) {
                throw RunModelException.confirmationStale();
            }
            if (modelCatalogConfirmation != null) {
                confirmedCatalog = catalog;
            }
            flowModel = modelResolution.resolvedFlow();
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("version", 1);
            metadata.put("selected_model", modelResolution.selectedModel());
            metadata.put("available_models", modelResolution.availableModelIds());
            metadata.put("defaulted_node_ids", modelResolution.defaultedNodeIds());
            metadata.put("replacements", modelResolution.replacements());
            metadata.put("confirmation", modelResolution.confirmation().name().toLowerCase(Locale.ROOT));
            if (catalog != null) {
                metadata.put("catalog", Map.of(
                        "profile_key", catalog.profileKey(),
                        "execution_profile_key", catalog.executionProfileKey(),
                        "profile_revision", catalog.profileRevision(),
                        "catalog_revision", catalog.catalogRevision()));
            }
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
        // Debug keeps its own local work branch for checkpoints, without remote publication.
        RunPublishMode publishMode = debugMode
                ? RunPublishMode.LOCAL
                : createRunValidator.resolvePublishMode(command.publishMode());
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
        if (admission == null && !debugMode && !settingsService.isAllowParallelRuns()) {
            Optional<ExecutionRunRepository.BlockingRun> blockingRun = runRepository.findLatestActiveNonBenchmarkNonDebugRunByProjectBranchAndStatuses(
                    project.getId(), normalizedBranch, RunStatus.parallelBlockingStatuses(launchSource)
            );
            if (blockingRun.isPresent()) {
                throw new RunParallelismConflictException(blockingRunMessage(blockingRun.get()));
            }
        }

        // REQ-02: адаптеры external_gate валидируются ДО createRun — EXTERNAL_ADAPTER_MISSING
        // роняет запрос запуска до подготовки workspace. В createRun выбор повторяется
        // под блокировкой адаптера в той же транзакции, что и запись Run.
        externalGateBindingService.validateBindingPossible(
                project.getId(), flowModel, command.externalGateBindings());

        UUID runId = UUID.randomUUID();
        AiSessionMode aiSessionMode = createRunValidator.resolveAiSessionMode(command.aiSessionMode());
        String runSessionId = null;
        RunGateMode gateMode = createRunValidator.resolveGateMode(command.gateMode());
        String workBranch = createRunValidator.resolveWorkBranch(runId, command.workBranch(), normalizedBranch, debugMode);
        // Мультирепо PR-группа опирается на детерминированные ветки run/<runId>: кастомный
        // work_branch на двух ранах дал бы общую head-ветку, и createOrFind «усыновил» бы
        // чужой PR при retry
        if (publishMode == RunPublishMode.PR
                && selectedRepositories.size() > 1
                && TextUtil.trimToNull(command.workBranch()) != null) {
            throw new ValidationException("work_branch cannot be customized for multi-repository PR runs");
        }
        RunPublishStatus initialPublishStatus = RunPublishStatus.PENDING;
        RunPublishStatus initialPushStatus = switch (publishMode) {
            case PR, BRANCH, DIRECT_PUSH -> RunPublishStatus.PENDING;
            case LOCAL -> RunPublishStatus.SKIPPED;
        };
        RunPublishStatus initialPrStatus = publishMode == RunPublishMode.PR
                ? RunPublishStatus.PENDING
                : RunPublishStatus.SKIPPED;

        String environmentJson = jsonPayloads.toJson(command.env() == null ? Map.of() : command.env());
        String createdBy = identityPort.resolveActorId(user);
        externalGateBindingService.validateParameters(RunEntity.builder()
                        .id(runId).projectId(project.getId()).flowCanonicalName(flowVersion.getCanonicalName())
                        .targetBranch(normalizedBranch).workBranch(workBranch)
                        .featureRequest(command.featureRequest().trim()).createdBy(createdBy)
                        .environmentJson(environmentJson).build(),
                flowModel, command.externalGateBindings(), selectedRepositories.stream()
                        .map(repository -> Map.of("repo_url", repository.getRepoUrl(), "work_branch", workBranch))
                        .toList());

        var runWorkspaceRoot = admission == null
                ? runWorkspacePaths.resolveRunWorkspaceRoot(settingsService.getWorkspaceRoot(), runId)
                : null;
        Supplier<Consumer<RunEntity>> lockWorkerCandidates = null;
        if (admission != null) {
            var insert = benchmarkOwner == null
                    ? admission.prepareInsert(preflight, runUserFilePreparation.prepareUserFiles(command.userFiles()))
                    : admission.prepareBenchmarkInsert(preflight, benchmarkOwner);
            lockWorkerCandidates = withCatalogConfirmation(insert, confirmedCatalog);
        }
        List<RunUserFileService.StoredUserFile> storedUserFiles = List.of();
        McpRunSnapshot mcpSnapshot;
        Instant createdAt;
        try {
            if (admission == null) {
                var preparedFiles = runUserFilePreparation.prepareUserFiles(command.userFiles());
                storedUserFiles = runUserFileService.materializeUserFiles(runWorkspaceRoot, preparedFiles);
                workspaceFs.createDirectories(runWorkspaceRoot);
            }

            String launchParamsJson = jsonPayloads.toJson(new RunLaunchSnapshot(
                    command.featureRequest().trim(),
                    aiSessionMode.apiValue(),
                    publishMode.apiValue(),
                    gateMode.name().toLowerCase(Locale.ROOT),
                    debugMode,
                    command.env() == null ? Map.of() : command.env(),
                    command.outboundHooks().stream().map(RunOutboundHookEntry::hookId).toList(),
                    command.repositoryAliases(),
                    flowRepositoryAlias,
                    command.repositoryAliasMapping(),
                    command.repositoryBranchOverrides(),
                    command.runModel(),
                    HumanApprovalContract.VERSION,
                    command.externalGateBindings()
            ));
            List<String> manifestEntries = storedUserFiles.stream()
                    .flatMap(file -> file.entries().stream())
                    .toList();
            if (flowModel.isMultirepositoryEnabled()) {
                flowSnapshotPathNormalizer.normalize(flowModel);
            } else {
                flowSnapshotPathNormalizer.normalize(flowModel, flowRepositoryAlias);
            }
            mcpSnapshot = mcpRunSnapshotService == null
                    ? null
                    : mcpRunSnapshotService.createSnapshot(
                            command.projectId(),
                            flowModel,
                            flowVersion.getCodingAgent(),
                            stringifyEnv(command.env())
                    );
            applyResolvedMcpRefs(flowModel, mcpSnapshot);
            if (admission != null && mcpSnapshot != null) {
                validateAdjacentAiMcpConfiguration(flowModel, mcpSnapshot);
            }
            // M1 (tx audit): сериализация снапшота и построение repo-биндингов — до TX;
            // канонический createRun коммитит run + биндинги + снапшот + аудит одной транзакцией.
            // All-or-nothing: сбой сериализации здесь абортирует создание рана целиком (с
            // удалением воркспейса в catch) — ран с null-снапшотом больше не создаётся;
            // это сознательная семантика M1, единая с сбоем сериализации flowSnapshotJson.
            String mcpSnapshotJson = mcpRunSnapshotService == null || mcpSnapshot == null
                    ? null
                    : mcpRunSnapshotService.serialize(mcpSnapshot);
            createdAt = clockPort.now();
            String flowSnapshotJson = jsonPayloads.toJson(flowModel);
            String manifestJson = jsonPayloads.toJson(manifestEntries);
            java.util.concurrent.atomic.AtomicInteger selectionOrder = new java.util.concurrent.atomic.AtomicInteger();
            List<RunRepositoryEntity> runRepositories = selectedRepositories.stream()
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
                    .toList();
            FlowModel preparedFlow = flowModel;
            String preparedModelResolution = modelResolutionJson;
            List<RunUserFileService.StoredUserFile> preparedUserFiles = storedUserFiles;
            return new PreparedRunCreation(runId, insertOwnedRun -> {
                RunEntity run = runStateTxService.createRun(
                        runId,
                        project.getId(),
                        normalizedBranch,
                        flowVersion.getCanonicalName(),
                        flowSnapshotJson,
                        preparedModelResolution,
                        launchSource,
                        aiSessionMode,
                        runSessionId,
                        publishMode,
                        workBranch,
                        initialPublishStatus,
                        initialPushStatus,
                        initialPrStatus,
                        preparedFlow.getStartNodeId(),
                        command.featureRequest().trim(),
                        environmentJson,
                        launchParamsJson,
                        manifestJson,
                        runWorkspaceRoot == null ? null : runWorkspaceRoot.toString(),
                        createdBy,
                        createdAt,
                        gateMode,
                        debugMode,
                        command.scheduleId(),
                        command.scheduledFor(),
                        runRepositories,
                        mcpSnapshotJson,
                        preparedFlow,
                        command.externalGateBindings(),
                        debugFlowBaselineJson,
                        insertOwnedRun
                );
                if (!preparedUserFiles.isEmpty()) {
                    // Optional audit runs only after the transaction that owns creation commits.
                    Runnable audit = () -> auditUserFiles(runId, createdBy, preparedUserFiles);
                    if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
                        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                                new org.springframework.transaction.support.TransactionSynchronization() {
                                    @Override
                                    public void afterCommit() { audit.run(); }
                                });
                    } else {
                        audit.run();
                    }
                }
                return run;
            }, () -> {
                if (admission != null) {
                    return;
                }
                // A commit/afterCommit failure may have left a durable Run. Never remove its files.
                try {
                    if (runStateTxService.isRunAbsentAfterCreation(project.getId(), runId)) {
                        bestEffortDeleteRunWorkspace(runWorkspaceRoot);
                    }
                } catch (RuntimeException ex) {
                    log.warn("Cannot establish creation outcome for run_id={}; keeping workspace", runId, ex);
                }
            }, lockWorkerCandidates);
        } catch (RuntimeException e) {
            if (admission == null) {
                bestEffortDeleteRunWorkspace(runWorkspaceRoot);
            }
            throw e;
        }
    }

    private void auditUserFiles(UUID runId, String createdBy, List<RunUserFileService.StoredUserFile> files) {
        try {
            auditTxService.appendAudit(runId, null, null, "user_files_attached", ActorType.HUMAN, createdBy,
                    files.stream().map(file -> jsonPayloads.mapOf("name", file.name(),
                            "size_bytes", file.sizeBytes(), "sha256", file.sha256())).toList());
        } catch (RuntimeException ex) {
            log.warn("user_files_attached audit failed for run_id={}", runId, ex);
        }
    }

    private boolean hasAiNodes(FlowModel flowModel) {
        List<NodeModel> nodes = flowModel.getNodes() == null ? List.of() : flowModel.getNodes();
        return nodes.stream().anyMatch(this::isAiNode);
    }

    private void applyResolvedMcpRefs(FlowModel flowModel, McpRunSnapshot snapshot) {
        if (snapshot == null || flowModel.getNodes() == null) {
            return;
        }
        for (NodeModel node : flowModel.getNodes()) {
            McpRunSnapshot.NodeBinding binding = snapshot.nodeBindings().get(node.getId());
            if (binding != null) {
                node.setMcpRefs(binding.resolvedRefs());
            }
        }
    }

    private void validateAdjacentAiMcpConfiguration(FlowModel flow, McpRunSnapshot snapshot) {
        if (flow.getNodes() == null) {
            return;
        }
        Map<String, NodeModel> aiNodes = new LinkedHashMap<>();
        flow.getNodes().stream().filter(this::isAiNode).forEach(node -> aiNodes.put(node.getId(), node));

        // The agent command is Run-scoped. Per-node MCP bindings determine the process arguments
        // and environment overrides, including the precedence of repeated environment variable names.
        for (NodeModel node : aiNodes.values()) {
            var current = snapshot.nodeBindings().get(node.getId());
            if (current == null) {
                continue;
            }
            for (var handler : node.getHandlers().values()) {
                var next = aiNodes.get(handler.getTransition());
                var nextBinding = next == null ? null : snapshot.nodeBindings().get(next.getId());
                if (nextBinding != null && !current.resolvedRefs().equals(nextBinding.resolvedRefs())) {
                    throw new ValidationException("Adjacent AI nodes '" + node.getId() + "' and '" + next.getId()
                            + "' require incompatible MCP process configurations");
                }
            }
        }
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

    private Supplier<Consumer<RunEntity>> withCatalogConfirmation(Supplier<Consumer<RunEntity>> placement,
            CatalogModels catalog) {
        if (catalog == null) {
            return placement;
        }
        return () -> {
            runModelResolutionService.lockConfirmedCatalogSettings(catalog);
            var insert = placement.get();
            runModelResolutionService.lockConfirmedCatalogSnapshot(catalog);
            return insert;
        };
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
        if (runWorkflowLockService.withLock(runId, () -> prepareStartLocked(getRunEntity(runId)))) {
            executePreparedRun(runId);
        }
    }

    private boolean prepareStartLocked(RunEntity run) {
        if (startupAdmission != null) startupAdmission.requireReady();
        UUID runId = run.getId();
        if (activeStarts.contains(runId)) {
            return false;
        }
        if (run.getStatus() != RunStatus.CREATED && run.getStatus() != RunStatus.RUNNING) return false;
        try {
            if (run.getStatus() == RunStatus.CREATED) {
                run = runStateTxService.markRunStarted(runId, clockPort.now());
            }
            if (run.getStatus() != RunStatus.RUNNING) return false;
            cleanupWorkspacesIfLowDisk();
            runWorkspaceBootstrap.ensureWorkspacePrepared(run);
            runWorkspaceBootstrap.requireWorkspaceReady(run);
        } catch (RuntimeException ex) {
            recordStartFailureLocked(runId, RunStartFailure.WORKSPACE_UNUSABLE, ex);
            throw ex;
        }
        // Reserve the worker before releasing the lock so cancellation and debug
        // continuation cannot observe a quiescent run before the tick starts.
        workerEpochs.register(runId);
        activeStarts.add(runId);
        return true;
    }

    // best-effort: уборка не должна валить старт рана
    private void cleanupWorkspacesIfLowDisk() {
        try {
            CleanupWorkspaceResult result = runWorkspaceCleanupService.cleanupWorkspacesIfLowDisk("prelaunch");
            if (result != null && !result.skipped()) {
                log.info("prelaunch_workspace_cleanup runs={} bytes_freed={}", result.deletedRunCount(), result.bytesFreed());
            }
        } catch (RuntimeException ex) {
            log.warn("prelaunch_workspace_cleanup_failed", ex);
        }
    }

    // best-effort: очистка не должна маскировать исходную ошибку создания рана
    private void bestEffortDeleteRunWorkspace(Path runWorkspaceRoot) {
        if (!workspaceFs.exists(runWorkspaceRoot)) {
            return;
        }
        try {
            for (Path descendant : workspacePort.listDescendantsReverse(runWorkspaceRoot)) {
                workspacePort.deleteIfExists(descendant);
            }
            workspacePort.deleteIfExists(runWorkspaceRoot);
        } catch (IOException | RuntimeException ex) {
            log.warn("run workspace cleanup after failed create failed: {}", runWorkspaceRoot, ex);
        }
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RunEntity resumeRun(UUID runId) {
        // per-run лок сериализует resume с зачисткой воркспейса и гейт-решениями
        if (runWorkflowLockService.withLock(runId, () -> prepareResumeLocked(runId))) {
            executePreparedRun(runId);
        }
        return getRunEntity(runId);
    }

    private boolean prepareResumeLocked(UUID runId) {
        RunEntity run = getRunEntity(runId);
        requireResumableRun(run);
        if (run.getStatus() == RunStatus.CREATED || run.getStatus() == RunStatus.RUNNING) {
            return workerEpochs.isQuiescent(runId) && prepareStartLocked(run);
        }
        if (run.getStatus() == RunStatus.WAITING_PUBLISH) {
            runPublishService.dispatchPublish(runId);
        }
        return false;
    }

    @Transactional(readOnly = true)
    public void validateOwnedResume(RunWork work, User user) {
        var run = authorizationService.requireRunOperate(work.runId(), user);
        if (run.getResourceVersion() != work.resourceVersion()) {
            throw new ConflictException("Run changed before resume");
        }
        requireResumableRun(run);
    }

    private void requireResumableRun(RunEntity run) {
        requireRecoverableStart(run);
        if (run.isBenchmarkProtected() && run.getLaunchSource() != RunLaunchSource.BENCHMARK) {
            throw new ConflictException("Protected benchmark source Run cannot be resumed");
        }
        if (run.getClearedAt() != null) {
            throw new ConflictException("Run workspace was cleaned: run continuation is unavailable, restart the whole flow instead");
        }
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RunEntity cancelRun(UUID runId, User user) {
        var ownedStop = ownedStops == null ? null : ownedStops.getIfAvailable();
        if (ownedStop != null) {
            return ownedStop.requestStop(runId, user, this::requireDebugPublishNotStarted);
        }
        return runWorkflowLockService.withLock(runId, () -> cancelRunLocked(runId, user));
    }

    private RunEntity cancelRunLocked(UUID runId, User user) {
        RunEntity beforeStop = getRunEntity(runId);
        if (beforeStop.isDebugMode() && continuationTx != null) {
            continuationTx.requireNoPendingIntent(runId);
        }
        requireDebugPublishNotStarted(beforeStop);
        RunEntity run = runStateTxService.cancelRun(runId, identityPort.resolveActorId(user));
        if (run.getStatus() == RunStatus.CANCELLED) {
            acpProcessLifecyclePort.stop(runId, "run cancelled");
        }
        return run;
    }

    private void requireDebugPublishNotStarted(RunEntity beforeStop) {
        UUID runId = beforeStop.getId();
        if (beforeStop.isDebugMode() && continuationAudits != null && continuationRepositories != null) {
            boolean started = continuationAudits.existsByRunIdAndEventType(runId, "publish_started")
                    || continuationAudits.existsByRunIdAndEventType(runId, "publish_target_push_started")
                    || beforeStop.getPublishStatus() == RunPublishStatus.RUNNING
                    || continuationRepositories.findByRunIdOrderBySelectionOrderAscAliasAsc(runId).stream()
                            .anyMatch(repository -> repository.getPushStatus() != RunPublishStatus.PENDING
                                    && repository.getPushStatus() != RunPublishStatus.SKIPPED);
            if (started) throw new ConflictException("PUBLISH_ALREADY_STARTED");
        }
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RunEntity retryRun(UUID runId, User user) {
        // per-run лок сериализует ретрай с зачисткой воркспейса и гейт-решениями
        return runWorkflowLockService.withLock(runId, () -> retryRunLocked(runId, user, null));
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RunEntity retryOwnedRun(RunWork work, User user) {
        return runWorkflowLockService.withLock(work.runId(), () -> retryRunLocked(work.runId(), user, work));
    }

    private RunEntity retryRunLocked(UUID runId, User user, RunWork work) {
        RunEntity run = getRunEntity(runId);
        requireRecoverableStart(run);
        if (run.isBenchmarkProtected()) {
            throw new ConflictException("Protected benchmark Run cannot be retried");
        }
        if (run.isDebugMode()) {
            throw new ConflictException("DEBUG_CONTINUATION_REQUIRED");
        }
        if (run.getStatus() != RunStatus.FAILED) {
            throw new ConflictException("Retry is allowed only for failed runs");
        }
        if (run.getClearedAt() != null) {
            throw new ConflictException("Run workspace was cleaned: node retry is unavailable, restart the whole flow instead");
        }
        if (!retryableNodeErrorCodes().contains(TextUtil.normalize(TextUtil.trimToNull(run.getErrorCode())))) {
            throw new ConflictException("Retry is not supported for error code: " + run.getErrorCode());
        }
        externalGateBindingService.validateRunAdaptersAvailable(runId);
        String actorId = identityPort.resolveActorId(user);
        NodeExecutionEntity failedExecution = findLatestRetryableFailedExecution(run, run.getErrorCode())
                .orElseThrow(() -> new ConflictException("No failed node execution found for retry"));
        RunWork reservation = null;
        if (work == null) {
            runStateTxService.reserveRunForManualAiRetry(runId);
        } else {
            reservation = runStateTxService.reserveOwnedManualRetry(work);
        }
        try {
            RevisitWorkspaceService.RevisitWorkspaceResult workspaceResult = revisitWorkspaceService.rollbackFailedExecution(
                    run, failedExecution.getId());
            if (workspaceResult.preAttemptSha() != null) {
                auditTxService.appendAudit(
                        run.getId(), failedExecution.getId(), null, "workspace_rollback_applied",
                        ActorType.SYSTEM, "runtime",
                        jsonPayloads.mapOf(
                                "target_node_id", failedExecution.getNodeId(),
                                "target_node_kind", failedExecution.getNodeKind(),
                                "pre_attempt_sha", workspaceResult.preAttemptSha(),
                                "checkpoint_ref", workspaceResult.checkpointRef(),
                                "invalidated_execution_ids", workspaceResult.invalidatedExecutionIds(),
                                "invalidated_node_ids", workspaceResult.invalidatedNodeIds())
                );
            }
            if (reservation != null) {
                runStateTxService.queueOwnedManualRetry(reservation, failedExecution.getNodeId(), actorId,
                        failedExecution.getAttemptNo(), failedExecution.getErrorCode(), failedExecution.getId());
            } else if (run.usesPerAttemptCheckpoints()) {
                runStateTxService.resetRunForManualAiRetry(
                        run.getId(), failedExecution.getNodeId(), actorId,
                        failedExecution.getAttemptNo(), failedExecution.getErrorCode(), failedExecution.getId());
            } else {
                runStateTxService.resetRunForManualAiRetry(
                        run.getId(), failedExecution.getNodeId(), actorId,
                        failedExecution.getAttemptNo(), failedExecution.getErrorCode());
            }
        } catch (RuntimeException ex) {
            try {
                if (reservation == null) {
                    runStateTxService.releaseRunRetryReservation(runId);
                } else {
                    runStateTxService.releaseOwnedRetryReservation(reservation);
                }
            } catch (RuntimeException releaseEx) {
                log.warn("retry reservation cleanup failed for run_id={}", runId, releaseEx);
            }
            throw ex;
        }
        return getRunEntity(runId);
    }

    private Set<String> retryableNodeErrorCodes() {
        return runtimeRetryProperties == null ? Set.of() : runtimeRetryProperties.retryableNodeErrorCodeSet();
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void recoverActiveRuns() {
        runStateTxService.clearStaleRetryReservations();
        List<RunEntity> activeRuns = runRepository.findByStatusInOrderByCreatedAtAsc(
                RunStatus.restartRecoveryStatuses()
        );
        for (RunEntity run : activeRuns) {
            runWorkflowLockService.withLock(run.getId(), () -> {
                if (!workerEpochs.isQuiescent(run.getId())) return;
                if (run.getStatus() == RunStatus.CREATED || run.getStatus() == RunStatus.RUNNING) {
                    if (run.getStatus() == RunStatus.RUNNING && continuationTx != null
                            && continuationTx.reopenUnstartedDispatch(run.getId())) return;
                    boolean unstarted = nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(run.getId()).isEmpty();
                    if (unstarted && run.getLaunchSource() == RunLaunchSource.BENCHMARK) {
                        runStateTxService.reopenUnstartedBenchmark(run.getId());
                    } else if (unstarted) {
                        runStateTxService.markRunStartCrashed(run.getId(),
                                RunStartFailure.INTERRUPTED,
                                "Backend stopped before the first node started; create a new Run");
                    } else if (run.getStatus() == RunStatus.RUNNING) {
                        runStateTxService.markRunCrashed(run.getId(), "backend_restart_reconciliation");
                    }
                } else if (run.getStatus() == RunStatus.WAITING_PUBLISH) {
                    runPublishService.markInterruptedPublishFailed(run.getId());
                }
            });
        }
        cleanupRecordedAcpProcesses();
    }

    private void cleanupRecordedAcpProcesses() {
        List<RunEntity> runs = Optional.ofNullable(runRepository.findByAcpProcessStatusInAndAcpProcessPidIsNotNull(
                List.of(AcpProcessStatus.ACTIVE, AcpProcessStatus.IDLE)
        )).orElse(List.of());
        for (RunEntity run : runs) {
            // Recovery runs in an ApplicationRunner without a catch: one poisoned row must
            // never abort application startup, so each orphan is isolated (audit defect H2).
            try {
                AcpProcessLifecyclePort.CleanupResult cleanupResult = acpProcessLifecyclePort.cleanupOrphan(
                        run.getId(),
                        run.getAcpProcessPid(),
                        run.getAcpProcessStartedAt(),
                        run.getAcpProcessCommand(),
                        run.getStatus().isTerminal() ? AcpProcessStatus.STOPPED : AcpProcessStatus.SUSPENDED
                );
                if (cleanupResult != AcpProcessLifecyclePort.CleanupResult.CLEANED) {
                    log.info("acp_orphan_cleanup_skipped runId={} result={}", run.getId(), cleanupResult);
                }
            } catch (RuntimeException ex) {
                log.warn("acp_orphan_cleanup_failed runId={} error={}", run.getId(), ex.getMessage());
            }
        }
        // The port persists pid=null + the requested status on a FRESH read of the row.
        // Deliberately no save of the caller's snapshot here: it is stale against @Version
        // the moment the port commits, and saving it deterministically threw
        // OptimisticLockingFailureException — crashing startup after every hard restart
        // that left a live acp_process_pid behind (transaction audit, defect H2).
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RunEntity recoverCrashedRun(UUID runId, User user) {
        // per-run лок сериализует recovery с зачисткой воркспейса
        return runWorkflowLockService.withLock(runId, () -> recoverCrashedRunLocked(runId, user));
    }

    private RunEntity recoverCrashedRunLocked(UUID runId, User user) {
        RunEntity run = getRunEntity(runId);
        requireRecoverableStart(run);
        if (run.isDebugMode()) {
            throw new ConflictException("DEBUG_CONTINUATION_REQUIRED");
        }
        if (run.getStatus() != RunStatus.CRASHED) {
            throw new ConflictException("Recovery is allowed only for crashed runs");
        }
        if (run.getClearedAt() != null) {
            throw new ConflictException("Run workspace was cleaned: run continuation is unavailable, restart the whole flow instead");
        }
        externalGateBindingService.validateRunAdaptersAvailable(runId);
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

    private void executePreparedRun(UUID runId) {
        long epoch = workerEpochs.currentEpoch(runId);
        try {
            runStepService.processRunStep(runId);
        } catch (RuntimeException ex) {
            log.error("runtime tick failed after commit for run_id={}", runId, ex);
            runWorkflowLockService.withLock(runId, () -> {
                if (workerEpochs.isCurrent(runId, epoch)) {
                    recordStartFailureLocked(runId, RunStartFailure.WORKSPACE_UNUSABLE, ex);
                }
            });
            throw ex;
        } finally {
            activeStarts.remove(runId);
            workerEpochs.complete(runId);
        }
    }

    public void recordRejectedStart(UUID runId, RuntimeException failure) {
        runWorkflowLockService.withLock(runId, () -> {
            if (workerEpochs.isQuiescent(runId) && !activeStarts.contains(runId)
                    && getRunEntity(runId).getStatus() == RunStatus.CREATED) {
                recordStartFailureLocked(runId, RunStartFailure.REJECTED, failure);
            }
        });
    }

    private void recordStartFailureLocked(UUID runId, String code, RuntimeException failure) {
        try {
            String message = TextUtil.trimToNull(failure.getMessage());
            runStateTxService.markRunStartCrashed(runId, code,
                    TextUtil.truncate(message == null ? failure.getClass().getSimpleName() : message, 2000));
        } catch (RuntimeException persistenceFailure) {
            failure.addSuppressed(persistenceFailure);
            log.error("run_start_failure_not_recorded run_id={}", runId, persistenceFailure);
        }
    }

    private void requireRecoverableStart(RunEntity run) {
        if (RunStartFailure.isNonRecoverable(run.getErrorCode())) {
            throw new ConflictException("Run start failed; create a new Run instead of continuing it");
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

    private Optional<NodeExecutionEntity> findLatestRetryableFailedExecution(RunEntity run, String errorCode) {
        List<NodeExecutionEntity> executions = nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(run.getId());
        NodeExecutionEntity terminalFallback = null;
        for (int i = executions.size() - 1; i >= 0; i--) {
            NodeExecutionEntity execution = executions.get(i);
            if (execution.getStatus() != NodeExecutionStatus.FAILED) {
                continue;
            }
            if (run.usesPerAttemptCheckpoints() && !Boolean.TRUE.equals(execution.getCurrentLine())) {
                continue;
            }
            if (errorCode != null && !errorCode.equals(execution.getErrorCode())) {
                continue;
            }
            if (run.usesPerAttemptCheckpoints()) {
                if (terminalFallback == null) {
                    terminalFallback = execution;
                }
                if (!java.util.Objects.equals(run.getCurrentNodeId(), execution.getNodeId())) {
                    continue;
                }
            }
            return Optional.of(execution);
        }
        if (run.usesPerAttemptCheckpoints() && isCurrentNodeTerminal(run)) {
            return Optional.ofNullable(terminalFallback);
        }
        return Optional.empty();
    }

    private boolean isCurrentNodeTerminal(RunEntity run) {
        Object nodesValue = jsonPayloads.parseMap(run.getFlowSnapshotJson()).get("nodes");
        if (!(nodesValue instanceof List<?> nodes)) {
            return false;
        }
        for (Object nodeValue : nodes) {
            if (!(nodeValue instanceof java.util.Map<?, ?> node)
                    || !java.util.Objects.equals(run.getCurrentNodeId(), node.get("id"))) {
                continue;
            }
            Object kind = node.get("node_kind");
            if (kind == null) kind = node.get("type");
            return NodeKind.TERMINAL.equals(TextUtil.normalize(kind == null ? null : kind.toString()));
        }
        return false;
    }
}
