package ru.hgd.sdlc.application.execution;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.RunChangeRecorder;
import ru.hgd.sdlc.application.execution.port.out.RunPrMergeTransitions;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository.PushIntent;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunPrObservationIdentity;
import ru.hgd.sdlc.application.execution.support.RunStatusChangeLock;
import ru.hgd.sdlc.application.execution.result.RunPrStateView;
import ru.hgd.sdlc.application.webhook.port.in.NotificationDispatch;
import ru.hgd.sdlc.application.scheduling.WorkerSchedulerFence;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.RunStopReason;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

@Service
public class PublishPipelineTxService implements RunPrMergeTransitions {
    private static final Logger log = LoggerFactory.getLogger(PublishPipelineTxService.class);

    private final ExecutionRunRepository runRepository;
    private final ExecutionRunScheduleRepository runScheduleRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionAuditEventRepository auditEventRepository;
    private final RunRepositoryRepository runRepositoryRepository;
    private final JsonPayloads jsonPayloads;
    private final NotificationDispatch hookDispatcher;
    private final RunWorkerQueueRepository workerQueue;
    private final RunChangeRecorder changes;

    public PublishPipelineTxService(
            ExecutionRunRepository runRepository,
            ExecutionRunScheduleRepository runScheduleRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            ExecutionAuditEventRepository auditEventRepository,
            RunRepositoryRepository runRepositoryRepository,
            JsonPayloads jsonPayloads,
            NotificationDispatch hookDispatcher,
            RunWorkerQueueRepository workerQueue,
            RunChangeRecorder changes
    ) {
        this.runRepository = runRepository;
        this.runScheduleRepository = runScheduleRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.auditEventRepository = auditEventRepository;
        this.runRepositoryRepository = runRepositoryRepository;
        this.jsonPayloads = jsonPayloads;
        this.hookDispatcher = hookDispatcher;
        this.workerQueue = workerQueue;
        this.changes = changes;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity markRunWaitingPublish(UUID runId, UUID executionId, String nodeId) {
        RunEntity run = lockRun(runId);
        if (run.getStatus().isStoppingOrCancelled()) {
            return run;
        }
        NodeExecutionEntity execution = getNodeExecution(runId, executionId);
        execution.setStatus(NodeExecutionStatus.SUCCEEDED);
        execution.setFinishedAt(Instant.now());
        nodeExecutionRepository.save(execution);
        appendAuditInternal(
                runId,
                executionId,
                null,
                "node_execution_succeeded",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf("node_id", nodeId, "node_kind", execution.getNodeKind())
        );
        run.setStatus(RunStatus.WAITING_PUBLISH);
        run.setPublishStatus(RunPublishStatus.PENDING);
        run.setPublishErrorStep(null);
        run.setErrorCode(null);
        run.setErrorMessage(null);
        run.setFinishedAt(null);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        appendAuditInternal(
                runId,
                executionId,
                null,
                "run_waiting_publish",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf(
                        "publish_mode", run.getPublishMode() == null ? null : run.getPublishMode().name().toLowerCase(Locale.ROOT),
                        "work_branch", run.getWorkBranch()
                )
        );
        return run;
    }

    /** Persists the publish handoff under the owner lock held by the terminal attempt transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void queueOwnedTerminalPublish(RunWork work, UUID executionId) {
        markRunWaitingPublish(work.runId(), executionId, work.nodeId());
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity markPublishRunning(UUID runId) {
        RunEntity run = lockRun(runId);
        if (run.getStatus().isStoppingOrCancelled() || run.getStatus() == RunStatus.COMPLETED) {
            return run;
        }
        run.setStatus(RunStatus.WAITING_PUBLISH);
        run.setPublishStatus(RunPublishStatus.RUNNING);
        run.setPublishErrorStep(null);
        run.setErrorCode(null);
        run.setErrorMessage(null);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        appendAuditInternal(runId, null, null, "publish_started", ActorType.SYSTEM, "runtime",
                jsonPayloads.mapOf("publish_mode", run.getPublishMode() == null ? null : run.getPublishMode().name().toLowerCase(Locale.ROOT)));
        return run;
    }

    /** @param repositoryAlias репозиторий, в котором создан коммит с этим хешем */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity markPublishCommitSucceeded(UUID runId, String repositoryAlias, String publishCommitSha) {
        RunEntity run = lockRun(runId);
        if (run.getStatus().isStoppingOrCancelled()) {
            return run;
        }
        run.setPublishStatus(RunPublishStatus.RUNNING);
        runRepository.save(run);
        appendAuditInternal(
                runId,
                null,
                null,
                "publish_commit_succeeded",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf(
                        "publish_commit_sha", TextUtil.trimToNull(publishCommitSha),
                        "repository_alias", repositoryAlias
                )
        );
        return run;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity markPublishCommitSkipped(UUID runId, String reason) {
        RunEntity run = lockRun(runId);
        if (run.getStatus().isStoppingOrCancelled()) {
            return run;
        }
        run.setPublishStatus(RunPublishStatus.RUNNING);
        runRepository.save(run);
        appendAuditInternal(
                runId,
                null,
                null,
                "publish_commit_skipped",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf("reason", TextUtil.trimToNull(reason))
        );
        return run;
    }

    /** @param repositoryAliases репозитории, ветка которых отправлена */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity markPublishPushSucceeded(UUID runId, List<String> repositoryAliases) {
        RunEntity run = lockRun(runId);
        if (run.getStatus().isStoppingOrCancelled()) {
            return run;
        }
        run.setPublishStatus(RunPublishStatus.RUNNING);
        runRepository.save(run);
        appendAuditInternal(runId, null, null, "publish_push_succeeded", ActorType.SYSTEM, "runtime",
                jsonPayloads.mapOf("work_branch", run.getWorkBranch(), "repositories", repositoryAliases));
        return run;
    }

    /** @param repositoryAlias репозиторий, в котором открыт этот pull request */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity markPublishPrSucceeded(UUID runId, String repositoryAlias, String prUrl, Integer prNumber) {
        RunEntity run = lockRun(runId);
        if (run.getStatus().isStoppingOrCancelled()) {
            return run;
        }
        run.setPublishStatus(RunPublishStatus.RUNNING);
        runRepository.save(run);
        appendAuditInternal(
                runId,
                null,
                null,
                "publish_pr_succeeded",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf(
                        "pr_url", TextUtil.trimToNull(prUrl),
                        "pr_number", prNumber,
                        "repository_alias", repositoryAlias
                )
        );
        return run;
    }

    /**
     * PR-группа (1 или N репозиториев) открыта, publish успешен: мёрдж выполняют люди в
     * SCM-хосте, ран ждёт в AWAITING_MERGE; шедулер {@code RunPrStateService} завершит его
     * (COMPLETED), когда все PR группы будут смёрджены.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity markPublishAwaitingMerge(UUID runId) {
        RunEntity run = lockRun(runId);
        if (run.getStatus().isStoppingOrCancelled()) {
            return run;
        }
        run.setStatus(RunStatus.AWAITING_MERGE);
        run.setPublishStatus(RunPublishStatus.SUCCEEDED);
        run.setPublishErrorStep(null);
        run.setErrorCode(null);
        run.setErrorMessage(null);
        run.setFinishedAt(null);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        appendAuditInternal(runId, null, null, "publish_awaiting_pr_merge", ActorType.SYSTEM, "runtime",
                jsonPayloads.mapOf(
                        "publish_mode", "pr",
                        "merge_hint", "merge all PRs of the group in the SCM host; the run completes automatically once every PR is merged"
                ));
        return run;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity markPublishFailed(UUID runId, String step, String errorCode, String errorMessage) {
        RunEntity run = lockRun(runId);
        if (run.getStatus().isStoppingOrCancelled()) {
            return run;
        }
        return recordPublishFailure(run, step, errorCode, errorMessage);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean interruptOwnedPublish(RunWork work) {
        if (!workerQueue.lockForTransition(work, RunStatus.WAITING_PUBLISH)) {
            return false;
        }
        RunEntity run = runRepository.findById(work.runId())
                .orElseThrow(() -> new NotFoundException("Run not found: " + work.runId()));
        if (run.getPublishStatus() == RunPublishStatus.PENDING) {
            return true;
        }
        recordPublishFailure(run, "publish", "PUBLISH_INTERRUPTED",
                "Publish interrupted by worker restart reconciliation; retry publish manually");
        return true;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<PushIntent> reserveOwnedPush(RunWork work, String alias, String commitSha, String expectedRemoteSha) {
        if (!workerQueue.lockForTransition(work, RunStatus.WAITING_PUBLISH)) {
            return Optional.empty();
        }
        var existing = runRepositoryRepository.findPushIntent(work.runId(), alias);
        if (existing.isPresent()) {
            if (!existing.get().commitSha().equals(commitSha)) {
                throw new ConflictException("The publish commit differs from the reserved push");
            }
            return existing;
        }
        var repo = runRepositoryRepository.findByRunIdAndAlias(work.runId(), alias)
                .orElseThrow(() -> new NotFoundException("Repository is not selected for this Run: " + alias));
        if (!runRepositoryRepository.reservePush(work.runId(), alias, commitSha, expectedRemoteSha, repo.getResourceVersion())) {
            throw new ConflictException("The repository is unavailable for push");
        }
        appendAuditInternal(work.runId(), null, null, "publish_push_reserved", ActorType.SYSTEM, "runtime",
                jsonPayloads.mapOf("alias", alias, "commit_sha", commitSha, "expected_remote_sha", expectedRemoteSha));
        return Optional.of(new PushIntent(commitSha, expectedRemoteSha, RunPublishStatus.RUNNING, repo.getResourceVersion() + 1));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean finishOwnedPush(RunWork work, String alias, PushIntent intent, RunPublishStatus outcome) {
        if (outcome != RunPublishStatus.SUCCEEDED && outcome != RunPublishStatus.UNKNOWN && outcome != RunPublishStatus.FAILED) {
            throw new IllegalArgumentException("Unsupported push outcome");
        }
        boolean publishing = workerQueue.lockForTransition(work, RunStatus.WAITING_PUBLISH);
        if (!publishing && (outcome != RunPublishStatus.SUCCEEDED || lockOperatorStop(work).isEmpty())) {
            return false;
        }
        if (!runRepositoryRepository.finishPush(work.runId(), alias, intent, outcome)) {
            return false;
        }
        appendAuditInternal(work.runId(), null, null, "publish_push_reconciled", ActorType.SYSTEM, "runtime",
                jsonPayloads.mapOf("alias", alias, "commit_sha", intent.commitSha(), "status", outcome.name()));
        return publishing;
    }

    /** Commits a database-only publication step together with its owner guard. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity applyOwnedPublishStep(RunWork work, Consumer<PublishPipelineTxService> update) {
        if (!workerQueue.lockForTransition(work, RunStatus.WAITING_PUBLISH)) {
            throw new ConflictException("The Run changed before the publication step");
        }
        update.accept(this);
        runRepository.flush();
        return runRepository.findById(work.runId()).orElseThrow(() -> new NotFoundException("Run not found: " + work.runId()));
    }

    /** Keeps a receipt returned by an already-started SCM request without advancing a stopping Run. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordPrDuringOperatorStop(RunWork publish, String alias, String commitSha, String prUrl, Integer prNumber) {
        var run = lockOperatorStop(publish).orElse(null);
        if (run == null) {
            return;
        }
        runRepositoryRepository.updatePublishState(run.getId(), alias, RunPublishStatus.SUCCEEDED,
                RunPublishStatus.SUCCEEDED, RunPublishStatus.SUCCEEDED, commitSha, prUrl, prNumber);
        appendAuditInternal(run.getId(), null, null, "publish_pr_observed_during_stop", ActorType.SYSTEM, publish.workerId(),
                jsonPayloads.mapOf("alias", alias, "pr_url", prUrl, "pr_number", prNumber));
    }

    private Optional<RunEntity> lockOperatorStop(RunWork publish) {
        var stopping = workerQueue.findOwnedRun(new Identity(publish.workerId(), publish.incarnationId()), publish.runId())
                .filter(run -> run.status() == RunStatus.STOPPING)
                .map(RunWorkerQueueRepository.OwnedRun::fence)
                .filter(work -> work.resourceVersion() == publish.resourceVersion() + 1
                        && Objects.equals(work.nodeId(), publish.nodeId())
                        && Objects.equals(work.attemptId(), publish.attemptId()));
        if (stopping.isEmpty() || !workerQueue.lockForTransition(stopping.orElseThrow(), RunStatus.STOPPING)) {
            return Optional.empty();
        }
        return runRepository.findById(publish.runId())
                .filter(run -> RunStopReason.WORKER_OPERATOR_SHUTDOWN.name().equals(run.getErrorCode()));
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean observeOwnedMerge(RunWork work, List<RunPrStateView> observations) {
        WorkerSchedulerFence.guardTransaction();
        if (!workerQueue.lockForTransition(work, RunStatus.AWAITING_MERGE)) {
            return false;
        }
        var repositories = runRepositoryRepository.findByRunIdOrderBySelectionOrderAscAliasAsc(work.runId());
        if (!RunPrObservationIdentity.matches(repositories, observations)) {
            return false;
        }
        changes.recordPullRequests(work.runId(), observations);
        if (observations.isEmpty() || observations.stream().anyMatch(RunPrStateView::unavailable)) {
            return true;
        }
        if (observations.stream().allMatch(state -> Boolean.TRUE.equals(state.merged()))) {
            markPublishCompleted(work.runId(), "publish_pr_group_merged", Map.of("repositories", observations.size()));
            return true;
        }
        List<String> rejectedAliases = observations.stream()
                .filter(state -> Boolean.TRUE.equals(state.closed()) && !Boolean.TRUE.equals(state.merged()))
                .map(RunPrStateView::alias)
                .toList();
        if (!rejectedAliases.isEmpty()) {
            markPublishPrRejected(work.runId(), rejectedAliases, observations.size());
        }
        return true;
    }

    private RunEntity recordPublishFailure(RunEntity run, String step, String errorCode, String errorMessage) {
        run.setStatus(RunStatus.PUBLISH_FAILED);
        run.setPublishStatus(RunPublishStatus.FAILED);
        String normalizedStep = TextUtil.trimToNull(step);
        run.setPublishErrorStep(normalizedStep);
        run.setErrorCode(TextUtil.trimToNull(errorCode) == null ? "PUBLISH_FAILED" : TextUtil.trimToNull(errorCode));
        run.setErrorMessage(TextUtil.trimToNull(errorMessage));
        run.setFinishedAt(null);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        appendAuditInternal(
                run.getId(),
                null,
                null,
                "publish_failed",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf(
                        "step", normalizedStep,
                        "error_code", run.getErrorCode(),
                        "error_message", run.getErrorMessage()
                )
        );
        return run;
    }

    /**
     * PR-группа распалась: человек закрыл PR(ы) группы без мёрджа — мёрджа больше не будет,
     * ран покидает AWAITING_MERGE и уходит в PUBLISH_FAILED (причина {@code publish_pr_group_rejected}
     * и {@code publish_failed} — одной транзакцией, по образцу markPublishCompleted с cause).
     * Отклонённые репо-строки получают pr_status=FAILED, чтобы в UI было видно, чей PR отвергнут.
     * Retry-publish доступен сразу: RunPublishService не переиспользует закрытый без мёрджа PR
     * и откроет свежий по живой work-ветке.
     */
    public RunEntity markPublishPrRejected(UUID runId, List<String> rejectedAliases, int totalRepositories) {
        RunEntity run = lockRun(runId);
        // Строгий гард: метод зовёт только шедулер RunPrStateService для AWAITING_MERGE-рана;
        // любой другой статус (включая конкурентный cancel/complete) молчит — как CANCELLED-гард
        // markPublishCompleted, но без записи события-причины
        if (run.getStatus() != RunStatus.AWAITING_MERGE) {
            return run;
        }
        List<String> aliases = rejectedAliases == null ? List.of() : rejectedAliases.stream().filter(Objects::nonNull).toList();
        String errorCode = "PR_CLOSED_WITHOUT_MERGE";
        String errorMessage = "Pull request closed without merge: " + String.join(", ", aliases);
        appendAuditInternal(
                runId,
                null,
                null,
                "publish_pr_group_rejected",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf(
                        "rejected_repositories", aliases,
                        "repositories", totalRepositories,
                        "merge_hint", "pull request was closed without merge; retry publish opens a fresh pull request from the work branch",
                        "error_code", errorCode,
                        "error_message", errorMessage
                )
        );
        markRejectedRepositories(runId, aliases);
        run.setStatus(RunStatus.PUBLISH_FAILED);
        run.setPublishStatus(RunPublishStatus.FAILED);
        run.setPublishErrorStep("merge");
        run.setErrorCode(errorCode);
        run.setErrorMessage(errorMessage);
        run.setFinishedAt(null);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        appendAuditInternal(
                runId,
                null,
                null,
                "publish_failed",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf(
                        "step", "merge",
                        "error_code", run.getErrorCode(),
                        "error_message", errorMessage
                )
        );
        return run;
    }

    /** pr_status=FAILED у отклонённых репо-строк (остальные стадии и PR-атрибуты не трогаем). */
    private void markRejectedRepositories(UUID runId, List<String> rejectedAliases) {
        for (String alias : rejectedAliases) {
            runRepositoryRepository.findByRunIdAndAlias(runId, alias).ifPresent((repository) ->
                    runRepositoryRepository.updatePublishState(
                            runId,
                            alias,
                            repository.getPublishStatus() == null ? RunPublishStatus.SUCCEEDED : repository.getPublishStatus(),
                            repository.getPushStatus(),
                            RunPublishStatus.FAILED,
                            repository.getPublishCommitSha(),
                            repository.getPrUrl(),
                            repository.getPrNumber()
                    ));
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity markPublishCompleted(UUID runId) {
        return markPublishCompleted(runId, null, null);
    }

    /**
     * Завершение publish-пайплайна с событием-причиной (например {@code publish_pr_group_merged}):
     * причина пишется в той же транзакции ДО {@code run_completed} — аудит сохраняет порядок
     * «сначала причина, потом завершение», и событие не теряется при сбое между коммитами.
     * CANCELLED-гард закрывает и событие, и завершение (конкурентный cancel из awaiting_merge).
     */
    private RunEntity markPublishCompleted(UUID runId, String causeEventType, Object causePayload) {
        RunEntity run = lockRun(runId);
        if (run.getStatus().isStoppingOrCancelled()) {
            return run;
        }
        if (causeEventType != null) {
            appendAuditInternal(runId, null, null, causeEventType, ActorType.SYSTEM, "runtime", causePayload);
        }
        run.setStatus(RunStatus.COMPLETED);
        run.setPublishStatus(RunPublishStatus.SUCCEEDED);
        run.setPublishErrorStep(null);
        run.setErrorCode(null);
        run.setErrorMessage(null);
        run.setFinishedAt(Instant.now());
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        hookDispatcher.dispatch(runId, WebhookEvent.PUBLISH_COMPLETED);
        appendAuditInternal(runId, null, null, AuditEvent.RUN_COMPLETED, ActorType.SYSTEM, "runtime",
                jsonPayloads.mapOf("terminal_status", RunStatus.COMPLETED.name().toLowerCase(Locale.ROOT)));
        return run;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void appendPublishAuditEvent(UUID runId, String eventType, Object payload) {
        appendAuditInternal(
                runId,
                null,
                null,
                eventType,
                ActorType.SYSTEM,
                "runtime",
                payload
        );
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity resetOwnedPublishForRetry(RunWork work, String actorId) {
        var run = runRepository.findById(work.runId())
                .orElseThrow(() -> new NotFoundException("Run not found: " + work.runId()));
        RunStatus status = run.getStatus();
        if (status != RunStatus.PUBLISH_FAILED && status != RunStatus.WAITING_PUBLISH) {
            throw new ConflictException("Retry publish is allowed only for PUBLISH_FAILED or WAITING_PUBLISH runs");
        }
        if (!workerQueue.lockForTransition(work, status)) {
            throw new ConflictException("The Run changed before publish retry");
        }
        if (run.getClearedAt() != null) {
            throw new ConflictException("Run workspace was cleaned: run continuation is unavailable, restart the whole flow instead");
        }
        if (status == RunStatus.WAITING_PUBLISH) {
            if (run.getPublishStatus() == RunPublishStatus.PENDING) return run;
            throw new ConflictException("Publication is already running");
        }
        return resetPublishForRetry(work.runId(), actorId);
    }

    private RunEntity resetPublishForRetry(UUID runId, String actorId) {
        RunEntity run = lockRun(runId);
        if (run.getStatus() != RunStatus.PUBLISH_FAILED && run.getStatus() != RunStatus.WAITING_PUBLISH) {
            return run;
        }
        String failedStep = run.getPublishErrorStep();
        boolean enteringWaitingPublish = run.getStatus() == RunStatus.PUBLISH_FAILED;
        run.setStatus(RunStatus.WAITING_PUBLISH);
        run.setPublishStatus(RunPublishStatus.PENDING);
        run.setPublishErrorStep(null);
        run.setErrorCode(null);
        run.setErrorMessage(null);
        run.setFinishedAt(null);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        appendAuditInternal(
                runId,
                null,
                null,
                "publish_retry_requested",
                ActorType.HUMAN,
                TextUtil.trimToNull(actorId) == null ? "runtime" : TextUtil.trimToNull(actorId),
                jsonPayloads.mapOf("failed_step", failedStep)
        );
        if (enteringWaitingPublish) {
            hookDispatcher.dispatch(runId, WebhookEvent.WAITING_PUBLISH);
        }
        return run;
    }

    private AuditEventEntity appendAuditInternal(
            UUID runId,
            UUID nodeExecutionId,
            UUID gateId,
            String eventType,
            ActorType actorType,
            String actorId,
            Object payload
    ) {
        AuditEventEntity event = AuditEventEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeExecutionId(nodeExecutionId)
                .gateId(gateId)
                .eventType(eventType)
                .eventTime(Instant.now())
                .actorType(actorType)
                .actorId(actorId)
                .payloadJson(payload == null ? null : jsonPayloads.toJson(payload))
                .build();
        AuditEventEntity saved = auditEventRepository.save(event);
        logAuditEvent(saved);
        WebhookEvent.fromAuditEvent(eventType)
                .ifPresent(webhookEvent -> hookDispatcher.dispatch(runId, webhookEvent));
        return saved;
    }

    private void syncScheduleLastRunStatus(RunEntity run) {
        UUID scheduleId = run.getScheduleId();
        if (scheduleId == null || run.getId() == null || run.getStatus() == null) {
            return;
        }
        runScheduleRepository.updateLastRunStatusIfLastRunMatches(
                scheduleId,
                run.getId(),
                run.getStatus().name().toLowerCase(Locale.ROOT),
                Instant.now()
        );
    }

    private void logAuditEvent(AuditEventEntity event) {
        log.info(
                "runtime_event seq={} run_id={} event_type={} actor_type={} actor_id={} node_execution_id={} gate_id={} payload={}",
                event.getSequenceNo(),
                event.getRunId(),
                event.getEventType(),
                event.getActorType().name().toLowerCase(Locale.ROOT),
                event.getActorId(),
                event.getNodeExecutionId(),
                event.getGateId(),
                event.getPayloadJson() == null ? "{}" : TextUtil.truncate(event.getPayloadJson(), 16000)
        );
    }

    private RunEntity lockRun(UUID runId) {
        return RunStatusChangeLock.lock(runRepository, runScheduleRepository, runId);
    }

    private NodeExecutionEntity getNodeExecution(UUID runId, UUID executionId) {
        return nodeExecutionRepository.findByIdAndRunId(executionId, runId)
                .orElseThrow(() -> new NotFoundException("Node execution not found: " + executionId));
    }
}
