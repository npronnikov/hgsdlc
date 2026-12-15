package ru.hgd.sdlc.application.execution.service;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import ru.hgd.sdlc.application.execution.result.CleanupWorkspaceResult;
import ru.hgd.sdlc.application.settings.RuntimeSettingsUpdatedEvent;
import ru.hgd.sdlc.application.shared.scheduling.ReplaceableJobSchedule;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

public class RunWorkspaceCleanupJob {
    private static final Logger log = LoggerFactory.getLogger(RunWorkspaceCleanupJob.class);
    private final Supplier<CleanupWorkspaceResult> cleanup;
    private final Supplier<String> cleanupCron;
    private final TaskScheduler taskScheduler;
    private final BooleanSupplier settingsPollingEnabled;
    private final ReplaceableJobSchedule<String, Void> schedule =
            new ReplaceableJobSchedule<>(unused -> cleanupWorkspaces(), false);

    public RunWorkspaceCleanupJob(
            Supplier<CleanupWorkspaceResult> cleanup,
            Supplier<String> cleanupCron,
            TaskScheduler taskScheduler
    ) {
        this(cleanup, cleanupCron, taskScheduler, () -> false);
    }

    public RunWorkspaceCleanupJob(
            Supplier<CleanupWorkspaceResult> cleanup,
            Supplier<String> cleanupCron,
            TaskScheduler taskScheduler,
            BooleanSupplier settingsPollingEnabled
    ) {
        this.cleanup = cleanup;
        this.cleanupCron = cleanupCron;
        this.taskScheduler = taskScheduler;
        this.settingsPollingEnabled = settingsPollingEnabled;
    }

    @PostConstruct
    public synchronized void reschedule() {
        CronTrigger trigger;
        try {
            trigger = new CronTrigger(cleanupCron.get());
        } catch (RuntimeException failure) {
            log.warn("workspace_cleanup_schedule_deferred phase=settings active_cron={} reason={}",
                    effectiveSchedule(), failure.getClass().getSimpleName());
            return;
        }
        try {
            if (schedule.replace(trigger.getExpression(), null, task -> taskScheduler.schedule(task, trigger))) {
                log.info("workspace_cleanup_scheduled cron={}", trigger.getExpression());
            }
        } catch (RuntimeException failure) {
            log.warn("workspace_cleanup_schedule_deferred phase=registration active_cron={} reason={}",
                    effectiveSchedule(), failure.getClass().getSimpleName());
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onRuntimeSettingsUpdated(RuntimeSettingsUpdatedEvent event) {
        if (!settingsPollingEnabled.getAsBoolean()) {
            reschedule();
        }
    }

    public String effectiveSchedule() {
        return schedule.activeKey();
    }

    @PreDestroy
    public void stop() {
        schedule.close();
    }

    void cleanupWorkspaces() {
        try {
            CleanupWorkspaceResult result = cleanup.get();
            log.info("workspace_cleanup_completed runs={} bytes_freed={}", result.deletedRunCount(), result.bytesFreed());
        } catch (RuntimeException ex) {
            log.warn("workspace_cleanup_failed", ex);
        }
    }
}
