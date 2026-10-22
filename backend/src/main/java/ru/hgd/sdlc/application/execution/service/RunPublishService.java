package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.analytics.AnalyticsErrorProperties;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.PublishPipelineTxService;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.application.project.ProjectPublicationTemplateService;
import ru.hgd.sdlc.application.project.result.ProjectPublicationTemplatesResult;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.ScmProviderConfigService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.application.publication.port.out.PrResult;
import ru.hgd.sdlc.application.publication.port.out.PrState;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService;
import ru.hgd.sdlc.application.publication.port.out.ScmProviderRegistry;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

@Service
public class RunPublishService {
    private static final Logger log = LoggerFactory.getLogger(RunPublishService.class);
    private static final String DEFAULT_PUSH_USER = "x-access-token";

    private final ExecutionRunRepository runRepository;
    private final ProjectRepository projectRepository;
    private final PublishPipelineTxService publishPipelineTxService;
    private final ProcessExecutionPort processExecutionPort;
    private final SettingsService settingsService;
    private final TaskExecutor taskExecutor;
    private final ScmProviderRegistry scmProviderRegistry;
    private final ScmPrService scmPrService;
    private final RunWorkspacePaths runWorkspacePaths;
    private final RunBranchSyncService runBranchSyncService;
    private final RunRepositoryWorkspaceService runRepositoryWorkspaceService;
    private final RunRepositoryRepository runRepositoryRepository;
    private final WorkspaceFs workspaceFs;
    private final ProjectPublicationTemplateService projectPublicationTemplateService;
    private final StepContextResolver stepContextResolver;
    private final ObjectMapper objectMapper;
    private final InstructionTemplateRenderer templateRenderer;
    private final AcpProcessLifecyclePort acpProcessLifecyclePort;
    private final ScmProviderConfigService scmProviderConfigService;
    private final RunWorkflowLockService runWorkflowLockService;
    private final AnalyticsErrorProperties analyticsErrorProperties;
    private final ConcurrentMap<UUID, Object> publishLocks = new ConcurrentHashMap<>();

    public RunPublishService(
            ExecutionRunRepository runRepository,
            ProjectRepository projectRepository,
            PublishPipelineTxService publishPipelineTxService,
            ProcessExecutionPort processExecutionPort,
            SettingsService settingsService,
            TaskExecutor taskExecutor,
            ScmProviderRegistry scmProviderRegistry,
            ScmPrService scmPrService,
            RunWorkspacePaths runWorkspacePaths,
            RunBranchSyncService runBranchSyncService,
            RunRepositoryWorkspaceService runRepositoryWorkspaceService,
            RunRepositoryRepository runRepositoryRepository,
            WorkspaceFs workspaceFs,
            ProjectPublicationTemplateService projectPublicationTemplateService,
            StepContextResolver stepContextResolver,
            ObjectMapper objectMapper,
            InstructionTemplateRenderer templateRenderer,
            AcpProcessLifecyclePort acpProcessLifecyclePort,
            ScmProviderConfigService scmProviderConfigService,
            RunWorkflowLockService runWorkflowLockService,
            AnalyticsErrorProperties analyticsErrorProperties
    ) {
        this.runRepository = runRepository;
        this.projectRepository = projectRepository;
        this.publishPipelineTxService = publishPipelineTxService;
        this.processExecutionPort = processExecutionPort;
        this.settingsService = settingsService;
        this.taskExecutor = taskExecutor;
        this.scmProviderRegistry = scmProviderRegistry;
        this.scmPrService = scmPrService;
        this.runWorkspacePaths = runWorkspacePaths;
        this.runBranchSyncService = runBranchSyncService;
        this.runRepositoryWorkspaceService = runRepositoryWorkspaceService;
        this.runRepositoryRepository = runRepositoryRepository;
        this.workspaceFs = workspaceFs;
        this.projectPublicationTemplateService = projectPublicationTemplateService;
        this.stepContextResolver = stepContextResolver;
        this.objectMapper = objectMapper;
        this.templateRenderer = templateRenderer;
        this.acpProcessLifecyclePort = acpProcessLifecyclePort;
        this.scmProviderConfigService = scmProviderConfigService;
        this.runWorkflowLockService = runWorkflowLockService;
        this.analyticsErrorProperties = analyticsErrorProperties;
    }

    public void dispatchPublish(UUID runId) {
        taskExecutor.execute(() -> publishRun(runId));
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RunEntity retryPublish(UUID runId, String actorId) {
        // per-run лок сериализует retry-publish с зачисткой воркспейса
        return runWorkflowLockService.withLock(runId, () -> retryPublishLocked(runId, actorId));
    }

    private RunEntity retryPublishLocked(UUID runId, String actorId) {
        RunEntity run = getRun(runId);
        if (run.getStatus() == RunStatus.COMPLETED) {
            return run;
        }
        if (run.getStatus() != RunStatus.PUBLISH_FAILED && run.getStatus() != RunStatus.WAITING_PUBLISH) {
            throw new ConflictException("Retry publish is allowed only for PUBLISH_FAILED or WAITING_PUBLISH runs");
        }
        if (run.getClearedAt() != null) {
            throw new ConflictException("Run workspace was cleaned: run continuation is unavailable, restart the whole flow instead");
        }
        publishPipelineTxService.resetPublishForRetry(runId, actorId);
        dispatchPublish(runId);
        return getRun(runId);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RunEntity forcePublish(UUID runId, String actorId) {
        // per-run лок сериализует force-publish с зачисткой воркспейса и retry-publish
        return runWorkflowLockService.withLock(runId, () -> forcePublishLocked(runId, actorId));
    }

    private RunEntity forcePublishLocked(UUID runId, String actorId) {
        RunEntity run = getRun(runId);
        if (run.getStatus() != RunStatus.FAILED) {
            throw new ConflictException("Force publish is allowed only for failed runs");
        }
        if (run.getPublishStatus() == RunPublishStatus.SUCCEEDED) {
            throw new ConflictException("Publish already succeeded for this run");
        }
        if (run.getClearedAt() != null) {
            throw new ConflictException("Run workspace was cleaned: run continuation is unavailable, restart the whole flow instead");
        }
        if (isHumanErrorCode(run.getErrorCode())) {
            throw new ConflictException("Force publish is not supported for error code: " + run.getErrorCode());
        }
        if (run.getPublishMode() == RunPublishMode.LOCAL) {
            throw new ConflictException("Force publish is not available for local publish mode");
        }
        publishPipelineTxService.resetPublishForForce(runId, actorId);
        dispatchPublish(runId);
        return getRun(runId);
    }

    /** Серверный признак доступности force-publish (RunResponse.force_publish_available). */
    public boolean isForcePublishAvailable(RunEntity run) {
        return run != null
                && run.getStatus() == RunStatus.FAILED
                && run.getPublishStatus() != RunPublishStatus.SUCCEEDED
                && run.getClearedAt() == null
                && !isHumanErrorCode(run.getErrorCode())
                && run.getPublishMode() != null
                && run.getPublishMode() != RunPublishMode.LOCAL;
    }

    private boolean isHumanErrorCode(String errorCode) {
        return analyticsErrorProperties.getHumanErrorCodes().contains(AnalyticsErrorProperties.normalizeCode(errorCode));
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RunEntity markInterruptedPublishFailed(UUID runId) {
        RunEntity run = getRun(runId);
        if (run.getStatus() != RunStatus.WAITING_PUBLISH) {
            return run;
        }
        publishPipelineTxService.markPublishFailed(
                runId,
                "publish",
                "PUBLISH_INTERRUPTED",
                "Publish interrupted by backend restart reconciliation; retry publish manually"
        );
        return getRun(runId);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void publishRun(UUID runId) {
        Object lock = publishLocks.computeIfAbsent(runId, (ignored) -> new Object());
        synchronized (lock) {
            try {
                publishRunInternal(runId);
            } finally {
                publishLocks.remove(runId, lock);
            }
        }
    }

    private void publishRunInternal(UUID runId) {
        RunEntity run = getRun(runId);
        if (run.getStatus() == RunStatus.COMPLETED || run.getStatus() == RunStatus.CANCELLED || run.getStatus() == RunStatus.FAILED) {
            return;
        }
        if (run.getStatus() != RunStatus.WAITING_PUBLISH && run.getStatus() != RunStatus.PUBLISH_FAILED) {
            return;
        }
        if (run.getClearedAt() != null) {
            publishPipelineTxService.markPublishFailed(runId, "publish", "WORKSPACE_CLEARED",
                    "Run workspace was cleaned: publish continuation is unavailable, restart the whole flow instead");
            return;
        }

        publishPipelineTxService.markPublishRunning(runId);
        try {
            run = getRun(runId);
            List<RunRepositoryWorkspace> repositories = repositoriesForRun(run);
            if (run.getPublishMode() == RunPublishMode.LOCAL) {
                GitWorkspaceCheck workspaceCheck = checkGitWorkspaces(run, repositories);
                if (workspaceCheck.validAliases().isEmpty()) {
                    publishPipelineTxService.markPublishCommitSkipped(runId, "workspace_not_git_repository");
                    markPublishCompletedAndStop(runId);
                    return;
                }
                if (!workspaceCheck.invalidAliases().isEmpty()) {
                    throw new PublishException(
                            "commit",
                            "WORKSPACE_REPOSITORY_MISSING",
                            "Selected repositories are missing git worktrees: " + String.join(", ", workspaceCheck.invalidAliases())
                    );
                }
            }
            Map<String, String> publishCommitShas = new LinkedHashMap<>();
            ensureOnWorkBranch(run, repositories);
            configureLocalGitIdentity(run, repositories);

            ProjectPublicationTemplatesResult templates = projectPublicationTemplateService.resolveEffectiveTemplates(run.getProjectId());
            publishCommitShas = createFinalCommits(run, repositories, templates);
            publishPipelineTxService.markPublishCommitSucceeded(runId, publishCommitShas.values().stream().findFirst().orElse(null));

            if (run.getPublishMode() == RunPublishMode.DIRECT_PUSH) {
                run = getRun(runId);
                pushTargetBranchDirect(run, repositoriesForRun(run));
                markRepositoryPushSucceeded(run.getId(), repositories, publishCommitShas, RunPublishStatus.SKIPPED, null);
                publishPipelineTxService.markPublishPushSucceeded(runId);
            } else if (run.getPublishMode() == RunPublishMode.PR || run.getPublishMode() == RunPublishMode.BRANCH) {
                run = getRun(runId);
                pushWorkBranch(run, repositoriesForRun(run));
                markRepositoryPushSucceeded(run.getId(), repositories, publishCommitShas, RunPublishStatus.PENDING, null);
                publishPipelineTxService.markPublishPushSucceeded(runId);
            }

            if (run.getPublishMode() == RunPublishMode.PR) {
                run = getRun(runId);
                List<RunRepositoryWorkspace> prRepositories = repositoriesForRun(run);
                PrResult primaryPr = null;
                for (RunRepositoryWorkspace repository : prRepositories) {
                    PrResult pr = createOrFindPullRequest(run, repository, templates);
                    markRepositoryPushSucceeded(run.getId(), List.of(repository), publishCommitShas, RunPublishStatus.SUCCEEDED, pr);
                    if (primaryPr == null) {
                        primaryPr = pr;
                    }
                }
                publishPipelineTxService.markPublishPrSucceeded(runId, primaryPr.url(), primaryPr.number());
                // PR-группа (1 или N репозиториев) открыта: мёрдж выполняют люди в SCM-хосте —
                // ран ждёт в AWAITING_MERGE, RunPrStateService завершит его (COMPLETED),
                // когда все PR группы будут смёрджены
                publishPipelineTxService.markPublishAwaitingMerge(runId);
                stopProcessQuietly(runId, "run published");
                return;
            }

            markPublishCompletedAndStop(runId);
        } catch (PublishException ex) {
            markRepositoryPublishFailed(runId, ex.step());
            publishPipelineTxService.markPublishFailed(runId, ex.step(), ex.errorCode(), ex.getMessage());
        } catch (Exception ex) {
            publishPipelineTxService.markPublishFailed(runId, "publish", "PUBLISH_FAILED", ex.getMessage());
            log.error("Publish failed for run {}", runId, ex);
        }
    }

    private void markPublishCompletedAndStop(UUID runId) {
        publishPipelineTxService.markPublishCompleted(runId);
        stopProcessQuietly(runId, "run completed");
    }

    /**
     * Стоп ACP-процесса после уже зафиксированного финального publish-статуса (отдельная
     * закоммиченная транзакция): сбой остановки не должен откатывать ран в PUBLISH_FAILED —
     * публикация реально успешна, процесс дотех пор прибьёт recovery/retention.
     */
    private void stopProcessQuietly(UUID runId, String reason) {
        try {
            acpProcessLifecyclePort.stop(runId, reason);
        } catch (RuntimeException ex) {
            log.warn("ACP process stop failed after publish finalized run_id={} error={}", runId, ex.getMessage());
        }
    }

    private void ensureOnWorkBranch(RunEntity run, List<RunRepositoryWorkspace> repositories) {
        for (RunRepositoryWorkspace repository : repositories) {
            runBranchSyncService.ensureOnWorkBranch(run, repository);
        }
    }

    private void configureLocalGitIdentity(RunEntity run, List<RunRepositoryWorkspace> repositories) {
        try {
            for (RunRepositoryWorkspace repository : repositories) {
                runBranchSyncService.configureLocalGitIdentity(run, repository);
            }
        } catch (RunBranchSyncService.BranchSyncException ex) {
            throw new PublishException("commit", ex.errorCode(), ex.getMessage());
        }
    }

    private Map<String, String> createFinalCommits(
            RunEntity run, List<RunRepositoryWorkspace> repositories, ProjectPublicationTemplatesResult templates
    ) {
        Map<String, String> commitShas = new LinkedHashMap<>();
        for (RunRepositoryWorkspace repository : repositories) {
            Optional<RunRepositoryEntity> existingRepository = Optional
                    .ofNullable(runRepositoryRepository.findByRunIdAndAlias(run.getId(), repository.alias()))
                    .flatMap((value) -> value);
            String existingCommitSha = existingRepository
                    .filter((repo) -> repo.getPublishStatus() == RunPublishStatus.SUCCEEDED)
                    .map(RunRepositoryEntity::getPublishCommitSha)
                    .map(TextUtil::trimToNull)
                    .orElse(null);
            if (existingCommitSha != null) {
                commitShas.put(
                        repository.alias(),
                        refreshPublishedHead(run, repository, existingRepository.orElseThrow(), existingCommitSha)
                );
                continue;
            }
            String commitSha = createFinalCommit(run, repository, templates);
            if (commitSha != null) {
                commitShas.put(repository.alias(), commitSha);
                runRepositoryRepository.updatePublishState(
                        run.getId(),
                        repository.alias(),
                        RunPublishStatus.SUCCEEDED,
                        RunPublishStatus.PENDING,
                        RunPublishStatus.PENDING,
                        commitSha,
                        null,
                        null
                );
            }
        }
        return commitShas;
    }

    private String createFinalCommit(
            RunEntity run,
            RunRepositoryWorkspace repository,
            ProjectPublicationTemplatesResult templates
    ) {
        Path root = repository.root();
        runGitOrThrow(
                run,
                root,
                "final_add",
                gitAddAllCommand(run, root),
                "commit"
        );
        CommandResult staged = runGitOrThrow(run, root, "final_status", gitStagedChangesCommand(run, root), "commit");
        boolean hasChanges = TextUtil.trimToNull(staged.stdout()) != null;
        if (hasChanges) {
            List<String> commitCommand = new ArrayList<>(List.of("git", "-C", root.toString(), "commit"));
            commitCommand.addAll(List.of("--file", writePublishCommitMessage(run, repository, templates)));
            runGitOrThrow(run, root, "final_commit", commitCommand, "commit");
        }
        CommandResult sha = runGitOrThrow(
                run,
                root,
                "final_rev_parse",
                List.of("git", "-C", root.toString(), "rev-parse", "HEAD"),
                "commit"
        );
        String commitSha = TextUtil.trimToNull(sha.stdout());
        if (commitSha == null) {
            throw new PublishException("commit", "FINAL_COMMIT_SHA_MISSING", "Failed to resolve final commit sha");
        }
        commitSha = normalizeSha(commitSha);
        if (run.getPublishMode() == RunPublishMode.PR && !hasChanges) {
            ensurePrHasCommitsToPublish(run, repository, commitSha);
        }
        return commitSha;
    }

    /**
     * Пустой PR ловим сами, а не ошибкой SCM-хоста. «Нечего публиковать» — это не равенство SHA,
     * а достижимость HEAD из целевой ветки: если работу уже влили мёрдж-коммитом, SHA различаются,
     * но коммитов между base и head нет и хост откажет. Target читаем с remote — локальный ref
     * заморожен на момент клона (--single-branch), по нему свежий мёрдж не виден.
     */
    private void ensurePrHasCommitsToPublish(RunEntity run, RunRepositoryWorkspace repository, String headSha) {
        String targetSha = resolvePublishTargetSha(run, repository);
        if (targetSha == null) {
            return;
        }
        CommandResult contained = runGit(
                run,
                repository.root(),
                "final_target_ancestor",
                List.of("git", "-C", repository.root().toString(), "merge-base", "--is-ancestor", headSha, targetSha)
        );
        if (contained.exitCode() == 0) {
            throw new PublishException("commit", "NO_CHANGES_TO_PUBLISH", "Work branch has no commits to publish");
        }
    }

    /**
     * Сначала состояние целевой ветки на remote (fetch отдаёт FETCH_HEAD), при недоступности remote —
     * локальные ref'ы. Деградация до прежней локальной проверки лучше, чем падение публикации из-за
     * сети: не распознав «нечего публиковать», мы лишь вернёмся к ошибке хоста, а не сломаем рабочий PR.
     */
    private String resolvePublishTargetSha(RunEntity run, RunRepositoryWorkspace repository) {
        try {
            String fetched = TextUtil.trimToNull(
                    runBranchSyncService.fetchBranch(run, repository, "origin", repository.targetBranch())
            );
            if (fetched != null) {
                return normalizeSha(fetched);
            }
        } catch (RunBranchSyncService.BranchSyncException ex) {
            log.warn("Publish target fetch failed, falling back to local ref run_id={} alias={} error={}",
                    run.getId(), repository.alias(), ex.getMessage());
        }
        for (String ref : List.of("origin/" + repository.targetBranch(), repository.targetBranch())) {
            CommandResult result = runGit(
                    run,
                    repository.root(),
                    "final_target_rev_parse",
                    List.of("git", "-C", repository.root().toString(), "rev-parse", ref)
            );
            String sha = TextUtil.trimToNull(result.stdout());
            if (result.exitCode() == 0 && sha != null) {
                return normalizeSha(sha);
            }
        }
        return null;
    }

    private String normalizeSha(String rawSha) {
        return rawSha.split("\\R", 2)[0].trim().toLowerCase(Locale.ROOT);
    }

    /**
     * Повтор публикации после сбоя push/PR: коммит прошлой попытки зафиксирован как SUCCEEDED,
     * поэтому стадию commit мы не переигрываем — но сохранённый SHA мог перестать быть головой
     * ветки (в воркспейс добавили коммит), а push отправляет именно HEAD. Синхронизируем
     * сохранённое значение с фактическим HEAD; если HEAD не читается, оставляем прежний SHA —
     * retry не должен падать из-за уточнения диагностики.
     */
    private String refreshPublishedHead(
            RunEntity run, RunRepositoryWorkspace repository, RunRepositoryEntity stored, String storedCommitSha
    ) {
        CommandResult head = runGit(
                run,
                repository.root(),
                "final_retry_rev_parse",
                List.of("git", "-C", repository.root().toString(), "rev-parse", "HEAD")
        );
        String headSha = TextUtil.trimToNull(head.stdout());
        if (head.exitCode() != 0 || headSha == null) {
            return storedCommitSha;
        }
        headSha = normalizeSha(headSha);
        if (headSha.equalsIgnoreCase(storedCommitSha)) {
            return storedCommitSha;
        }
        runRepositoryRepository.updatePublishState(
                run.getId(),
                repository.alias(),
                RunPublishStatus.SUCCEEDED,
                stored.getPushStatus() == null ? RunPublishStatus.PENDING : stored.getPushStatus(),
                stored.getPrStatus() == null ? RunPublishStatus.PENDING : stored.getPrStatus(),
                headSha,
                stored.getPrUrl(),
                stored.getPrNumber()
        );
        return headSha;
    }

    private String writePublishCommitMessage(
            RunEntity run, RunRepositoryWorkspace repository, ProjectPublicationTemplatesResult templates
    ) {
        Path messagePath = resolvePublishOperationRoot(run)
                .resolve("final-commit-message-" + safeFileToken(repository.alias()) + ".txt");
        String message = renderPublishCommitMessage(run, templates);
        try {
            workspaceFs.writeFile(messagePath, message.getBytes(StandardCharsets.UTF_8));
            return messagePath.toString();
        } catch (RuntimeException ex) {
            throw new PublishException(
                    "commit",
                    "PUBLISH_COMMIT_MESSAGE_WRITE_FAILED",
                    "Failed to write publish commit message: " + ex.getMessage()
            );
        }
    }

    private String safeFileToken(String value) {
        String normalized = TextUtil.trimToNull(value);
        if (normalized == null) {
            return "repository";
        }
        return normalized.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private void pushWorkBranch(RunEntity run, List<RunRepositoryWorkspace> repositories) {
        try {
            for (RunRepositoryWorkspace repository : repositories) {
                markRepositoryPushAttempt(run.getId(), repository);
                runBranchSyncService.pushWorkBranch(run, repository, "origin");
                markRepositoryPushProgress(run.getId(), repository);
            }
        } catch (RunBranchSyncService.BranchSyncException ex) {
            throw mapWorkBranchPushError(ex);
        }
    }

    private PublishException mapWorkBranchPushError(RunBranchSyncService.BranchSyncException ex) {
        String message = ex.getMessage() == null ? "" : ex.getMessage();
        String normalized = message.toLowerCase(Locale.ROOT);
        if ("GIT_COMMAND_FAILED".equals(ex.errorCode())
                && (normalized.contains("non-fast-forward") || normalized.contains("fetch first"))) {
            return new PublishException(
                    "push",
                    "WORK_BRANCH_REJECTED",
                    "Push rejected: work branch diverged on remote"
            );
        }
        return new PublishException("push", ex.errorCode(), ex.getMessage());
    }

    private void markRepositoryPushSucceeded(
            UUID runId,
            List<RunRepositoryWorkspace> repositories,
            Map<String, String> commitShas,
            RunPublishStatus prStatus,
            PrResult pr
    ) {
        for (RunRepositoryWorkspace repository : repositories) {
            Optional<RunRepositoryEntity> existing = Optional
                    .ofNullable(runRepositoryRepository.findByRunIdAndAlias(runId, repository.alias()))
                    .flatMap((value) -> value);
            runRepositoryRepository.updatePublishState(
                    runId,
                    repository.alias(),
                    RunPublishStatus.SUCCEEDED,
                    RunPublishStatus.SUCCEEDED,
                    prStatus,
                    commitShas.getOrDefault(
                            repository.alias(),
                            existing.map(RunRepositoryEntity::getPublishCommitSha).orElse(null)
                    ),
                    pr == null ? existing.map(RunRepositoryEntity::getPrUrl).orElse(null) : pr.url(),
                    pr == null ? existing.map(RunRepositoryEntity::getPrNumber).orElse(null) : pr.number()
            );
        }
    }

    /**
     * Прогресс push-стадии по репозиторию сразу после его успешного пуша: эвристика
     * {@link #markRepositoryPublishFailed} «упавшее — первое, у которого push не SUCCEEDED»
     * работает только если достигнутый прогресс фиксируется инкрементально (как в commit-стадии).
     */
    private void markRepositoryPushProgress(UUID runId, RunRepositoryWorkspace repository) {
        Optional<RunRepositoryEntity> existing = Optional
                .ofNullable(runRepositoryRepository.findByRunIdAndAlias(runId, repository.alias()))
                .flatMap((value) -> value);
        runRepositoryRepository.updatePublishState(
                runId,
                repository.alias(),
                RunPublishStatus.SUCCEEDED,
                RunPublishStatus.SUCCEEDED,
                existing.map(RunRepositoryEntity::getPrStatus).orElse(RunPublishStatus.PENDING),
                existing.map(RunRepositoryEntity::getPublishCommitSha).orElse(null),
                existing.map(RunRepositoryEntity::getPrUrl).orElse(null),
                existing.map(RunRepositoryEntity::getPrNumber).orElse(null)
        );
    }

    /**
     * Маркер «push выполняется» перед пушем репозитория: push-стадия перезапускается целиком,
     * и без attempt-маркера SUCCEEDED прошлой попытки маскирует новое место сбоя от эвристики
     * {@link #markRepositoryPublishFailed} (упавшее — первое, у кого статус шага не SUCCEEDED).
     */
    private void markRepositoryPushAttempt(UUID runId, RunRepositoryWorkspace repository) {
        Optional<RunRepositoryEntity> existing = Optional
                .ofNullable(runRepositoryRepository.findByRunIdAndAlias(runId, repository.alias()))
                .flatMap((value) -> value);
        runRepositoryRepository.updatePublishState(
                runId,
                repository.alias(),
                existing.map(RunRepositoryEntity::getPublishStatus).orElse(RunPublishStatus.PENDING),
                RunPublishStatus.RUNNING,
                existing.map(RunRepositoryEntity::getPrStatus).orElse(RunPublishStatus.PENDING),
                existing.map(RunRepositoryEntity::getPublishCommitSha).orElse(null),
                existing.map(RunRepositoryEntity::getPrUrl).orElse(null),
                existing.map(RunRepositoryEntity::getPrNumber).orElse(null)
        );
    }

    /**
     * Гранулярная фиксация сбоя по репозиториям: стадии гоняются по репо по порядку, поэтому
     * упавшее — первое, у которого статус шага сбоя не SUCCEEDED; оно получает FAILED по своему
     * шагу (и SKIPPED по более поздним), всё правее — SKIPPED по недостигнутым стадиям,
     * всё левее сохраняет достигнутый прогресс для идемпотентного retry.
     */
    private void markRepositoryPublishFailed(UUID runId, String step) {
        RunEntity run = getRun(runId);
        List<RunRepositoryWorkspace> repositories = repositoriesForRun(run);
        boolean failureReached = false;
        for (RunRepositoryWorkspace repository : repositories) {
            Optional<RunRepositoryEntity> existing = Optional
                    .ofNullable(runRepositoryRepository.findByRunIdAndAlias(runId, repository.alias()))
                    .flatMap((value) -> value);
            RunPublishStatus publishStatus = existing
                    .map(RunRepositoryEntity::getPublishStatus)
                    .orElse(RunPublishStatus.PENDING);
            RunPublishStatus pushStatus = existing
                    .map(RunRepositoryEntity::getPushStatus)
                    .orElse(RunPublishStatus.PENDING);
            RunPublishStatus prStatus = existing
                    .map(RunRepositoryEntity::getPrStatus)
                    .orElse(RunPublishStatus.PENDING);
            if (failureReached) {
                if ("commit".equals(step)) {
                    publishStatus = RunPublishStatus.SKIPPED;
                    pushStatus = RunPublishStatus.SKIPPED;
                    prStatus = RunPublishStatus.SKIPPED;
                } else if ("push".equals(step)) {
                    pushStatus = RunPublishStatus.SKIPPED;
                    prStatus = RunPublishStatus.SKIPPED;
                } else if ("create_pr".equals(step)) {
                    prStatus = RunPublishStatus.SKIPPED;
                }
            } else if ("commit".equals(step)) {
                if (publishStatus != RunPublishStatus.SUCCEEDED) {
                    publishStatus = RunPublishStatus.FAILED;
                    pushStatus = RunPublishStatus.SKIPPED;
                    prStatus = RunPublishStatus.SKIPPED;
                    failureReached = true;
                }
            } else if ("push".equals(step)) {
                if (pushStatus != RunPublishStatus.SUCCEEDED) {
                    pushStatus = RunPublishStatus.FAILED;
                    prStatus = RunPublishStatus.SKIPPED;
                    failureReached = true;
                }
            } else if ("create_pr".equals(step)) {
                if (prStatus != RunPublishStatus.SUCCEEDED) {
                    prStatus = RunPublishStatus.FAILED;
                    failureReached = true;
                }
            }
            runRepositoryRepository.updatePublishState(
                    runId,
                    repository.alias(),
                    publishStatus,
                    pushStatus,
                    prStatus,
                    existing.map(RunRepositoryEntity::getPublishCommitSha).orElse(null),
                    existing.map(RunRepositoryEntity::getPrUrl).orElse(null),
                    existing.map(RunRepositoryEntity::getPrNumber).orElse(null)
            );
        }
    }

    private void pushTargetBranchDirect(RunEntity run, List<RunRepositoryWorkspace> repositories) {
        publishPipelineTxService.appendPublishAuditEvent(
                run.getId(),
                "publish_target_sync_started",
                Map.of("target_branch", run.getTargetBranch())
        );
        fetchTargetBranch(run, repositories);
        publishPipelineTxService.appendPublishAuditEvent(
                run.getId(),
                "publish_target_sync_finished",
                Map.of("target_branch", run.getTargetBranch())
        );
        ensureHeadContainsTarget(run, repositories);
        publishPipelineTxService.appendPublishAuditEvent(
                run.getId(),
                "publish_target_ff_check_passed",
                Map.of("target_branch", run.getTargetBranch())
        );
        publishPipelineTxService.appendPublishAuditEvent(
                run.getId(),
                "publish_target_push_started",
                Map.of("target_branch", run.getTargetBranch())
        );
        for (RunRepositoryWorkspace repository : repositories) {
            markRepositoryPushAttempt(run.getId(), repository);
            runGitOrThrowWithMapper(
                    run,
                    repository.root(),
                    "push_target_branch",
                    buildPushCommand(run, repository, List.of("push", "origin", "HEAD:" + repository.targetBranch())),
                    "push",
                    this::mapDirectPushError
            );
            markRepositoryPushProgress(run.getId(), repository);
        }
        publishPipelineTxService.appendPublishAuditEvent(
                run.getId(),
                "publish_target_push_finished",
                Map.of("target_branch", run.getTargetBranch())
        );
    }

    private void fetchTargetBranch(RunEntity run, List<RunRepositoryWorkspace> repositories) {
        try {
            for (RunRepositoryWorkspace repository : repositories) {
                runBranchSyncService.fetchBranch(run, repository, "origin", repository.targetBranch());
            }
        } catch (RunBranchSyncService.BranchSyncException ex) {
            throw new PublishException("push", "TARGET_SYNC_FAILED", "Failed to fetch target branch");
        }
    }

    private void ensureHeadContainsTarget(RunEntity run, List<RunRepositoryWorkspace> repositories) {
        for (RunRepositoryWorkspace repository : repositories) {
            Path root = repository.root();
            CommandResult result = runGit(
                    run,
                    root,
                    "ff_check_target_branch",
                    List.of("git", "-C", root.toString(), "merge-base", "--is-ancestor", "origin/" + repository.targetBranch(), "HEAD")
            );
            if (result.exitCode() != 0) {
                throw new PublishException("push", "TARGET_BRANCH_MOVED", "Target branch moved and is not ancestor of HEAD");
            }
        }
    }

    private PrResult createOrFindPullRequest(
            RunEntity run, RunRepositoryWorkspace repository, ProjectPublicationTemplatesResult templates
    ) {
        String repoUrl = TextUtil.trimToNull(repository.repoUrl());
        if (repoUrl == null) {
            throw new PublishException("create_pr", "REPO_URL_MISSING", "Repository repo_url is required for PR publishing");
        }

        Optional<RunRepositoryEntity> existingRepository = Optional
                .ofNullable(runRepositoryRepository.findByRunIdAndAlias(run.getId(), repository.alias()))
                .flatMap((value) -> value);
        String existingPrUrl = existingRepository
                .map(RunRepositoryEntity::getPrUrl)
                .map(TextUtil::trimToNull)
                .orElse(null);
        if (existingPrUrl != null && !isExistingPrRejected(run, existingPrUrl)) {
            return new PrResult(existingPrUrl, existingRepository.map(RunRepositoryEntity::getPrNumber).orElse(null));
        }

        ScmProviderConfig providerConfig = resolveRunScmProvider(run);
        String token = TextUtil.trimToNull(providerConfig.getApiToken());
        if (token == null) {
            throw new PublishException(
                    "create_pr",
                    "REMOTE_AUTH_MISSING",
                    "scm_api_token must be configured to create a pull request"
            );
        }
        String provider = scmProviderRegistry.normalizeScmProvider(providerConfig.getScmProvider());
        String apiBaseUrl = scmProviderRegistry.normalizeScmApiBaseUrl(provider, providerConfig.getApiBaseUrl());
        if (apiBaseUrl == null || apiBaseUrl.isBlank()) {
            throw new PublishException(
                    "create_pr",
                    "SCM_API_BASE_URL_MISSING",
                    "scm_api_base_url must be configured to create a pull request"
            );
        }

        try {
            return scmPrService.createOrFindPullRequest(
                    repoUrl,
                    repository.targetBranch(),
                    provider,
                    apiBaseUrl,
                    token,
                    providerConfig.getUsername(),
                    repository.workBranch(),
                    renderPublishPrTitle(run, templates),
                    renderPublishPrBody(run, templates)
            );
        } catch (ValidationException ex) {
            throw new PublishException("create_pr", "PR_CREATION_FAILED", ex.getMessage());
        }
    }

    /**
     * Устарел ли сохранённый PR: в v3 мёрдж/закрытие делают люди в SCM-хосте, в том числе
     * пока ран ещё ретраится, поэтому перед re-use pr_url проверяем состояние — PR, закрытый
     * без мёрджа, требует открытия свежего PR при retry. Недоступность проверки (нет токена/
     * конфига провайдера, SCM молчит) означает «не устарел»: без проверки retry остаётся
     * рабочим, как раньше.
     */
    private boolean isExistingPrRejected(RunEntity run, String prUrl) {
        try {
            PrCoordinates coordinates = scmPrService.parsePrUrl(prUrl);
            ScmProviderConfig providerConfig = resolveRunScmProvider(run);
            String token = TextUtil.trimToNull(providerConfig.getApiToken());
            if (token == null) {
                return false;
            }
            String provider = scmProviderRegistry.normalizeScmProvider(providerConfig.getScmProvider());
            String apiBaseUrl = scmProviderRegistry.normalizeScmApiBaseUrl(provider, providerConfig.getApiBaseUrl());
            if (apiBaseUrl == null || apiBaseUrl.isBlank()) {
                return false;
            }
            PrState state = scmPrService.fetchPrState(coordinates, token, provider, apiBaseUrl, providerConfig.getUsername());
            boolean rejected = state != null && state.closed() && !state.merged();
            if (rejected) {
                publishPipelineTxService.appendPublishAuditEvent(
                        run.getId(),
                        "publish_stale_pr_recreated",
                        Map.of("stale_pr_url", prUrl)
                );
            }
            return rejected;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception ex) {
            return false;
        }
    }

    private ScmProviderConfig resolveRunScmProvider(RunEntity run) {
        Project project = projectRepository.findById(run.getProjectId())
                .orElseThrow(() -> new PublishException(
                        "create_pr",
                        "PROJECT_NOT_FOUND",
                        "Project not found: " + run.getProjectId()
                ));
        if (project.getScmProviderId() == null) {
            throw new PublishException(
                    "create_pr",
                    "SCM_PROVIDER_MISSING",
                    "SCM provider must be selected for project before creating a pull request"
            );
        }
        return scmProviderConfigService.getRequired(project.getScmProviderId());
    }

    private CommandResult runGitOrThrow(RunEntity run, String opName, List<String> command, String step) {
        CommandResult result = runGit(run, opName, command);
        if (result.exitCode() == 0) {
            return result;
        }
        throw new PublishException(
                step,
                "PUBLISH_STEP_FAILED",
                step + " failed with exit code " + result.exitCode()
                        + "; stdout_log=" + result.stdoutPath()
                        + "; stderr_log=" + result.stderrPath()
                        + "; stderr=" + TextUtil.truncate(result.stderr(), 2000)
        );
    }

    private CommandResult runGitOrThrow(RunEntity run, Path root, String opName, List<String> command, String step) {
        CommandResult result = runGit(run, root, opName, command);
        if (result.exitCode() == 0) {
            return result;
        }
        throw new PublishException(
                step,
                "PUBLISH_STEP_FAILED",
                step + " failed with exit code " + result.exitCode()
                        + "; stdout_log=" + result.stdoutPath()
                        + "; stderr_log=" + result.stderrPath()
                        + "; stderr=" + TextUtil.truncate(result.stderr(), 2000)
        );
    }

    private CommandResult runGitOrThrowWithMapper(
            RunEntity run,
            String opName,
            List<String> command,
            String step,
            java.util.function.Function<CommandResult, PublishException> errorMapper
    ) {
        CommandResult result = runGit(run, opName, command);
        if (result.exitCode() == 0) {
            return result;
        }
        throw errorMapper.apply(result);
    }

    private CommandResult runGitOrThrowWithMapper(
            RunEntity run,
            Path root,
            String opName,
            List<String> command,
            String step,
            java.util.function.Function<CommandResult, PublishException> errorMapper
    ) {
        CommandResult result = runGit(run, root, opName, command);
        if (result.exitCode() == 0) {
            return result;
        }
        throw errorMapper.apply(result);
    }

    private PublishException mapDirectPushError(CommandResult result) {
        String stderr = TextUtil.trimToNull(result.stderr());
        String normalized = stderr == null ? "" : stderr.toLowerCase(Locale.ROOT);
        if (normalized.contains("non-fast-forward") || normalized.contains("fetch first")) {
            return new PublishException("push", "TARGET_PUSH_REJECTED", "Push rejected: target branch changed");
        }
        if (normalized.contains("authentication") || normalized.contains("permission denied") || normalized.contains("403")) {
            return new PublishException("push", "TARGET_PUSH_AUTH_FAILED", "Push authentication failed");
        }
        return new PublishException("push", "TARGET_PUSH_REJECTED", "Push rejected by remote policy");
    }

    private List<String> buildPushCommand(RunEntity run, List<String> pushArgs) {
        return buildPushCommand(run, repositoriesForRun(run).getFirst(), pushArgs);
    }

    private List<String> buildPushCommand(RunEntity run, RunRepositoryWorkspace repository, List<String> pushArgs) {
        String repoUrl = TextUtil.trimToNull(repository.repoUrl());
        if (repoUrl == null) {
            throw new PublishException("push", "PUSH_REPO_URL_MISSING", "Repository repo_url is empty");
        }
        Path root = repository.root();
        List<String> command = new ArrayList<>(List.of("git", "-C", root.toString()));
        ScmProviderConfig provider = resolveRunScmProvider(run);
        String token = TextUtil.trimToNull(provider.getApiToken());
        if (isHttpRepoUrl(repoUrl) && token != null) {
            String username = TextUtil.trimToNull(provider.getUsername());
            if (username == null) {
                username = DEFAULT_PUSH_USER;
            }
            command.add("-c");
            command.add("http.extraHeader=Authorization: Basic " + encodeBasicAuth(username, token));
        }
        command.addAll(pushArgs);
        return command;
    }

    private CommandResult runGit(RunEntity run, String opName, List<String> command) {
        return runGit(run, resolveProjectRoot(run), opName, command);
    }

    private CommandResult runGit(RunEntity run, Path root, String opName, List<String> command) {
        Path operationRoot = resolvePublishOperationRoot(run);
        String suffix = opName + "-" + System.nanoTime();
        Path stdoutPath = operationRoot.resolve(suffix + ".stdout.log");
        Path stderrPath = operationRoot.resolve(suffix + ".stderr.log");
        try {
            ProcessExecutionPort.ProcessExecutionResult result = processExecutionPort.execute(
                    new ProcessExecutionPort.ProcessExecutionRequest(
                            run.getId(),
                            command,
                            root,
                            Math.max(10, settingsService.getAiTimeoutSeconds()),
                            stdoutPath,
                            stderrPath,
                            true
                    )
            );
            return new CommandResult(result.exitCode(), result.stdout(), result.stderr(), result.stdoutPath(), result.stderrPath());
        } catch (IOException ex) {
            throw new PublishException("publish", "GIT_COMMAND_IO_FAILED", "Failed to execute git command: " + ex.getMessage());
        }
    }

    private boolean isHttpRepoUrl(String repoUrl) {
        String trimmedRepo = TextUtil.trimToNull(repoUrl);
        if (trimmedRepo == null) {
            return false;
        }
        try {
            URI uri = URI.create(trimmedRepo);
            String scheme = uri.getScheme();
            return "https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private String encodeBasicAuth(String username, String token) {
        String value = username + ":" + token;
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private RunEntity getRun(UUID runId) {
        return runRepository.findById(runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }

    private Project resolveProject(UUID projectId) {
        return projectRepository.findById(projectId)
                .orElseThrow(() -> new NotFoundException("Project not found: " + projectId));
    }

    private List<RunRepositoryWorkspace> repositoriesForRun(RunEntity run) {
        if (runRepositoryWorkspaceService != null) {
            return runRepositoryWorkspaceService.repositoriesForRun(run);
        }
        return List.of(new RunRepositoryWorkspace(
                run.getId(),
                RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG,
                resolveProjectRoot(run),
                null,
                run.getTargetBranch(),
                run.getWorkBranch(),
                run.getBaseHeadSha()
        ));
    }

    private Path resolveProjectRoot(RunEntity run) {
        Path projectRoot = runWorkspacePaths.resolveProjectRoot(run);
        return projectRoot == null ? runWorkspacePaths.resolveRunWorkspaceRoot(run) : projectRoot;
    }

    private List<String> gitAddAllCommand(RunEntity run, Path root) {
        if (root.equals(runWorkspacePaths.resolveRunWorkspaceRoot(run))) {
            return List.of("git", "-C", root.toString(), "add", "-A", "--", ".", ":(top,exclude).hgsdlc/**");
        }
        return List.of("git", "-C", root.toString(), "add", "-A", "--", ".");
    }

    /**
     * Решение «коммитить или нет» принимается по ИНДЕКСУ, а не по рабочему дереву: `git status`
     * считает грязным и то, что `git add -A` подготовить не может (изменённое содержимое внутри
     * submodule), и тогда `git commit` падал с «no changes added to commit». Пathspec совпадает с
     * {@link #gitAddAllCommand}, иначе исключённое из staging попало бы в признак «есть что коммитить».
     */
    private List<String> gitStagedChangesCommand(RunEntity run, Path root) {
        if (root.equals(runWorkspacePaths.resolveRunWorkspaceRoot(run))) {
            return List.of("git", "-C", root.toString(), "diff", "--cached", "--name-only", "--", ".", ":(top,exclude).hgsdlc/**");
        }
        return List.of("git", "-C", root.toString(), "diff", "--cached", "--name-only", "--", ".");
    }

    private Path resolvePublishOperationRoot(RunEntity run) {
        return runWorkspacePaths.resolveRunScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run))
                .resolve(".runtime")
                .resolve("publish")
                .toAbsolutePath()
                .normalize();
    }

    private GitWorkspaceCheck checkGitWorkspaces(RunEntity run, List<RunRepositoryWorkspace> repositories) {
        List<String> validAliases = new ArrayList<>();
        List<String> invalidAliases = new ArrayList<>();
        for (RunRepositoryWorkspace repository : repositories) {
            Path root = repository.root();
            if (root == null || !root.toFile().isDirectory()) {
                invalidAliases.add(repository.alias());
                continue;
            }
            CommandResult result = runGit(
                    run,
                    root,
                    "workspace_probe",
                    List.of("git", "-C", root.toString(), "rev-parse", "--is-inside-work-tree")
            );
            if (result.exitCode() == 0) {
                validAliases.add(repository.alias());
            } else {
                invalidAliases.add(repository.alias());
            }
        }
        return new GitWorkspaceCheck(validAliases, invalidAliases);
    }

    private String renderPublishCommitMessage(RunEntity run, ProjectPublicationTemplatesResult templates) {
        return renderPublicationTemplate(
                "publish_commit_message",
                templates.publishCommitMessageTemplate(),
                run,
                "commit"
        );
    }

    private String renderPublishPrTitle(RunEntity run, ProjectPublicationTemplatesResult templates) {
        return renderPublicationTemplate(
                "publish_pr_title",
                templates.publishPrTitleTemplate(),
                run,
                "create_pr"
        );
    }

    private String renderPublishPrBody(RunEntity run, ProjectPublicationTemplatesResult templates) {
        return renderPublicationTemplate(
                "publish_pr_body",
                templates.publishPrBodyTemplate(),
                run,
                "create_pr"
        );
    }

    private String renderPublicationTemplate(String templateName, String template, RunEntity run, String step) {
        try {
            String rendered = templateRenderer.renderTemplate(templateName, template, publicationModel(run));
            return rendered.replace("\r\n", "\n").trim();
        } catch (InstructionTemplateRenderer.TemplateRenderException ex) {
            throw new PublishException(step, ex.getErrorCode(), ex.getMessage());
        }
    }

    private Map<String, Object> publicationModel(RunEntity run) {
        FlowModel flowModel = parseFlowSnapshot(run);
        Map<String, Object> model = new LinkedHashMap<>(stepContextResolver.resolve(run, flowModel));
        Map<String, Object> runModel = new LinkedHashMap<>(asMap(model.get("run")));
        runModel.put("work_branch", run.getWorkBranch());
        model.put("run", runModel);
        return model;
    }

    private FlowModel parseFlowSnapshot(RunEntity run) {
        String snapshot = TextUtil.trimToNull(run.getFlowSnapshotJson());
        if (snapshot == null) {
            return FlowModel.builder().build();
        }
        try {
            return objectMapper.readValue(snapshot, FlowModel.class);
        } catch (Exception ex) {
            throw new PublishException(
                    "publish",
                    "FLOW_SNAPSHOT_INVALID",
                    "Failed to parse flow snapshot: " + ex.getMessage()
            );
        }
    }

    private Map<String, Object> asMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() != null) {
                    result.put(String.valueOf(entry.getKey()), entry.getValue());
                }
            }
            return result;
        }
        return Map.of();
    }

    private record GitWorkspaceCheck(List<String> validAliases, List<String> invalidAliases) {}

    private static class PublishException extends RuntimeException {
        private final String step;
        private final String errorCode;

        private PublishException(String step, String errorCode, String message) {
            super(message);
            this.step = step;
            this.errorCode = errorCode;
        }

        private String step() {
            return step;
        }

        private String errorCode() {
            return errorCode;
        }
    }
}
