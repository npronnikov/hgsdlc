package ru.hgd.sdlc.application.scheduling;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;

import java.time.Duration;
import java.util.Collection;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/** Receiver shared by local Scheduler calls and the Worker delivery adapter. */
public final class SchedulerInvocationExecutor implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(SchedulerInvocationExecutor.class);

    private final SchedulerInvocationJournal journal;
    private final Map<SchedulerJobName, ScheduledJobHandler> handlers = new EnumMap<>(SchedulerJobName.class);
    private final Duration leaseDuration;
    private final Duration heartbeatInterval;
    private final ScheduledExecutorService heartbeats;
    private final ExecutorService receivers;
    private final Semaphore admission;

    public SchedulerInvocationExecutor(SchedulerInvocationJournal journal, Collection<ScheduledJobHandler> handlers,
                                       Duration leaseDuration, Duration heartbeatInterval) {
        this(journal, handlers, leaseDuration, heartbeatInterval, 4);
    }

    public SchedulerInvocationExecutor(SchedulerInvocationJournal journal, Collection<ScheduledJobHandler> handlers,
                                       Duration leaseDuration, Duration heartbeatInterval, int receiverThreads) {
        this.journal = Objects.requireNonNull(journal);
        this.leaseDuration = Objects.requireNonNull(leaseDuration);
        this.heartbeatInterval = Objects.requireNonNull(heartbeatInterval);
        if (heartbeatInterval.toMillis() < 1 || leaseDuration.compareTo(heartbeatInterval.multipliedBy(2)) <= 0) {
            throw new IllegalArgumentException("The scheduler lease needs more than two heartbeat intervals");
        }
        for (ScheduledJobHandler handler : handlers) {
            if (this.handlers.putIfAbsent(handler.job(), handler) != null) {
                throw new IllegalArgumentException("Duplicate scheduled job handler " + handler.job());
            }
        }
        this.receivers = Executors.newFixedThreadPool(receiverThreads, runnable -> {
            Thread thread = new Thread(runnable, "scheduler-job-receiver");
            thread.setDaemon(true);
            return thread;
        });
        this.admission = new Semaphore(receiverThreads);
        this.heartbeats = Executors.newScheduledThreadPool(2, runnable -> {
            Thread thread = new Thread(runnable, "scheduler-invocation-heartbeat");
            thread.setDaemon(true);
            return thread;
        });
    }

    public SchedulerExecution execute(UUID invocationId, SchedulerTarget target) {
        SchedulerExecution current = journal.find(invocationId).orElseThrow();
        ScheduledJobHandler handler = handler(current);
        SchedulerExecution.Claim claim = journal.claim(invocationId, target, leaseDuration);
        if (!claim.accepted()) {
            return claim.execution();
        }
        return runClaim(claim, handler);
    }

    /** Asynchronous Worker admission. RUNNING is returned only after durable claim and successful submission. */
    public SchedulerExecution accept(UUID invocationId, SchedulerTarget target) {
        SchedulerExecution current = journal.find(invocationId).orElseThrow();
        if (!current.target().equals(target)) {
            throw new IllegalArgumentException("Scheduler receiver target mismatch");
        }
        ScheduledJobHandler handler = handler(current);
        if (current.state().terminal() || !admission.tryAcquire()) return current;
        SchedulerExecution.Claim claim = null;
        boolean submitted = false;
        try {
            claim = journal.claim(invocationId, target, leaseDuration);
            if (!claim.accepted()) return claim.execution();
            SchedulerExecution.Claim accepted = claim;
            receivers.execute(() -> {
                try {
                    runClaim(accepted, handler);
                } finally {
                    admission.release();
                }
            });
            submitted = true;
            return claim.execution();
        } catch (RejectedExecutionException closing) {
            if (claim != null && claim.accepted()) journal.release(claim.lease());
            return journal.find(invocationId).orElseThrow();
        } finally {
            if (!submitted) admission.release();
        }
    }

    private ScheduledJobHandler handler(SchedulerExecution execution) {
        ScheduledJobHandler handler = handlers.get(execution.task().job());
        if (handler == null) throw new IllegalArgumentException("No receiver configured for scheduled job " + execution.task().jobName());
        return handler;
    }

    private SchedulerExecution runClaim(SchedulerExecution.Claim claim, ScheduledJobHandler handler) {
        UUID invocationId = claim.execution().task().invocationId();
        FencedContext context = new FencedContext(claim);
        var heartbeat = heartbeats.scheduleWithFixedDelay(context::heartbeat,
                heartbeatInterval.toMillis(), heartbeatInterval.toMillis(), TimeUnit.MILLISECONDS);
        try {
            SchedulerJobResult result;
            try {
                result = Objects.requireNonNull(handler.execute(context));
            } catch (SchedulerLeaseLostException lost) {
                return journal.find(invocationId).orElseThrow();
            } catch (RuntimeException failed) {
                log.warn("Scheduled job {} invocation {} failed ({})", claim.execution().task().jobName(), invocationId,
                        failed.getClass().getSimpleName());
                if (handler.job() == SchedulerJobName.RUN_RETENTION_PURGE
                        && (failed instanceof DataAccessException || failed instanceof TransactionException)) {
                    // Its durable purge audit could not be read. Leave the invocation recoverable so the
                    // next lease generation can report committed batches from that same invocation.
                    throw failed;
                }
                result = SchedulerJobResult.failed("HANDLER_FAILED");
            }
            try {
                return journal.complete(claim.lease(), result);
            } catch (SchedulerLeaseLostException lost) {
                return journal.find(invocationId).orElseThrow();
            }
        } finally {
            heartbeat.cancel(false);
        }
    }

    private final class FencedContext implements ScheduledJobHandler.Context {
        private final SchedulerExecution.Claim claim;
        private final AtomicBoolean lost = new AtomicBoolean();

        private FencedContext(SchedulerExecution.Claim claim) {
            this.claim = claim;
        }

        private boolean heartbeat() {
            if (lost.get()) {
                return false;
            }
            try {
                boolean owned = journal.heartbeat(lease(), leaseDuration);
                if (!owned) {
                    lost.set(true);
                }
                return owned;
            } catch (RuntimeException unavailable) {
                log.warn("Could not renew scheduler invocation {} ({})", task().invocationId(),
                        unavailable.getClass().getSimpleName());
                return false;
            }
        }

        @Override public SchedulerTaskData task() { return claim.execution().task(); }
        @Override public SchedulerTarget target() { return claim.execution().target(); }
        @Override public SchedulerExecution.Lease lease() { return claim.lease(); }

        @Override public boolean ownsLease() { return heartbeat(); }

        @Override public <T> T transaction(Supplier<T> operation) {
            if (lost.get()) {
                throw new SchedulerLeaseLostException();
            }
            return journal.inFence(lease(), operation);
        }
    }

    @Override public void close() {
        receivers.shutdownNow();
        heartbeats.shutdownNow();
    }
}
