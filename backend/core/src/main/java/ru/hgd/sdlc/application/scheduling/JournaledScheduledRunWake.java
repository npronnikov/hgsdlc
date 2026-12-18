package ru.hgd.sdlc.application.scheduling;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;

import java.util.UUID;

/** A failed/uncertain wake leaves the durable Run for the normal owner queue. */
public final class JournaledScheduledRunWake implements ScheduledRunWake {
    private static final Logger log = LoggerFactory.getLogger(JournaledScheduledRunWake.class);

    private final RunWorkerQueueRepository queue;
    private final SchedulerWorkerDelivery workers;
    private final SchedulerRunWakeDelivery transport;
    private final SchedulerInvocationJournal journal;
    private final TransactionTemplate read;

    public JournaledScheduledRunWake(RunWorkerQueueRepository queue, SchedulerWorkerDelivery workers,
            SchedulerRunWakeDelivery transport, SchedulerInvocationJournal journal,
            PlatformTransactionManager transactions) {
        this.queue = queue;
        this.workers = workers;
        this.transport = transport;
        this.journal = journal;
        read = new TransactionTemplate(transactions);
        read.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        read.setReadOnly(true);
    }

    @Override
    public void wakeAfterCommit(UUID invocationId, UUID runId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { send(invocationId, runId); }
            });
        } else if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Scheduled Run wake requires transaction synchronization");
        } else {
            send(invocationId, runId);
        }
    }

    private void send(UUID invocationId, UUID runId) {
        try {
            // The original transaction's resources may still be bound during afterCommit.
            SchedulerTarget target = read.execute(status -> queue.findOwner(runId)
                    .flatMap(workerId -> workers.readyIncarnation(workerId)
                            .map(incarnation -> SchedulerTarget.worker(workerId, incarnation)))
                    .orElse(null));
            if (target == null) return;
            var attempt = journal.beginDelivery(invocationId, SchedulerDeliveryAttempt.Action.WAKE, target, runId);
            SchedulerDeliveryAttempt.Result result;
            try {
                result = transport.wake(invocationId, runId, target);
            } catch (RuntimeException lost) {
                result = new SchedulerDeliveryAttempt.Result(SchedulerDeliveryAttempt.Outcome.UNKNOWN,
                        null, "WAKE_UNAVAILABLE");
            }
            journal.completeDelivery(attempt.id(), result);
        } catch (RuntimeException unavailable) {
            log.warn("Scheduled wake deferred for Run {} invocation {} ({})", runId, invocationId,
                    unavailable.getClass().getSimpleName());
        }
    }
}
