package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.RunCreationTxService;
import ru.hgd.sdlc.application.execution.CatalogExecutionSnapshots;
import ru.hgd.sdlc.application.execution.StoredCatalogContent;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.command.RunModelReplacementEntry;
import ru.hgd.sdlc.application.execution.command.RunOutboundHookEntry;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.exception.RunParallelismConflictException;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshotService;
import ru.hgd.sdlc.application.execution.model.RunModelResolution;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.LegacyRunPreparation;
import ru.hgd.sdlc.application.execution.port.out.LegacyRunPreparation.StoredUserFile;
import ru.hgd.sdlc.application.execution.port.out.RunCreationPreparation;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.CatalogModels;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.CreateRunValidator;
import ru.hgd.sdlc.application.execution.support.FlowSnapshotPathNormalizer;
import ru.hgd.sdlc.application.execution.support.HumanApprovalContract;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.MultirepoFlowPathService;
import ru.hgd.sdlc.application.execution.support.RunLaunchSnapshot;
import ru.hgd.sdlc.application.execution.support.RunRepositorySelectionService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateBindingService;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.ScmProviderUsageService;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.ProjectArchivedException;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.project.RepositoryAlias;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

@RequiredArgsConstructor
public class RunCreationPreparationService implements RunCreationPreparation {
    private static final Logger log = LoggerFactory.getLogger(RunCreationPreparationService.class);

    private final ExecutionRunRepository runRepository;
    private final WorkflowRepository flowVersionRepository;
    private final RunCreationTxService runCreationTxService;
    private final AuditTxService auditTxService;
    private final FlowYamlParser flowYamlParser;
    private final ClockPort clockPort;
    private final IdentityPort identityPort;
    private final JsonPayloads jsonPayloads;
    private final FlowSnapshotPathNormalizer flowSnapshotPathNormalizer;
    private final CreateRunValidator createRunValidator;
    private final ProjectRepository projectRepository;
    private final AiInstructionEnvVarScanner aiInstructionEnvVarScanner;
    private final AuthorizationService authorizationService;
    private final ExternalGateBindingService externalGateBindingService;
    private final RunRepositorySelectionService runRepositorySelectionService;
    private final MultirepoFlowPathService multirepoFlowPathService;
    private final ScmProviderUsageService scmProviderUsageService;
    private final McpRunSnapshotService mcpRunSnapshotService;
    private final RunModelResolutionService runModelResolutionService;
    private final RunUserFilePreparation runUserFilePreparation;
    private final ObjectProvider<LegacyRunPreparation> legacyPreparation;
    private final RuntimeStartupAdmission startupAdmission;
    private final ObjectProvider<OwnedRunAdmission> ownedAdmission;

    /** Prepares files and snapshots without holding the finalization transaction. */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public PreparedRunCreation prepareRun(CreateRunCommand command, User user) {
        return prepareRun(command, user, null, null);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public PreparedRunCreation prepareBenchmarkRun(CreateRunCommand command, Identity owner) {
        return prepareRun(command, null, Objects.requireNonNull(owner), null);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public PreparedRunCreation prepareBenchmarkRun(CreateRunCommand command, Identity owner,
            CatalogExecutionSnapshots.Snapshot benchmarkSnapshot) {
        return prepareRun(command, null, Objects.requireNonNull(owner), benchmarkSnapshot);
    }

    private PreparedRunCreation prepareRun(CreateRunCommand command, User user, Identity benchmarkOwner,
            CatalogExecutionSnapshots.Snapshot benchmarkSnapshot) {
        startupAdmission.requireReady();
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
        var admission = ownedAdmission.getIfAvailable();
        if (benchmarkOwner != null && (admission == null || launchSource != RunLaunchSource.BENCHMARK
                || !command.userFiles().isEmpty())) {
            throw new ValidationException("An owned benchmark candidate requires benchmark launch without user files");
        }
        var preflight = admission == null ? null : admission.preflight();
        var legacy = admission == null ? legacyPreparation.getIfAvailable() : null;
        if (admission == null && legacy == null) {
            throw new RunWorkerUnavailableException("Run worker admission is unavailable");
        }
        FlowVersion flowVersion = benchmarkSnapshot != null ? benchmarkSnapshot.benchmarkFlow()
                : flowVersionRepository.findFirstByCanonicalName(command.flowCanonicalName())
                        .orElseThrow(() -> new NotFoundException("Flow not found: " + command.flowCanonicalName()));
        if (flowVersion == null || benchmarkSnapshot != null && !command.flowCanonicalName().equals(flowVersion.getCanonicalName())) {
            throw new ValidationException("Stored Benchmark Flow is invalid: " + command.flowCanonicalName());
        }
        boolean debugMode = Boolean.TRUE.equals(command.debugMode());
        if (debugMode && command.expectedDraftResourceVersion() != null
                && (flowVersion.getStatus() != FlowStatus.DRAFT
                || flowVersion.getResourceVersion() != command.expectedDraftResourceVersion())) {
            throw new ConflictException("Draft changed before debug launch; refresh launch parameters");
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
        String flowYaml = legacy != null
                ? legacy.resolveFlowYaml(flowVersion)
                : StoredCatalogContent.resolveFlowYaml(flowVersion);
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
        if (legacy != null && !debugMode && !legacy.allowsParallelRuns()) {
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

        var runWorkspaceRoot = legacy == null ? null : legacy.resolveWorkspaceRoot(runId);
        Supplier<Consumer<RunEntity>> lockWorkerCandidates = null;
        if (admission != null) {
            var insert = benchmarkOwner == null
                    ? admission.prepareInsert(preflight, runUserFilePreparation.prepareUserFiles(command.userFiles()))
                    : admission.prepareBenchmarkInsert(preflight, benchmarkOwner);
            lockWorkerCandidates = withCatalogConfirmation(insert, confirmedCatalog);
        }
        List<StoredUserFile> storedUserFiles = List.of();
        McpRunSnapshot mcpSnapshot;
        Instant createdAt;
        try {
            if (legacy != null) {
                var preparedFiles = runUserFilePreparation.prepareUserFiles(command.userFiles());
                storedUserFiles = legacy.materializeUserFiles(runWorkspaceRoot, preparedFiles);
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
            List<StoredUserFile> preparedUserFiles = storedUserFiles;
            return new PreparedRunCreation(runId, insertOwnedRun -> {
                RunEntity run = runCreationTxService.createRun(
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
                        insertOwnedRun,
                        flowVersion,
                        benchmarkSnapshot
                );
                if (!preparedUserFiles.isEmpty()) {
                    // Optional audit runs only after the transaction that owns creation commits.
                    Runnable audit = () -> auditUserFiles(runId, createdBy, preparedUserFiles);
                    if (TransactionSynchronizationManager.isSynchronizationActive()) {
                        TransactionSynchronizationManager.registerSynchronization(
                                new TransactionSynchronization() {
                                    @Override
                                    public void afterCommit() { audit.run(); }
                                });
                    } else {
                        audit.run();
                    }
                }
                return run;
            }, () -> {
                if (legacy == null) {
                    return;
                }
                // A commit/afterCommit failure may have left a durable Run. Never remove its files.
                try {
                    if (runCreationTxService.isRunAbsentAfterCreation(project.getId(), runId)) {
                        legacy.deleteAfterFailedCreation(runWorkspaceRoot);
                    }
                } catch (RuntimeException ex) {
                    log.warn("Cannot establish creation outcome for run_id={}; keeping workspace", runId, ex);
                }
            }, lockWorkerCandidates);
        } catch (RuntimeException e) {
            if (legacy != null) {
                legacy.deleteAfterFailedCreation(runWorkspaceRoot);
            }
            throw e;
        }
    }

    private void auditUserFiles(UUID runId, String createdBy, List<StoredUserFile> files) {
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

    private String blockingRunMessage(ExecutionRunRepository.BlockingRun run) {
        return "Cannot start run for target branch '" + run.targetBranch()
                + "': blocking run " + run.id()
                + " is in status " + run.status().name().toLowerCase(Locale.ROOT)
                + ". Retry publish or cancel the blocking run, then start a new run.";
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
}
