package ru.hgd.sdlc.application.externalgate.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateDispatchRecoveryRepository;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateDispatchRecoveryRepository.InterruptedDispatch;
import ru.hgd.sdlc.application.externalgate.port.out.OwnedExternalGateCallbackRepository;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.util.Map;
import java.util.UUID;

import static org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW;

@Service
public class ExternalGateDispatchRecovery {
    private static final int PAGE_SIZE = 100;

    private final ExternalGateDispatchRecoveryRepository dispatches;
    private final RunWorkerQueueRepository queue;
    private final AuditTxService audit;
    private final TransactionTemplate recoveryTransaction;
    private OwnedExternalGateCallbackRepository callbacks;

    @Autowired(required = false)
    void configureOwnedCallbacks(OwnedExternalGateCallbackRepository callbacks) {
        this.callbacks = callbacks;
    }

    public ExternalGateDispatchRecovery(ExternalGateDispatchRecoveryRepository dispatches,
            RunWorkerQueueRepository queue, AuditTxService audit, PlatformTransactionManager transactions) {
        this.dispatches = dispatches;
        this.queue = queue;
        this.audit = audit;
        this.recoveryTransaction = new TransactionTemplate(transactions);
        this.recoveryTransaction.setPropagationBehavior(PROPAGATION_REQUIRES_NEW);
    }

    /** A previous trigger may have reached the provider. Preserve that uncertainty without resending it. */
    public boolean recoverBeforeReady(Identity worker) {
        UUID afterExecutionId = null;
        while (true) {
            var interrupted = dispatches.findInterruptedDispatches(worker, afterExecutionId, PAGE_SIZE);
            for (var candidate : interrupted) {
                if (!Boolean.TRUE.equals(recoveryTransaction.execute(transaction -> recover(candidate)))) {
                    return false;
                }
            }
            if (interrupted.size() < PAGE_SIZE) {
                return true;
            }
            afterExecutionId = interrupted.getLast().executionId();
        }
    }

    private boolean recover(InterruptedDispatch interrupted) {
        var fence = interrupted.fence();
        if (!queue.lockForStartupTransition(fence, RunStatus.WAITING_EXTERNAL_GATE)) {
            return false;
        }
        if (callbacks != null && callbacks.findResult(interrupted.executionId()).isPresent()) {
            return true;
        }
        if (dispatches.markDeliveryUnknown(interrupted)) {
            audit.appendAuditInCurrentTransaction(fence.runId(), fence.attemptId(), null,
                    "external_gate_delivery_unknown", ActorType.SYSTEM, "runtime",
                    Map.of("external_gate_id", interrupted.executionId().toString(),
                            "reason", "worker restarted during trigger request"));
        }
        return true;
    }
}
