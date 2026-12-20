package ru.hgd.sdlc.scheduler;

import org.springframework.beans.factory.ObjectProvider;
import ru.hgd.sdlc.application.scheduling.SchedulerHistoryRetentionPolicy;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationJournal;

import java.time.Duration;
import java.time.Instant;

/** History maintenance used by the Control Plane retention job. */
public class SchedulerHistoryCleanup {
    private final SchedulerInvocationJournal journal;
    private final SchedulerHistoryRetentionPolicy retention;
    private final ObjectProvider<SchedulerEngine> engine;

    SchedulerHistoryCleanup(SchedulerInvocationJournal journal, SchedulerHistoryRetentionPolicy retention,
                            ObjectProvider<SchedulerEngine> engine) {
        this.journal = journal;
        this.retention = retention;
        this.engine = engine;
    }

    public Instant prepareCutoff(Instant now) {
        int days = retention.retentionDays();
        if (days < 1) throw new IllegalArgumentException("Invalid scheduler history retention");
        engine.getObject().reconcileAdvancementMarkers();
        return now.minus(Duration.ofDays(days));
    }

    public int deleteBefore(Instant cutoff, int limit) {
        return journal.pruneHistory(cutoff, limit);
    }
}
