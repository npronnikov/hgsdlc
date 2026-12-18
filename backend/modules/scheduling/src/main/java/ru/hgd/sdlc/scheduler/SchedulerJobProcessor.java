package ru.hgd.sdlc.scheduler;

import ru.hgd.sdlc.application.scheduling.SchedulerDeliveryAttempt;
import ru.hgd.sdlc.application.scheduling.SchedulerExecution;
import ru.hgd.sdlc.application.scheduling.SchedulerExecutionState;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationExecutor;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationJournal;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerJobResult;
import ru.hgd.sdlc.application.scheduling.SchedulerTarget;
import ru.hgd.sdlc.application.scheduling.SchedulerTaskData;
import ru.hgd.sdlc.application.scheduling.SchedulerWorkerDelivery;

import java.util.Objects;

/** Idempotent callback. After an ambiguous delivery, the shared journal is authoritative. */
public final class SchedulerJobProcessor {
    private final SchedulerInvocationJournal journal;
    private final SchedulerInvocationExecutor local;
    private final SchedulerWorkerDelivery workers;
    private final int maximumExecuteAttempts;

    public SchedulerJobProcessor(SchedulerInvocationJournal journal, SchedulerInvocationExecutor local,
                                 SchedulerWorkerDelivery workers, int maximumExecuteAttempts) {
        this.journal = Objects.requireNonNull(journal);
        this.local = Objects.requireNonNull(local);
        this.workers = Objects.requireNonNull(workers);
        if (maximumExecuteAttempts < 1) throw new IllegalArgumentException("Invalid attempt limit");
        this.maximumExecuteAttempts = maximumExecuteAttempts;
    }

    public SchedulerExecution process(SchedulerTaskData task) {
        SchedulerExecution execution = journal.createOrRead(task);
        if (execution.state().terminal()) return execution;
        if (task.job().scope() == SchedulerJobName.Scope.GLOBAL) {
            return local.execute(task.invocationId(), SchedulerTarget.global());
        }
        var incarnation = workers.readyIncarnation(task.workerId());
        if (!execution.target().bound() && incarnation.isPresent()) {
            execution = journal.bindTarget(task.invocationId(), SchedulerTarget.worker(task.workerId(), incarnation.get()));
        }
        if (execution.state().terminal()) return execution;
        if (!execution.target().bound() || !incarnation.filter(execution.target().incarnationId()::equals).isPresent()) {
            return journal.finishWithoutActiveLease(task.invocationId(), SchedulerJobResult.deferred("WORKER_NOT_READY"));
        }
        boolean running = execution.state() == SchedulerExecutionState.RUNNING
                && journal.hasActiveLease(task.invocationId());
        if (!running && journal.countDeliveries(task.invocationId(), SchedulerDeliveryAttempt.Action.EXECUTE)
                >= maximumExecuteAttempts) {
            return journal.finishWithoutActiveLease(task.invocationId(), SchedulerJobResult.failed("DELIVERY_ATTEMPTS_EXHAUSTED"));
        }
        SchedulerDeliveryAttempt.Action action = running ? SchedulerDeliveryAttempt.Action.STATUS
                : SchedulerDeliveryAttempt.Action.EXECUTE;
        SchedulerTarget target = execution.target();
        var attempt = journal.beginDelivery(task.invocationId(), action, target, null);
        SchedulerDeliveryAttempt.Result response;
        try {
            response = action == SchedulerDeliveryAttempt.Action.EXECUTE ? workers.execute(task, target)
                    : workers.status(task.invocationId(), target);
        } catch (RuntimeException unavailable) {
            response = new SchedulerDeliveryAttempt.Result(SchedulerDeliveryAttempt.Outcome.UNKNOWN,
                    null, "DELIVERY_UNCERTAIN");
        }
        journal.completeDelivery(attempt.id(), response);
        return journal.find(task.invocationId()).orElseThrow();
    }
}
