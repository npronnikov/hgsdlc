package ru.hgd.sdlc.application.scheduling;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/** Standalone uses exactly the same receiver and journal without exposing the private HTTP routes. */
public final class LocalSchedulerWorkerDelivery implements SchedulerWorkerDelivery, SchedulerRunWakeDelivery {
    private final Supplier<WorkerSchedulerReceiver> receiver;
    private final TransactionTemplate read;

    public LocalSchedulerWorkerDelivery(Supplier<WorkerSchedulerReceiver> receiver, PlatformTransactionManager transactions) {
        this.receiver = receiver;
        read = new TransactionTemplate(transactions);
        read.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        read.setReadOnly(true);
    }

    @Override public Optional<UUID> readyIncarnation(String workerId) {
        return receiver.get().readyIncarnation(workerId);
    }

    @Override public SchedulerDeliveryAttempt.Result execute(SchedulerTaskData task, SchedulerTarget target) {
        return receiver.get().execute(task.invocationId(), target).delivery();
    }

    @Override public SchedulerDeliveryAttempt.Result status(UUID invocationId, SchedulerTarget target) {
        return receiver.get().status(invocationId, target).delivery();
    }

    @Override public SchedulerDeliveryAttempt.Result wake(UUID invocationId, UUID runId, SchedulerTarget target) {
        return read.execute(status -> receiver.get().wake(invocationId, runId, target).delivery());
    }
}
