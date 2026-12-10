package ru.hgd.sdlc.application.execution.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerWorkspaceWriter;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerLifecycle;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerTakeover;
import ru.hgd.sdlc.application.execution.command.PurgeRunsBeforeCommand;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCommandUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionApproveUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCancelUseCase;
import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.application.execution.command.CompleteTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.application.execution.command.StartTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.SubmitInputCommand;
import ru.hgd.sdlc.application.execution.command.RunModelPreflightCommand;
import ru.hgd.sdlc.application.execution.result.AcceptedGateReply;
import ru.hgd.sdlc.application.execution.result.GateActionResult;
import ru.hgd.sdlc.application.execution.result.TakeoverResult;
import ru.hgd.sdlc.application.execution.command.GateAskCommand;
import ru.hgd.sdlc.application.execution.result.GateAskResult;
import ru.hgd.sdlc.application.execution.result.GateAskStreamEvent;
import ru.hgd.sdlc.application.execution.result.GateChatMessageView;
import ru.hgd.sdlc.application.execution.result.GateChatModelStateResult;
import ru.hgd.sdlc.application.execution.result.PurgeRunsBeforeResult;
import ru.hgd.sdlc.application.execution.result.SaveRunFileResult;
import ru.hgd.sdlc.application.execution.result.RunModelPreflightResult;
import ru.hgd.sdlc.application.execution.result.FailureSnapshotResult;
import ru.hgd.sdlc.application.execution.result.CaptureFailureSnapshotOutcome;
import ru.hgd.sdlc.application.execution.port.in.ExecutionInputUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionReworkUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionStartUseCase;
import ru.hgd.sdlc.application.execution.port.in.RunModelPreflightUseCase;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.application.execution.support.DebugWorkerEpochService;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

@Service
public class RuntimeCommandService implements
        ExecutionCommandUseCase,
        ExecutionStartUseCase,
        ExecutionCancelUseCase,
        ExecutionInputUseCase,
        ExecutionApproveUseCase,
        ExecutionReworkUseCase {
    private static final Logger log = LoggerFactory.getLogger(RuntimeCommandService.class);

    private final RunLifecycleService runLifecycleService;
    private final RunStepService runStepService;
    private final GateDecisionService gateDecisionService;
    private final RunPublishService runPublishService;
    private final GateAskService gateAskService;
    private final RunCleanupService runCleanupService;
    private final TaskExecutor taskExecutor;
    private ru.hgd.sdlc.application.benchmark.BenchmarkWorkDispatcher benchmarkWork;

    @org.springframework.beans.factory.annotation.Autowired
    void setBenchmarkWork(ru.hgd.sdlc.application.benchmark.BenchmarkWorkDispatcher benchmarkWork) {
        this.benchmarkWork = benchmarkWork;
    }

    private void executeRunTask(UUID runId, Runnable task) {
        boolean benchmark = runs != null && runs.findById(runId)
                .map(run -> run.getLaunchSource() == ru.hgd.sdlc.domain.execution.RunLaunchSource.BENCHMARK).orElse(false);
        if (benchmark && benchmarkWork != null) {
            if (!benchmarkWork.submit(runId, false, task)) throw new java.util.concurrent.RejectedExecutionException("Benchmark work capacity reached");
        } else taskExecutor.execute(task);
    }

    private final AuthorizationService authorizationService;
    private final RunCodeEditService runCodeEditService;
    private RunOwnerWorkspaceWriter ownerWorkspaceWriter;
    private RunOwnerLifecycle ownerLifecycle;
    private RunOwnerTakeover ownerTakeover;
    private TakeoverReplyRecovery takeoverReplyRecovery;
    private RunModelPreflightUseCase runModelPreflightUseCase;
    private FailureSnapshotService failureSnapshotService;
    private GateReviewFinalizationService gateFinalizationService;
    private ru.hgd.sdlc.application.execution.support.GateReviewPolicyService reviewPolicy;
    private ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository gates;
    private DebugWorkerEpochService workerEpochs;
    private RunWorkflowLockService workflowLocks;
    private ExecutionRunRepository runs;
    private RunStateTxService runStateTxService;
    private AiClarificationGateService clarifications;
    private AcpProcessLifecyclePort acpProcesses;

    public RuntimeCommandService(
            RunLifecycleService runLifecycleService,
            RunStepService runStepService,
            GateDecisionService gateDecisionService,
            RunPublishService runPublishService,
            GateAskService gateAskService,
            RunCleanupService runCleanupService,
            TaskExecutor taskExecutor,
            AuthorizationService authorizationService,
            RunCodeEditService runCodeEditService
    ) {
        this.runLifecycleService = runLifecycleService;
        this.runStepService = runStepService;
        this.gateDecisionService = gateDecisionService;
        this.runPublishService = runPublishService;
        this.gateAskService = gateAskService;
        this.runCleanupService = runCleanupService;
        this.taskExecutor = taskExecutor;
        this.authorizationService = authorizationService;
        this.runCodeEditService = runCodeEditService;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setRunModelPreflightUseCase(RunModelPreflightUseCase runModelPreflightUseCase) {
        this.runModelPreflightUseCase = runModelPreflightUseCase;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setFailureSnapshotService(FailureSnapshotService failureSnapshotService) {
        this.failureSnapshotService = failureSnapshotService;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setGateFinalizationService(GateReviewFinalizationService service) { this.gateFinalizationService = service; }

    @org.springframework.beans.factory.annotation.Autowired
    void setApprovalMutationPolicy(ru.hgd.sdlc.application.execution.support.GateReviewPolicyService policy,
            ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository gates) {
        this.reviewPolicy = policy;
        this.gates = gates;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setEpochCoordination(DebugWorkerEpochService workerEpochs, RunWorkflowLockService workflowLocks) {
        this.workerEpochs = workerEpochs;
        this.workflowLocks = workflowLocks;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setQueuedRunCoordination(ExecutionRunRepository runs, RunStateTxService runStateTxService) {
        this.runs = runs;
        this.runStateTxService = runStateTxService;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setClarificationCoordination(AiClarificationGateService clarifications, AcpProcessLifecyclePort acpProcesses) {
        this.clarifications = clarifications;
        this.acpProcesses = acpProcesses;
    }

    @org.springframework.context.event.EventListener
    public void onGateFinalized(GateReviewFinalizationService.Finalized event) {
        dispatchProcessRunStep(event.runId(), event.debugContinuationEpoch());
    }

    @Override
    public RunModelPreflightResult preflight(RunModelPreflightCommand command, User user) {
        return runModelPreflightUseCase.preflight(command, user);
    }

    public GateAskResult askGate(UUID gateId, String question, String selectedDiff) {
        return gateAskService.ask(gateId, question, selectedDiff, null);
    }

    public GateAskResult askGate(UUID gateId, String question, String selectedDiff, String model) {
        return gateAskService.ask(gateId, question, selectedDiff, model);
    }

    public GateAskResult askGate(UUID gateId, String question, String selectedDiff, String model, String sessionId) {
        return gateAskService.ask(gateId, question, selectedDiff, model, sessionId);
    }

    public void streamGateAsk(
            UUID gateId,
            String question,
            String selectedDiff,
            String model,
            Consumer<GateAskStreamEvent> eventConsumer
    ) {
        gateAskService.streamAsk(gateId, question, selectedDiff, model, eventConsumer);
    }

    public void streamGateAsk(
            UUID gateId,
            String question,
            String selectedDiff,
            String model,
            String sessionId,
            Consumer<GateAskStreamEvent> eventConsumer
    ) {
        gateAskService.streamAsk(gateId, question, selectedDiff, model, sessionId, eventConsumer);
    }

    @Override
    public GateAskResult askGate(UUID runId, UUID gateId, GateAskCommand command, String authorization, User actor) {
        return gateAskService.ask(runId, gateId, command, authorization, actor);
    }

    @Override
    public void streamGateAsk(UUID runId, UUID gateId, GateAskCommand command, String authorization, User actor,
            Consumer<GateAskStreamEvent> eventConsumer) {
        gateAskService.streamAsk(runId, gateId, command, authorization, actor, eventConsumer);
    }

    @Override
    public GateChatModelStateResult getGateChatModelState(UUID runId, UUID gateId, String sessionId, String authorization) {
        return gateAskService.getChatModelState(runId, gateId, sessionId, authorization);
    }

    public List<GateChatMessageView> getGateChatHistory(UUID gateId) {
        return gateAskService.getChatHistory(gateId);
    }

    public GateChatModelStateResult getGateChatModelState(UUID gateId) {
        return gateAskService.getChatModelState(gateId);
    }

    public GateChatModelStateResult getGateChatModelState(UUID gateId, String sessionId) {
        return gateAskService.getChatModelState(gateId, sessionId);
    }

    public RunEntity createRun(CreateRunCommand command, User user) {
        return runLifecycleService.createRun(command, user);
    }

    public PreparedRunCreation prepareRun(CreateRunCommand command, User user) {
        return runLifecycleService.prepareRun(command, user);
    }

    public void startRun(UUID runId) {
        runLifecycleService.startRun(runId);
    }

    public RunEntity resumeRun(UUID runId) {
        return runLifecycleService.resumeRun(runId);
    }

    @Override
    public RunEntity resumeRun(UUID runId, User user, String authorization) {
        var before = authorizationService.requireRunOperate(runId, user);
        if (ownerLifecycle == null) {
            return resumeRun(runId);
        }
        return observeOwnerTransition(before, user, Set.of(RunStatus.QUEUED, RunStatus.RUNNING),
                () -> ownerLifecycle.resume(runId, before.getResourceVersion(), authorization));
    }

    @Override
    public void validateOwnedResume(RunWork work, User user) {
        runLifecycleService.validateOwnedResume(work, user);
    }

    public RunEntity cancelRun(UUID runId, User user) {
        return runLifecycleService.cancelRun(runId, user);
    }

    @Override
    public Optional<OperationGateway.Response<AcceptedGateReply>> acceptOwnedInput(UUID gateId,
            SubmitInputCommand command, String key, User user) {
        return gateDecisionService.acceptOwnedInput(gateId, command, key, user);
    }

    public GateActionResult submitInput(UUID gateId, SubmitInputCommand command, User user) {
        return gateDecisionService.submitInput(gateId, command, user);
    }

    @Override
    public Optional<OperationGateway.Response<AcceptedGateReply>> acceptOwnedApproval(UUID gateId,
            ApproveGateCommand command, String key, User user) {
        return gateDecisionService.acceptOwnedApproval(gateId, command, key, user);
    }

    public GateActionResult approveGate(UUID gateId, ApproveGateCommand command, User user) {
        return gateDecisionService.approveGate(gateId, command, user);
    }

    @Override
    public Optional<OperationGateway.Response<AcceptedGateReply>> acceptOwnedRework(UUID gateId,
            ReworkGateCommand command, String key, User user) {
        return gateDecisionService.acceptOwnedRework(gateId, command, key, user);
    }

    public GateActionResult requestRework(UUID gateId, ReworkGateCommand command, User user) {
        return gateDecisionService.requestRework(gateId, command, user);
    }

    public GateActionResult approveGate(UUID gateId, ApproveGateCommand command, UUID key, User user) {
        return gateDecisionService.approveGate(gateId, command, key, user);
    }

    public GateActionResult requestRework(UUID gateId, ReworkGateCommand command, UUID key, User user) {
        return gateDecisionService.requestRework(gateId, command, key, user);
    }

    public GateActionResult startTakeover(UUID gateId, StartTakeoverCommand command, User user) {
        return gateDecisionService.startTakeover(gateId, command, user);
    }

    public GateActionResult completeTakeover(UUID gateId, CompleteTakeoverCommand command, User user) {
        return gateDecisionService.completeTakeover(gateId, command, user);
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void configureOwnerTakeover(RunOwnerTakeover ownerTakeover, TakeoverReplyRecovery takeoverReplyRecovery) {
        this.ownerTakeover = ownerTakeover;
        this.takeoverReplyRecovery = takeoverReplyRecovery;
    }

    @Override
    public TakeoverResult startTakeover(UUID gateId, StartTakeoverCommand command, User user, String authorization) {
        var gate = authorizationService.requireGateRespond(gateId, user);
        if (ownerTakeover != null) {
            var request = new StartTakeoverCommand(command.expectedGateVersion(), command.comment(),
                    command.takeoverMode(), UUID.randomUUID());
            try {
                return ownerTakeover.startTakeover(gate.getRunId(), gateId, request, authorization);
            } catch (RunWorkerUnavailableException unknown) {
                return takeoverReplyRecovery.recover(gate, request.expectedGateVersion(), request.ownerRequestId(), user, null)
                        .orElseThrow(() -> unknown);
            }
        }
        return TakeoverResult.from(startTakeover(gateId, command, user));
    }

    @Override
    public TakeoverResult completeTakeover(UUID gateId, CompleteTakeoverCommand command, User user, String authorization) {
        var gate = authorizationService.requireGateRespond(gateId, user);
        if (ownerTakeover != null) {
            var request = new CompleteTakeoverCommand(command.expectedGateVersion(), command.comment(),
                    command.expectedRemoteHeadSha(), command.allowUnchangedTakeover(), command.completionMode(), UUID.randomUUID());
            try {
                return ownerTakeover.completeTakeover(gate.getRunId(), gateId, request, authorization);
            } catch (RunWorkerUnavailableException unknown) {
                return takeoverReplyRecovery.recover(gate, request.expectedGateVersion(), request.ownerRequestId(), user,
                        request.completionMode()).orElseThrow(() -> unknown);
            }
        }
        var result = completeTakeover(gateId, command, user);
        var run = result.run();
        if (run.getStatus() == RunStatus.QUEUED || run.getStatus() == RunStatus.RUNNING) {
            dispatchProcessRunStep(run.getId(), run.getDebugContinuationEpoch());
        }
        return TakeoverResult.from(result);
    }

    @Override
    public GateActionResult startOwnedTakeover(RunWork work, UUID gateId, StartTakeoverCommand command, User user) {
        authorizationService.requireGateRespond(gateId, user);
        return gateDecisionService.startOwnedTakeover(work, gateId, command, user);
    }

    @Override
    public GateActionResult completeOwnedTakeover(RunWork work, UUID gateId, CompleteTakeoverCommand command, User user) {
        authorizationService.requireGateRespond(gateId, user);
        return gateDecisionService.completeOwnedTakeover(work, gateId, command, user);
    }

    public void recoverActiveRuns() {
        runLifecycleService.recoverActiveRuns();
        gateFinalizationService.recoverPendingOutcomes();
    }

    public RunEntity recoverCrashedRun(UUID runId, User user) {
        RunEntity run = runLifecycleService.recoverCrashedRun(runId, user);
        dispatchProcessRunStep(runId);
        return run;
    }

    @Override
    public RunEntity recoverCrashedRun(UUID runId, User user, String authorization) {
        var before = authorizationService.requireRunOperate(runId, user);
        if (ownerLifecycle == null) {
            return recoverCrashedRun(runId, user);
        }
        if (before.getStatus() != RunStatus.CRASHED) {
            throw new ConflictException("Recovery is allowed only for crashed runs");
        }
        return observeOwnerTransition(before, user, Set.of(RunStatus.QUEUED, RunStatus.RUNNING),
                () -> ownerLifecycle.recover(runId, before.getResourceVersion(), authorization));
    }

    public PurgeRunsBeforeResult purgeRunsBefore(PurgeRunsBeforeCommand command) {
        return runCleanupService.purgeRunsBefore(command);
    }

    public void processRunStep(UUID runId) {
        runStepService.processRunStep(runId);
    }

    public RunEntity retryRun(UUID runId, User user) {
        return runLifecycleService.retryRun(runId, user);
    }

    @Override
    public RunEntity retryRunAndDispatch(UUID runId, User user, String authorization) {
        var before = authorizationService.requireRunOperate(runId, user);
        if (ownerLifecycle == null) {
            var run = retryRun(runId, user);
            dispatchProcessRunStep(runId);
            return run;
        }
        if (before.getStatus() != RunStatus.FAILED) {
            throw new ConflictException("Retry is allowed only for failed runs");
        }
        return observeOwnerTransition(before, user, Set.of(RunStatus.QUEUED, RunStatus.RUNNING),
                () -> ownerLifecycle.retry(runId, before.getResourceVersion(), authorization));
    }

    private RunEntity observeOwnerTransition(RunEntity before, User user, Set<RunStatus> acceptedStatuses, Runnable send) {
        UUID runId = before.getId();
        try {
            send.run();
        } catch (RunWorkerUnavailableException unknown) {
            var current = authorizationService.requireRunOperate(runId, user);
            if (current.getResourceVersion() > before.getResourceVersion()
                    && current.getStatus() != before.getStatus() && acceptedStatuses.contains(current.getStatus())) {
                return current;
            }
            throw unknown;
        }
        return authorizationService.requireRunOperate(runId, user);
    }

    @Override
    public RunEntity retryOwnedRun(RunWork work, User user) {
        authorizationService.requireRunOperate(work.runId(), user);
        return runLifecycleService.retryOwnedRun(work, user);
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOwnerLifecycle(RunOwnerLifecycle ownerLifecycle) {
        this.ownerLifecycle = ownerLifecycle;
    }

    public RunEntity retryPublish(UUID runId, User user) {
        return runPublishService.retryPublish(runId, user == null ? "system" : user.getUsername());
    }

    @Override
    public RunEntity retryPublish(UUID runId, User user, String authorization) {
        var before = authorizationService.requireRunOperate(runId, user);
        if (ownerLifecycle == null) {
            return retryPublish(runId, user);
        }
        if (before.getStatus() == RunStatus.COMPLETED) {
            return before;
        }
        return observeOwnerTransition(before, user, Set.of(RunStatus.WAITING_PUBLISH, RunStatus.AWAITING_MERGE, RunStatus.COMPLETED),
                () -> ownerLifecycle.retryPublish(runId, before.getResourceVersion(), authorization));
    }

    @Override
    public RunEntity retryOwnedPublish(RunWork work, User user) {
        authorizationService.requireRunOperate(work.runId(), user);
        return runPublishService.retryOwnedPublish(work, user.getUsername());
    }

    @Override
    public CaptureFailureSnapshotOutcome captureFailureSnapshot(UUID runId, String requestKey, User user, String authorization) {
        return failureSnapshotService.capture(runId, requestKey, user == null ? "system" : user.getUsername(), authorization);
    }

    @Override
    public FailureSnapshotResult retryFailureSnapshotPush(UUID runId, UUID operationId, User user, String authorization) {
        return failureSnapshotService.retryPush(runId, operationId, user == null ? "system" : user.getUsername(), authorization);
    }

    @Override
    public boolean canAcceptStart() {
        if (taskExecutor instanceof org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor pool) {
            var executor = pool.getThreadPoolExecutor();
            return !executor.isShutdown() && (executor.getQueue().remainingCapacity() > 0
                    || executor.getPoolSize() < executor.getMaximumPoolSize());
        }
        return true;
    }

    public void onWorkerWake(UUID runId) {
        RunStatus status = runs.findById(runId).map(RunEntity::getStatus).orElse(null);
        // Each dispatch path rechecks eligibility under the workflow lock before submitting.
        if (status == RunStatus.CREATED) {
            dispatchStartRun(runId);
        } else if (status == RunStatus.QUEUED) {
            tryDispatchQueuedRunStep(runId);
        }
    }

    public void dispatchStartRun(UUID runId) {
        if (workflowLocks != null && workerEpochs != null) {
            workflowLocks.withLock(runId, () -> {
                if (!workerEpochs.isQuiescent(runId)) return;
                if (runs != null && runs.findById(runId).map(run -> run.getStatus() != RunStatus.CREATED).orElse(true)) return;
                long epoch = workerEpochs.currentEpoch(runId);
                workerEpochs.register(runId);
                try {
                    executeRunTask(runId, () -> {
                        try {
                            if (workerEpochs.isCurrent(runId, epoch)) startRun(runId);
                        } catch (Exception ex) {
                            log.error("async_run_failed operation=start_run run_id={}", runId, ex);
                        } finally {
                            workerEpochs.complete(runId);
                        }
                    });
                } catch (RuntimeException ex) {
                    workerEpochs.complete(runId);
                    runLifecycleService.recordRejectedStart(runId, ex);
                    throw ex;
                }
            });
            return;
        }
        try {
            executeRunTask(runId, () -> {
                try {
                    startRun(runId);
                } catch (Exception ex) {
                    log.error("async_run_failed operation=start_run run_id={}", runId, ex);
                }
            });
        } catch (RuntimeException ex) {
            runLifecycleService.recordRejectedStart(runId, ex);
            throw ex;
        }
    }

    public void dispatchProcessRunStep(UUID runId) {
        if (workflowLocks == null || workerEpochs == null) {
            dispatchProcessRunStepLegacy(runId);
            return;
        }
        workflowLocks.withLock(runId, () -> dispatchProcessRunStepLocked(runId, workerEpochs.currentEpoch(runId)));
    }

    public void dispatchProcessRunStep(UUID runId, long capturedEpoch) {
        if (workflowLocks == null || workerEpochs == null) {
            dispatchProcessRunStepLegacy(runId);
            return;
        }
        workflowLocks.withLock(runId, () -> {
            if (runs == null) {
                dispatchProcessRunStepLocked(runId, capturedEpoch);
                return;
            }
            RunEntity run = runs.findById(runId).orElse(null);
            // A scheduler may already have started this continuation before its gate callback arrives.
            if (run != null) dispatchQueuedRunStepLocked(run, capturedEpoch);
        });
    }

    /** Reports executor acceptance for a committed continuation without scheduling a second live worker. */
    public boolean tryDispatchContinuationStep(UUID runId, long capturedEpoch) {
        return workflowLocks.withLock(runId, () -> {
            if (!workerEpochs.isCurrent(runId, capturedEpoch) || !workerEpochs.isQuiescent(runId)) return false;
            return dispatchProcessRunStepLocked(runId, capturedEpoch);
        });
    }

    private boolean dispatchProcessRunStepLocked(UUID runId, long capturedEpoch) {
        if (!workerEpochs.isCurrent(runId, capturedEpoch)) return false;
        if (runs != null) {
            RunEntity run = runs.findById(runId).orElse(null);
            if (run == null) return false;
            if (run.getStatus() == RunStatus.QUEUED) return dispatchQueuedRunStepLocked(run, capturedEpoch);
        }
        workerEpochs.register(runId);
        try {
            executeRunTask(runId, () -> {
                try {
                    if (workerEpochs.isCurrent(runId, capturedEpoch)) processRunStep(runId);
                } catch (Exception ex) {
                    log.error("async_run_failed operation=process_run_step run_id={}", runId, ex);
                } finally {
                    workerEpochs.complete(runId);
                }
            });
            return true;
        } catch (RejectedExecutionException ex) {
            workerEpochs.complete(runId);
            if (runs != null && runStateTxService != null && runs.findById(runId)
                    .map(run -> run.getLaunchSource() == ru.hgd.sdlc.domain.execution.RunLaunchSource.BENCHMARK).orElse(false)) {
                runStateTxService.markRunQueued(runId, "executor_capacity");
            }
            log.warn("async_run_dispatch_rejected operation=process_run_step run_id={} "
                    + "error_code=task_submission_rejected error_category={}", runId, ex.getClass().getSimpleName());
            return false;
        } catch (RuntimeException ex) {
            workerEpochs.complete(runId);
            throw ex;
        }
    }

    /** Enqueue without changing durable state; only the worker may claim QUEUED -> RUNNING. */
    public boolean tryDispatchQueuedRunStep(UUID runId) {
        return workflowLocks.withLock(runId, () -> {
            RunEntity run = runs.findById(runId).orElse(null);
            return run != null && dispatchQueuedRunStepLocked(run, run.getDebugContinuationEpoch());
        });
    }

    private boolean dispatchQueuedRunStepLocked(RunEntity run, long capturedEpoch) {
        UUID runId = run.getId();
        if (run.getStatus() != RunStatus.QUEUED || run.getClearedAt() != null
                || run.getDebugContinuationEpoch() != capturedEpoch || !workerEpochs.isQuiescent(runId)) return false;
        long version = run.getResourceVersion();
        String nodeId = run.getCurrentNodeId();
        UUID gateId = run.getQueuedGateId();
        // Count executor-queued tasks too, so timer/event wakeups cannot submit the same run twice.
        workerEpochs.register(runId);
        try {
            executeRunTask(runId, () -> {
                try {
                    if (gateId != null) {
                        continueQueuedClarification(runId, gateId, capturedEpoch);
                        return;
                    }
                    boolean claimed = workflowLocks.withLock(runId,
                            () -> runStateTxService.markRunResumed(runId, capturedEpoch, version, nodeId));
                    // The REQUIRES_NEW transaction has committed before the first step can run.
                    if (claimed) processRunStep(runId);
                } catch (Exception ex) {
                    log.error("async_run_failed operation=resume_queued_run run_id={}", runId, ex);
                } finally {
                    workerEpochs.complete(runId);
                }
            });
            return true;
        } catch (RejectedExecutionException ex) {
            workerEpochs.complete(runId);
            log.warn("async_run_dispatch_rejected operation=resume_queued_run run_id={} "
                    + "error_code=task_submission_rejected error_category={}", runId, ex.getClass().getSimpleName());
            return false;
        } catch (RuntimeException ex) {
            workerEpochs.complete(runId);
            throw ex;
        }
    }

    private void continueQueuedClarification(UUID runId, UUID gateId, long epoch) {
        if (!acpProcesses.reserveRunSlot(runId)) {
            return;
        }
        try {
            var claimed = workflowLocks.withLock(runId, () -> clarifications.claim(runId, gateId, epoch));
            if (claimed.isEmpty()) {
                return;
            }
            var continuation = claimed.get();
            try {
                runStepService.continueClarification(runId, continuation.executionId(),
                        continuation.answeredTurnNo(), continuation.reply());
            } catch (RuntimeException ex) {
                log.error("async_run_failed operation=continue_clarification run_id={} gate_id={} execution_id={}",
                        runId, gateId, continuation.executionId(), ex);
                workflowLocks.withLock(runId, () -> {
                    if (runStateTxService.failClaimedClarification(runId, continuation.executionId(), gateId, epoch)) {
                        acpProcesses.stop(runId, "clarification continuation failed");
                    }
                });
            }
        } finally {
            acpProcesses.releaseRunSlot(runId);
        }
    }

    private void dispatchProcessRunStepLegacy(UUID runId) {
        try {
            executeRunTask(runId, () -> {
                try {
                    processRunStep(runId);
                } catch (Exception ex) {
                    log.error("async_run_failed operation=process_run_step run_id={}", runId, ex);
                }
            });
        } catch (RejectedExecutionException ex) {
            log.warn(
                    "async_run_dispatch_rejected operation=process_run_step run_id={} "
                            + "error_code=task_submission_rejected error_category={}",
                    runId,
                    ex.getClass().getSimpleName()
            );
        }
    }

    @Override
    public SaveRunFileResult saveRunFile(UUID runId, String path, String content, String baseHash, User user) {
        requireFileEditAccess(runId, user);
        return runCodeEditService.saveFile(runId, path, content, baseHash);
    }

    @Override
    public SaveRunFileResult saveRunFile(UUID runId, String path, String content, String baseHash, User user,
            String authorization) {
        if (ownerWorkspaceWriter == null) {
            return saveRunFile(runId, path, content, baseHash, user);
        }
        requireFileEditAccess(runId, user);
        return ownerWorkspaceWriter.saveFile(runId, path, content, baseHash, authorization);
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOwnerWorkspaceWriter(RunOwnerWorkspaceWriter writer) {
        this.ownerWorkspaceWriter = writer;
    }

    private void requireFileEditAccess(UUID runId, User user) {
        authorizationService.requireRunOperate(runId, user);
        gates.findFirstByRunIdAndStatusInOrderByOpenedAtDesc(runId, List.of(
                ru.hgd.sdlc.domain.execution.GateStatus.AWAITING_ASSIGNEE_DECISION,
                ru.hgd.sdlc.domain.execution.GateStatus.REVIEW_IN_PROGRESS,
                ru.hgd.sdlc.domain.execution.GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION,
                ru.hgd.sdlc.domain.execution.GateStatus.TAKEOVER_IN_PROGRESS))
                .filter(gate -> gate.getGateKind() == ru.hgd.sdlc.domain.execution.GateKind.HUMAN_APPROVAL)
                .ifPresent(gate -> reviewPolicy.requireAssignee(gate, user));
    }
}
