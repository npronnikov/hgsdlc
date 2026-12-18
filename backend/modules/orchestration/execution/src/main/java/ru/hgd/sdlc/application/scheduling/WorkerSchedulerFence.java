package ru.hgd.sdlc.application.scheduling;

import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Binds the accepted scheduler lease to a synchronous owner scan. Benchmark tasks submitted to
 * the runtime executor have their own durable case claims and must not inherit the short scan lease.
 */
public final class WorkerSchedulerFence {
    private static final ThreadLocal<Scan> CURRENT = new ThreadLocal<>();

    private static final class Scan {
        private final ScheduledJobHandler.Context context;
        private long processed;

        private Scan(ScheduledJobHandler.Context context) {
            this.context = context;
        }
    }

    private WorkerSchedulerFence() {}

    public static SchedulerJobResult.Summary run(ScheduledJobHandler.Context context, Runnable scan) {
        if (CURRENT.get() != null) throw new IllegalStateException("Nested scheduler owner scan");
        var current = new Scan(context);
        CURRENT.set(current);
        try {
            check();
            scan.run();
            check();
            return new SchedulerJobResult.Summary(current.processed, 0, 0, 0);
        } finally {
            CURRENT.remove();
        }
    }

    /** Stops an expired scan before preparing the next item or submitting work. */
    public static void check() {
        var current = CURRENT.get();
        if (current != null && !current.context.ownsLease()) throw new SchedulerLeaseLostException();
    }

    /** Counts the work presented to this scan, including submissions to a separate durable case executor. */
    public static void nextItem() {
        check();
        var current = CURRENT.get();
        if (current != null) current.processed++;
    }

    /** Called at the beginning of the actual domain transaction, before acquiring owner/domain locks. */
    public static void guardTransaction() {
        var current = CURRENT.get();
        if (current == null) return;
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Scheduler owner mutation requires a transaction");
        }
        // The journal's REQUIRED transaction holds the generation row lock until this transaction commits.
        current.context.transaction(() -> null);
    }
}
