package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.config.RuntimeRetryProperties;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.result.CleanupWorkspaceResult;
import ru.hgd.sdlc.application.execution.support.DebugWorkerEpochService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunStartFailure;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
@RequiredArgsConstructor
public class RunLifecycleService {
    private static final Logger log = LoggerFactory.getLogger(RunLifecycleService.class);

    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final RunStateTxService runStateTxService;
    private final AuditTxService auditTxService;
    private final LegacyRunStepService runStepService;
    private final ClockPort clockPort;
    private final IdentityPort identityPort;
    private final RunPublishService runPublishService;
    private final JsonPayloads jsonPayloads;
    private final RunWorkspaceBootstrap runWorkspaceBootstrap;
    private final RevisitWorkspaceService revisitWorkspaceService;
    private final AuthorizationService authorizationService;
    private final ru.hgd.sdlc.application.externalgate.service.ExternalGateBindingService externalGateBindingService;
    private final AcpProcessLifecyclePort acpProcessLifecyclePort;
    private final RuntimeRetryProperties runtimeRetryProperties;
    private final RunWorkspaceCleanupService runWorkspaceCleanupService;
    private final RunWorkflowLockService runWorkflowLockService;
    private final DebugWorkerEpochService workerEpochs;
    private final RunCreationPreparationService runCreationPreparation;
    private final RuntimeStartupAdmission startupAdmission;
    private final Set<UUID> activeStarts = ConcurrentHashMap.newKeySet();
    private ExecutionAuditEventRepository continuationAudits;
    private RunRepositoryRepository continuationRepositories;
    private DebugContinuationTxService continuationTx;
    private ObjectProvider<OwnedRunStopService> ownedStops;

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

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public PreparedRunCreation prepareRun(CreateRunCommand command, User user) {
        return runCreationPreparation.prepareRun(command, user);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public PreparedRunCreation prepareBenchmarkRun(CreateRunCommand command, Identity owner) {
        return runCreationPreparation.prepareBenchmarkRun(command, owner);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void startRun(UUID runId) {
        if (runWorkflowLockService.withLock(runId, () -> prepareStartLocked(getRunEntity(runId)))) {
            executePreparedRun(runId);
        }
    }

    private boolean prepareStartLocked(RunEntity run) {
        startupAdmission.requireReady();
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
