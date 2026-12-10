package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.PublishPipelineTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateDispatchRecovery;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class OwnedRunStartupRecovery {
    private static final int PAGE_SIZE = 100;

    private final RunWorkerQueueRepository queue;
    private final RunStateTxService state;
    private final PublishPipelineTxService publish;
    private final OwnedGateInputApplier gateInputs;
    private final OwnedGateInputTransitions gateInputTransitions;
    private final DebugContinuationTxService debugContinuations;
    private final ExternalGateDispatchRecovery externalGateDispatches;

    /** Invoked by the registration session after the previous generation's writers have exited. */
    public boolean reconcileBeforeReady(Identity worker) {
        UUID afterRunId = null;
        while (true) {
            var runs = queue.findInterruptedRuns(worker, afterRunId, PAGE_SIZE);
            for (var run : runs) {
                boolean reconciled = switch (run.status()) {
                    case FAILED -> state.releaseOwnedRetryReservation(run.fence());
                    case WAITING_PUBLISH -> publish.interruptOwnedPublish(run.fence());
                    case STOPPING -> gateInputTransitions.finishStop(run.fence(), gateInputs.observeForStop(run.fence()));
                    default -> state.reconcileInterruptedOwnedExecution(run.fence(), run.status());
                };
                if (!reconciled) {
                    return false;
                }
            }
            if (runs.size() < PAGE_SIZE) {
                return reconcileInterruptedDebugRestores(worker) && externalGateDispatches.recoverBeforeReady(worker);
            }
            afterRunId = runs.getLast().fence().runId();
        }
    }

    /** Records failures for remaining active Runs after this worker has stopped all its writers. */
    public void reconcileAfterShutdown(Identity worker) {
        UUID afterRunId = null;
        while (true) {
            var runs = queue.findShutdownRuns(worker, afterRunId, PAGE_SIZE);
            for (var run : runs) {
                state.reconcileShutdownOwnedExecution(run.fence());
            }
            if (runs.size() < PAGE_SIZE) {
                return;
            }
            afterRunId = runs.getLast().fence().runId();
        }
    }

    private boolean reconcileInterruptedDebugRestores(Identity worker) {
        UUID afterRunId = null;
        while (true) {
            var runs = queue.findInterruptedDebugRestores(worker, afterRunId, PAGE_SIZE);
            for (var run : runs) {
                if (!debugContinuations.reconcileInterruptedRestore(run.fence(), run.status())) {
                    return false;
                }
            }
            if (runs.size() < PAGE_SIZE) {
                return true;
            }
            afterRunId = runs.getLast().fence().runId();
        }
    }
}
