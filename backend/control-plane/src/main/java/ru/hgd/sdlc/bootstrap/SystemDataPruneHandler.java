package ru.hgd.sdlc.bootstrap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.application.auth.port.in.AuthSessionCleanup;
import ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.SchedulerExecutionState;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerJobResult;
import ru.hgd.sdlc.application.scheduling.SchedulerLeaseLostException;
import ru.hgd.sdlc.application.serverstate.port.in.ServerMetricStore;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSettings;
import ru.hgd.sdlc.scheduler.SchedulerHistoryCleanup;

import java.time.Duration;
import java.util.List;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

final class SystemDataPruneHandler implements ScheduledJobHandler {
    private static final Logger log = LoggerFactory.getLogger(SystemDataPruneHandler.class);
    private static final int BATCH = 1000;
    private static final int METRIC_BATCH = 5000;

    private final AuthSessionCleanup sessions;
    private final ServerMetricStore samples;
    private final ServerMetricSettings settings;
    private final IdempotencyRepository receipts;
    private final SchedulerHistoryCleanup history;

    SystemDataPruneHandler(AuthSessionCleanup sessions, ServerMetricStore samples, ServerMetricSettings settings,
                           IdempotencyRepository receipts, SchedulerHistoryCleanup history) {
        this.sessions = sessions;
        this.samples = samples;
        this.settings = settings;
        this.receipts = receipts;
        this.history = history;
    }

    @Override public SchedulerJobName job() {
        return SchedulerJobName.SYSTEM_DATA_PRUNE;
    }

    @Override public SchedulerJobResult execute(Context invocation) {
        if (!invocation.ownsLease()) throw new SchedulerLeaseLostException();
        var now = receipts.databaseNow();
        var results = List.of(
                prune(invocation, "SESSION", BATCH, () ->
                        () -> sessions.deleteExpired(now, BATCH)),
                prune(invocation, "METRIC", METRIC_BATCH, () -> {
                    int retention = settings.readSchedule().retentionDays();
                    if (retention < 1) throw new IllegalArgumentException("Invalid metric retention");
                    return () -> samples.deleteExpiredForScheduler(now, retention, METRIC_BATCH);
                }),
                prune(invocation, "IDEMPOTENCY", BATCH, () -> {
                    var cutoff = now.minus(Duration.ofHours(24));
                    return () -> receipts.deleteCompletedBefore(cutoff, BATCH);
                }),
                prune(invocation, "SCHEDULER_HISTORY", BATCH, () -> {
                    var cutoff = history.prepareCutoff(now);
                    return () -> history.deleteBefore(cutoff, BATCH);
                }));
        var summary = new SchedulerJobResult.Summary(
                results.stream().mapToLong(PruneResult::deleted).sum(), 0, 0,
                results.stream().filter(PruneResult::failed).count());
        return summary.failed() == 0
                ? SchedulerJobResult.succeeded(summary)
                : new SchedulerJobResult(SchedulerExecutionState.FAILED, "SYSTEM_DATA_PRUNE_FAILED", summary);
    }

    private PruneResult prune(Context invocation, String action, int batchSize, Supplier<IntSupplier> prepare) {
        if (!invocation.ownsLease()) throw new SchedulerLeaseLostException();
        long deleted = 0;
        try {
            var operation = prepare.get();
            int count;
            do {
                count = invocation.transaction(operation::getAsInt);
                deleted += count;
            } while (count == batchSize);
            log.info("System data prune action {}: deleted={}, failed=0", action, deleted);
            return new PruneResult(deleted, false);
        } catch (SchedulerLeaseLostException lost) {
            log.warn("System data prune action {} stopped after deleting {} rows: SCHEDULER_LEASE_LOST",
                    action, deleted);
            throw lost;
        } catch (RuntimeException failure) {
            log.warn("System data prune action {}: deleted={}, failed=1 ({}_PRUNE_FAILED, {})",
                    action, deleted, action, failure.getClass().getSimpleName());
            if (!invocation.ownsLease()) throw new SchedulerLeaseLostException();
            return new PruneResult(deleted, true);
        }
    }

    private record PruneResult(long deleted, boolean failed) {}
}
