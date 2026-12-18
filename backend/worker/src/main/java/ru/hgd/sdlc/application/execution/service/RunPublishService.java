package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository.PushIntent;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.PublishPipelineTxService;
import ru.hgd.sdlc.application.execution.RunWork;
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
import ru.hgd.sdlc.application.settings.ScmProviderConfigReader;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.application.publication.port.out.PrResult;
import ru.hgd.sdlc.application.publication.port.out.PrState;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService.CallScope;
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
import java.util.function.Consumer;

@Service
public class RunPublishService {
    private static final Logger log = LoggerFactory.getLogger(RunPublishService.class);
    private static final String DEFAULT_PUSH_USER = "x-access-token";

    private final ExecutionRunRepository runRepository;
    private final ProjectRepository projectRepository;
    private final PublishPipelineTxService publishPipelineTxService;
    private final ProcessExecutionPort processExecutionPort;
    private final GitOperationProperties gitOperationProperties;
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
    private final ScmProviderConfigReader scmProviderConfigReader;
    private final RunWorkflowLockService runWorkflowLockService;
    private RunWorkerQueueRepository workerQueue;
    private ru.hgd.sdlc.application.execution.support.DebugWorkerEpochService workerEpochs;
    private final ConcurrentMap<UUID, Object> publishLocks = new ConcurrentHashMap<>();

    @org.springframework.beans.factory.annotation.Autowired
    void setEpochCoordination(ru.hgd.sdlc.application.execution.support.DebugWorkerEpochService workerEpochs) {
        this.workerEpochs = workerEpochs;
    }

    public RunPublishService(
            ExecutionRunRepository runRepository,
            ProjectRepository projectRepository,
            PublishPipelineTxService publishPipelineTxService,
            ProcessExecutionPort processExecutionPort,
            GitOperationProperties gitOperationProperties,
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
            ScmProviderConfigReader scmProviderConfigReader,
            RunWorkflowLockService runWorkflowLockService
    ) {
        this.runRepository = runRepository;
        this.projectRepository = projectRepository;
        this.publishPipelineTxService = publishPipelineTxService;
        this.processExecutionPort = processExecutionPort;
        this.gitOperationProperties = gitOperationProperties;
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
        this.scmProviderConfigReader = scmProviderConfigReader;
        this.runWorkflowLockService = runWorkflowLockService;
    }

    public void dispatchPublish(UUID runId) {
        if (workerEpochs == null) {
            taskExecutor.execute(() -> publishRun(runId));
            return;
        }
        runWorkflowLockService.withLock(runId, () -> {
            long epoch = workerEpochs.currentEpoch(runId);
            workerEpochs.register(runId);
            try {
                taskExecutor.execute(() -> {
                    try {
                        if (workerEpochs.isCurrent(runId, epoch)) publishRun(runId);
                    } finally {
                        workerEpochs.complete(runId);
                    }
                });
            } catch (RuntimeException ex) {
                workerEpochs.complete(runId);
                throw ex;
            }
        });
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RunEntity retryPublish(UUID runId, String actorId) {
        // per-run лок сериализует retry-publish с зачисткой воркспейса
        return runWorkflowLockService.withLock(runId, () -> retryPublishLocked(runId, actorId));
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RunEntity retryOwnedPublish(RunWork work, String actorId) {
        return runWorkflowLockService.withLock(work.runId(), () -> publishPipelineTxService.resetOwnedPublishForRetry(work, actorId));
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
        publish(new PublishExecution(runId, null));
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void publishOwned(RunWork work) {
        publish(new PublishExecution(work.runId(), work));
    }

    private void publish(PublishExecution execution) {
        UUID runId = execution.runId;
        Object lock = publishLocks.computeIfAbsent(runId, (ignored) -> new Object());
        synchronized (lock) {
            try {
                publishRunInternal(execution);
            } finally {
                publishLocks.remove(runId, lock);
            }
        }
    }

    private void publishRunInternal(PublishExecution execution) {
        UUID runId = execution.runId;
        try {
            RunEntity run = runWorkflowLockService.withLock(runId, () -> beginPublishLocked(execution));
            if (run == null) return;
            execution.requireCurrent();
            run = getRun(runId);
            if (run.getStatus().isStoppingOrCancelled()) {
                return;
            }
            List<RunRepositoryWorkspace> repositories = runRepositoryWorkspaceService.repositoriesForRun(run);
            if (run.getPublishMode() == RunPublishMode.LOCAL) {
                GitWorkspaceCheck workspaceCheck = checkGitWorkspaces(run, repositories);
                if (workspaceCheck.validAliases().isEmpty()) {
                    execution.record(tx -> tx.markPublishCommitSkipped(runId, "workspace_not_git_repository"));
                    markPublishCompletedAndStop(execution);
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
            publishRunAfterWorkspaceCheck(execution, run, repositories);
        } catch (PublishException ex) {
            if (!execution.owned()) {
                markRepositoryPublishFailed(runId, ex.step());
            }
            markPublishFailedAndStop(execution, ex.step(), ex.errorCode(), ex.getMessage());
        } catch (Exception ex) {
            markPublishFailedAndStop(execution, "publish", "PUBLISH_FAILED", ex.getMessage());
            log.error("Publish failed for run {}", runId, ex);
        }
    }

    private RunEntity beginPublishLocked(PublishExecution execution) {
        UUID runId = execution.runId;
        RunEntity run = getRun(runId);
        if (execution.owned() && (run.getStatus() != RunStatus.WAITING_PUBLISH
                || run.getPublishStatus() != RunPublishStatus.PENDING)) {
            return null;
        }
        if (run.isBenchmarkProtected() && run.getLaunchSource() != ru.hgd.sdlc.domain.execution.RunLaunchSource.BENCHMARK) {
            return null;
        }
        if (run.getStatus() == RunStatus.COMPLETED || run.getStatus() == RunStatus.CANCELLED || run.getStatus() == RunStatus.FAILED) {
            return null;
        }
        if (run.getStatus() != RunStatus.WAITING_PUBLISH && run.getStatus() != RunStatus.PUBLISH_FAILED) {
            return null;
        }
        if (run.getClearedAt() != null) {
            markPublishFailedAndStop(execution, "publish", "WORKSPACE_CLEARED",
                    "Run workspace was cleaned: publish continuation is unavailable, restart the whole flow instead");
            return null;
        }

        execution.record(tx -> tx.markPublishRunning(runId));
        return run;
    }

    private void publishRunAfterWorkspaceCheck(PublishExecution execution, RunEntity run,
            List<RunRepositoryWorkspace> repositories) {
        UUID runId = execution.runId;
        List<RunRepositoryWorkspace> changed = new ArrayList<>();
        PrResult primaryPr = null;
        String primaryPrRepository = null;
        ensureOnWorkBranch(run, repositories);
        configureLocalGitIdentity(run, repositories);

        ProjectPublicationTemplatesResult templates = projectPublicationTemplateService.resolveEffectiveTemplates(run.getProjectId());
        Map<String, PreviousPr> previousPrs = new HashMap<>();
        FinalCommits commits = createFinalCommits(execution, run, repositories, templates, previousPrs);
        Map<String, String> publishCommitShas = commits.shas();
        if (commits.committedRepository() == null) {
            execution.record(tx -> tx.markPublishCommitSkipped(runId, "nothing_to_commit"));
        } else {
            String committedRepository = commits.committedRepository();
            String committedSha = publishCommitShas.get(committedRepository);
            execution.record(tx -> tx.markPublishCommitSucceeded(runId, committedRepository, committedSha));
        }

        if (run.getPublishMode() == RunPublishMode.LOCAL) {
            markPublishCompletedAndStop(execution);
            return;
        }
        for (RunRepositoryWorkspace repository : repositories) {
            String sha = publishCommitShas.get(repository.alias());
            PreviousPr previous = previousPrs.get(repository.alias());
            boolean publishChanges;
            try {
                execution.requireCurrent();
                boolean reserved = execution.owned() && runRepositoryRepository.findPushIntent(runId, repository.alias()).isPresent();
                publishChanges = reserved || ((previous == null || !previous.coversHead()) && hasPublishChanges(run, repository, sha));
            } catch (PublishException ex) {
                var existing = runRepositoryRepository.findByRunIdAndAlias(runId, repository.alias());
                execution.record(tx -> runRepositoryRepository.updatePublishState(runId, repository.alias(), RunPublishStatus.FAILED,
                        RunPublishStatus.SKIPPED, RunPublishStatus.SKIPPED, sha,
                        existing.map(RunRepositoryEntity::getPrUrl).orElse(null),
                        existing.map(RunRepositoryEntity::getPrNumber).orElse(null)));
                throw ex;
            }
            if (publishChanges) {
                changed.add(repository);
                continue;
            }
            boolean trackPr = previous != null && previous.reusable();
            boolean keepPr = trackPr || (previous != null && previous.coversHead());
            execution.record(tx -> runRepositoryRepository.updatePublishState(runId, repository.alias(), RunPublishStatus.SUCCEEDED,
                    RunPublishStatus.SKIPPED, trackPr ? RunPublishStatus.SUCCEEDED : RunPublishStatus.SKIPPED,
                    sha, keepPr ? previous.pr().url() : null, keepPr ? previous.pr().number() : null));
            if (trackPr && primaryPr == null) {
                primaryPr = previous.pr();
                primaryPrRepository = repository.alias();
            }
        }
        if (changed.isEmpty() && primaryPr == null) {
            markPublishCompletedAndStop(execution);
            return;
        }
        List<String> pushedRepositories = changed.stream().map(RunRepositoryWorkspace::alias).toList();
        if (!changed.isEmpty()) {
            run = getRun(runId);
            boolean direct = run.getPublishMode() == RunPublishMode.DIRECT_PUSH;
            if (execution.owned()) {
                for (RunRepositoryWorkspace repository : changed) {
                    reconcileOwnedPush(execution.fence, run, repository, publishCommitShas.get(repository.alias()));
                }
            } else if (direct) {
                pushTargetBranchDirect(run, changed);
            } else {
                pushWorkBranch(run, changed);
            }
            var prStatus = direct ? RunPublishStatus.SKIPPED : RunPublishStatus.PENDING;
            markRepositoryPushSucceeded(execution, changed, publishCommitShas, prStatus, null);
            execution.record(tx -> tx.markPublishPushSucceeded(runId, pushedRepositories));
        }

        if (run.getPublishMode() == RunPublishMode.PR) {
            run = getRun(runId);
            for (RunRepositoryWorkspace repository : changed) {
                PreviousPr previous = previousPrs.get(repository.alias());
                execution.requireCurrent();
                PrResult pr = previous != null && previous.reusable()
                        ? previous.pr() : createOrFindPullRequest(run, repository, templates);
                markRepositoryPushSucceeded(execution, List.of(repository), publishCommitShas, RunPublishStatus.SUCCEEDED, pr);
                if (previous != null && previous.closedWithoutMerge()) {
                    execution.record(tx -> tx.appendPublishAuditEvent(runId, "publish_stale_pr_recreated",
                            Map.of("stale_pr_url", previous.pr().url())));
                }
                if (primaryPr == null) {
                    primaryPr = pr;
                    primaryPrRepository = repository.alias();
                }
            }
            PrResult groupPr = primaryPr;
            String groupRepository = primaryPrRepository;
            execution.record(tx -> tx.markPublishPrSucceeded(runId, groupRepository, groupPr.url(), groupPr.number()));
            // PR-группа (1 или N репозиториев) открыта: мёрдж выполняют люди в SCM-хосте —
            // ран ждёт в AWAITING_MERGE, RunPrStateService завершит его (COMPLETED),
            // когда все PR группы будут смёрджены
            execution.record(tx -> tx.markPublishAwaitingMerge(runId));
            stopProcessQuietly(runId, "run published");
            return;
        }

        markPublishCompletedAndStop(execution);
    }

    private void markPublishCompletedAndStop(PublishExecution execution) {
        execution.record(tx -> tx.markPublishCompleted(execution.runId));
        stopProcessQuietly(execution.runId, "run completed");
    }

    /**
     * Фиксация PUBLISH_FAILED и немедленное освобождение ACP-слота: без стопа процесс
     * рана остаётся живым в IDLE и держит слот acp_max_live_processes, пока его не прибьёт
     * recovery при рестарте. Retry-publish не страдает — ensureRunProcess пересоздаёт
     * процесс, когда ран снова дойдёт до выполнения.
     */
    private void markPublishFailedAndStop(PublishExecution execution, String step, String errorCode, String errorMessage) {
        try {
            execution.record(tx -> tx.markPublishFailed(execution.runId, step, errorCode, errorMessage));
        } catch (ConflictException revoked) {
            if (!execution.owned()) throw revoked;
            return;
        }
        stopProcessQuietly(execution.runId, "publish failed");
    }

    /**
     * Стоп ACP-процесса после уже зафиксированного publish-статуса (отдельная
     * закоммиченная транзакция): сбой остановки не должен влиять на статус рана —
     * публикация уже успешна или уже FAILED, процесс дотех пор прибьёт
     * recovery/retention.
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

    private record PreviousPr(PrResult pr, PrState state, boolean coversHead) {
        boolean reusable() {
            return state == null || (!state.closed() && !state.merged());
        }

        boolean closedWithoutMerge() {
            return state != null && state.closed() && !state.merged();
        }
    }

    /**
     * @param committedRepository первый репозиторий, в котором создан коммит; null — этап не создал ни одного
     *                            (в чистом дереве HEAD возвращается как publish SHA только для статусов)
     */
    private record FinalCommits(Map<String, String> shas, String committedRepository) {
    }

    private record CreatedCommit(String sha, boolean created) {
    }

    private FinalCommits createFinalCommits(
            PublishExecution execution, RunEntity run, List<RunRepositoryWorkspace> repositories, ProjectPublicationTemplatesResult templates,
            Map<String, PreviousPr> previousPrs
    ) {
        Map<String, String> commitShas = new LinkedHashMap<>();
        String committedRepository = null;
        for (RunRepositoryWorkspace repository : repositories) {
            RunRepositoryEntity stored = runRepositoryRepository.findByRunIdAndAlias(run.getId(), repository.alias())
                    .orElse(null);
            String storedSha = stored == null ? null : TextUtil.trimToNull(stored.getPublishCommitSha());
            var intent = execution.owned() && run.getPublishMode() != RunPublishMode.LOCAL
                    ? runRepositoryRepository.findPushIntent(run.getId(), repository.alias()) : Optional.<PushIntent>empty();
            boolean retry = intent.isPresent() || (storedSha != null && stored.getPublishStatus() == RunPublishStatus.SUCCEEDED);
            execution.requireCurrent();
            String sha;
            boolean committed;
            if (intent.isPresent() || retry) {
                // этап коммита не переигрывается: коммит есть, если ветка ушла от HEAD, с которого начинался запуск
                sha = intent.map(PushIntent::commitSha)
                        .orElseGet(() -> execution.owned() ? storedSha : readRetryHead(run, repository));
                committed = !sha.equalsIgnoreCase(repository.baseHeadSha());
            } else {
                CreatedCommit created = createFinalCommit(run, repository, templates);
                sha = created.sha();
                committed = created.created();
            }
            if (committed && committedRepository == null) {
                committedRepository = repository.alias();
            }
            commitShas.put(repository.alias(), sha);
            String url = stored == null ? null : TextUtil.trimToNull(stored.getPrUrl());
            Integer number = stored == null ? null : stored.getPrNumber();
            if (run.getPublishMode() == RunPublishMode.PR && url != null) {
                PrState state = fetchExistingPrState(run, url);
                if (state == null && storedSha != null && !storedSha.equalsIgnoreCase(sha)) {
                    throw new PublishException("create_pr", "PR_STATE_UNAVAILABLE",
                            "Cannot verify the previous pull request for " + repository.alias());
                }
                // The squash commit in the target has a different SHA. Compare new work to the published source.
                boolean merged = state != null && state.merged();
                boolean covered = merged && storedSha != null && (storedSha.equalsIgnoreCase(sha)
                        || !treesDiffer(run, repository, List.of(storedSha, sha)));
                previousPrs.put(repository.alias(), new PreviousPr(new PrResult(url, number), state, covered));
                if (merged && !covered) {
                    // Persist the new SHA without attributing it to the old PR, even if a later stage fails.
                    url = null;
                    number = null;
                }
            }
            if (!retry || !sha.equalsIgnoreCase(storedSha)) {
                String prUrl = url;
                Integer prNumber = number;
                execution.record(tx -> runRepositoryRepository.updatePublishState(run.getId(), repository.alias(), RunPublishStatus.SUCCEEDED,
                        retry && stored.getPushStatus() != null ? stored.getPushStatus() : RunPublishStatus.PENDING,
                        retry && stored.getPrStatus() != null ? stored.getPrStatus() : RunPublishStatus.PENDING,
                        sha, prUrl, prNumber));
            }
        }
        return new FinalCommits(commitShas, committedRepository);
    }

    private CreatedCommit createFinalCommit(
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
        return new CreatedCommit(normalizeSha(commitSha), hasChanges);
    }

    private boolean hasPublishChanges(RunEntity run, RunRepositoryWorkspace repository, String headSha) {
        String targetSha = resolvePublishTargetSha(run, repository);
        if (targetSha == null) {
            throw new PublishException("commit", "PUBLISH_TARGET_UNKNOWN", "Cannot resolve target for " + repository.alias());
        }
        return treesDiffer(run, repository, List.of(targetSha + "..." + headSha))
                && treesDiffer(run, repository, List.of(targetSha, headSha));
    }

    private boolean treesDiffer(RunEntity run, RunRepositoryWorkspace repository, List<String> revisions) {
        List<String> command = new ArrayList<>(List.of("git", "-C", repository.root().toString(),
                "diff", "--quiet", "--no-ext-diff"));
        command.addAll(revisions);
        command.add("--");
        CommandResult diff = runGit(run, repository.root(), "final_publish_diff", command);
        return switch (diff.exitCode()) {
            case 0 -> false;
            case 1 -> true;
            default -> throw new PublishException("commit", "PUBLISH_DIFF_FAILED",
                    "Cannot compare work branch with target for " + repository.alias());
        };
    }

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

    private String readRetryHead(RunEntity run, RunRepositoryWorkspace repository) {
        CommandResult head = runGit(
                run,
                repository.root(),
                "final_retry_rev_parse",
                List.of("git", "-C", repository.root().toString(), "rev-parse", "HEAD")
        );
        String headSha = TextUtil.trimToNull(head.stdout());
        if (head.exitCode() != 0 || headSha == null) {
            throw new PublishException("commit", "FINAL_COMMIT_SHA_MISSING", "Cannot resolve HEAD for " + repository.alias());
        }
        return normalizeSha(headSha);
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

    @org.springframework.beans.factory.annotation.Autowired
    void setWorkerQueue(RunWorkerQueueRepository workerQueue) {
        this.workerQueue = workerQueue;
    }

    @Transactional(propagation = Propagation.NEVER)
    public void reconcileOwnedPush(RunWork work, RunEntity run, RunRepositoryWorkspace repository, String commitSha) {
        if (!work.runId().equals(run.getId()) || !work.runId().equals(repository.runId())
                || work.resourceVersion() != run.getResourceVersion()) {
            throw new ConflictException("The publish workspace does not match the Run");
        }
        requireCurrentPush(work);
        boolean direct = run.getPublishMode() == RunPublishMode.DIRECT_PUSH;
        String branch = direct ? repository.targetBranch() : repository.workBranch();
        var saved = runRepositoryRepository.findPushIntent(work.runId(), repository.alias());
        if (saved.isPresent() && saved.get().status() == RunPublishStatus.SUCCEEDED) {
            return;
        }

        PushIntent intent;
        String remote;
        if (saved.isPresent()) {
            intent = saved.get();
            runBranchSyncService.pinPublishCommit(run, repository, intent.commitSha());
            remote = observeReservedPush(work, run, repository, branch, intent);
        } else {
            runBranchSyncService.pinPublishCommit(run, repository, commitSha);
            remote = runBranchSyncService.readRemoteHead(run, repository, "origin", branch).orElse(null);
            if (direct && remote == null) {
                throw new PublishException("push", "PUBLISH_TARGET_MISSING", "The target ref must exist for direct push");
            }
            intent = publishPipelineTxService.reserveOwnedPush(work, repository.alias(), commitSha, remote)
                    .orElseThrow(() -> new ConflictException("The Run changed before the push reservation"));
        }
        if (intent.commitSha().equals(remote)) {
            finishOwnedPush(work, repository, intent, RunPublishStatus.SUCCEEDED);
            return;
        }
        requireExpectedRemote(work, repository, intent, remote);
        requireCurrentPush(work);
        if (runRepositoryRepository.findPushIntent(work.runId(), repository.alias()).filter(intent::equals).isEmpty()) {
            throw new ConflictException("The push reservation changed before Git I/O");
        }

        String pushFailure = "PUBLISH_PUSH_UNCONFIRMED";
        try {
            runBranchSyncService.pushCommitWithLease(run, repository, "origin", branch, intent.commitSha(),
                    intent.expectedRemoteSha(), direct);
        } catch (RunBranchSyncService.BranchSyncException failure) {
            pushFailure = failure.errorCode();
        }
        String after = observeReservedPush(work, run, repository, branch, intent);
        if (intent.commitSha().equals(after)) {
            finishOwnedPush(work, repository, intent, RunPublishStatus.SUCCEEDED);
            return;
        }
        requireExpectedRemote(work, repository, intent, after);
        finishOwnedPush(work, repository, intent, RunPublishStatus.FAILED);
        throw new PublishException("push", pushFailure, "The remote ref still points to the expected pre-push value");
    }

    private String observeReservedPush(RunWork work, RunEntity run, RunRepositoryWorkspace repository, String branch,
            PushIntent intent) {
        requireCurrentPush(work);
        try {
            return runBranchSyncService.readRemoteHead(run, repository, "origin", branch).orElse(null);
        } catch (RunBranchSyncService.BranchSyncException failure) {
            finishOwnedPush(work, repository, intent, RunPublishStatus.UNKNOWN);
            throw new PublishException("push", "PUBLISH_PUSH_UNKNOWN", "The remote ref could not be verified after reserving the push");
        }
    }

    private void requireExpectedRemote(RunWork work, RunRepositoryWorkspace repository, PushIntent intent, String observed) {
        if (!Objects.equals(intent.expectedRemoteSha(), observed)) {
            finishOwnedPush(work, repository, intent, RunPublishStatus.FAILED);
            throw new PublishException("push", "PUBLISH_REMOTE_CHANGED", "The remote ref differs from the reserved expectation");
        }
    }

    private void finishOwnedPush(RunWork work, RunRepositoryWorkspace repository, PushIntent intent, RunPublishStatus outcome) {
        if (!publishPipelineTxService.finishOwnedPush(work, repository.alias(), intent, outcome)) {
            throw new ConflictException("The Run or repository changed before the push outcome could be recorded");
        }
    }

    private void requireCurrentPush(RunWork work) {
        if (workerQueue.findOwnedRun(new Identity(work.workerId(), work.incarnationId()), work.runId())
                .filter(row -> row.status() == RunStatus.WAITING_PUBLISH && row.fence().equals(work)).isEmpty()) {
            throw new ConflictException("The Run changed before owner-side Git I/O");
        }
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
            PublishExecution execution,
            List<RunRepositoryWorkspace> repositories,
            Map<String, String> commitShas,
            RunPublishStatus prStatus,
            PrResult pr
    ) {
        UUID runId = execution.runId;
        for (RunRepositoryWorkspace repository : repositories) {
            Optional<RunRepositoryEntity> existing = Optional
                    .ofNullable(runRepositoryRepository.findByRunIdAndAlias(runId, repository.alias()))
                    .flatMap((value) -> value);
            String commitSha = commitShas.getOrDefault(repository.alias(),
                    existing.map(RunRepositoryEntity::getPublishCommitSha).orElse(null));
            Consumer<PublishPipelineTxService> saveReceipt = tx -> runRepositoryRepository.updatePublishState(
                    runId,
                    repository.alias(),
                    RunPublishStatus.SUCCEEDED,
                    RunPublishStatus.SUCCEEDED,
                    prStatus,
                    commitSha,
                    pr == null ? existing.map(RunRepositoryEntity::getPrUrl).orElse(null) : pr.url(),
                    pr == null ? existing.map(RunRepositoryEntity::getPrNumber).orElse(null) : pr.number()
            );
            try {
                execution.record(saveReceipt);
            } catch (ConflictException moved) {
                if (execution.owned() && pr != null) {
                    publishPipelineTxService.recordPrDuringOperatorStop(execution.fence, repository.alias(),
                            commitSha, pr.url(), pr.number());
                }
                throw moved;
            }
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
        List<RunRepositoryWorkspace> repositories = runRepositoryWorkspaceService.repositoriesForRun(run);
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
            if (pushStatus == RunPublishStatus.SKIPPED && publishStatus == RunPublishStatus.SUCCEEDED) {
                continue;
            }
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
                    new CallScope(run.getId(), run.getProjectId(), providerConfig.getName()),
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

    // If SCM is unavailable, keep tracking the existing PR on retry.
    private PrState fetchExistingPrState(RunEntity run, String prUrl) {
        try {
            PrCoordinates coordinates = scmPrService.parsePrUrl(prUrl);
            ScmProviderConfig providerConfig = resolveRunScmProvider(run);
            String token = TextUtil.trimToNull(providerConfig.getApiToken());
            if (token == null) {
                return null;
            }
            String provider = scmProviderRegistry.normalizeScmProvider(providerConfig.getScmProvider());
            String apiBaseUrl = scmProviderRegistry.normalizeScmApiBaseUrl(provider, providerConfig.getApiBaseUrl());
            if (apiBaseUrl == null || apiBaseUrl.isBlank()) {
                return null;
            }
            return scmPrService.fetchPrState(coordinates, token, provider, apiBaseUrl, providerConfig.getUsername());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception ex) {
            return null;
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
        return scmProviderConfigReader.getRequired(project.getScmProviderId());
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
        return buildPushCommand(run, runRepositoryWorkspaceService.repositoriesForRun(run).getFirst(), pushArgs);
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
                            Math.max(10, gitOperationProperties.getTimeoutSeconds()),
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

    private final class PublishExecution {
        private final UUID runId;
        private RunWork fence;

        private PublishExecution(UUID runId, RunWork fence) {
            this.runId = runId;
            this.fence = fence;
        }

        private boolean owned() {
            return fence != null;
        }

        private void record(Consumer<PublishPipelineTxService> update) {
            if (!owned()) {
                update.accept(publishPipelineTxService);
                return;
            }
            var current = publishPipelineTxService.applyOwnedPublishStep(fence, update);
            fence = new RunWork(runId, fence.workerId(), fence.incarnationId(), current.getResourceVersion(),
                    fence.nodeId(), fence.attemptId());
        }

        private void requireCurrent() {
            if (owned()) {
                requireCurrentPush(fence);
            }
        }
    }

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
