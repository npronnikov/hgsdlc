package ru.hgd.sdlc.application.execution.service;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import ru.hgd.sdlc.application.execution.command.CleanupWorkspacesCommand;
import ru.hgd.sdlc.application.execution.result.CleanupWorkspaceResult;
import ru.hgd.sdlc.application.settings.RuntimeSettingsUpdatedEvent;
import ru.hgd.sdlc.application.settings.SystemSettingStore;

import java.util.concurrent.ScheduledFuture;

@Component
public class RunWorkspaceCleanupJob {
    private static final Logger log = LoggerFactory.getLogger(RunWorkspaceCleanupJob.class);
    static final String FALLBACK_CRON = "0 0 * * * *";

    private final RunWorkspaceCleanupService cleanupService;
    private final SystemSettingStore settingStore;
    private final TaskScheduler taskScheduler;
    private ScheduledFuture<?> scheduled;
    private String activeCron;

    public RunWorkspaceCleanupJob(
            RunWorkspaceCleanupService cleanupService,
            SystemSettingStore settingStore,
            TaskScheduler taskScheduler
    ) {
        this.cleanupService = cleanupService;
        this.settingStore = settingStore;
        this.taskScheduler = taskScheduler;
    }

    @PostConstruct
    public synchronized void reschedule() {
        String cron = FALLBACK_CRON;
        try {
            cron = settingStore.getWorkspaceCleanupCron();
        } catch (RuntimeException ex) {
            log.warn("workspace_cleanup_invalid_cron_fallback cron={}", FALLBACK_CRON, ex);
        }
        if (cron.equals(activeCron)) {
            return;
        }
        if (scheduled != null) {
            scheduled.cancel(false);
        }
        activeCron = cron;
        scheduled = taskScheduler.schedule(this::cleanupWorkspaces, new CronTrigger(cron));
        log.info("workspace_cleanup_scheduled cron={}", cron);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onRuntimeSettingsUpdated(RuntimeSettingsUpdatedEvent event) {
        reschedule();
    }

    @PreDestroy
    synchronized void stop() {
        if (scheduled != null) {
            scheduled.cancel(false);
        }
    }

    void cleanupWorkspaces() {
        try {
            CleanupWorkspaceResult result = cleanupService.cleanupWorkspaces(new CleanupWorkspacesCommand("system"));
            log.info("workspace_cleanup_completed runs={} bytes_freed={}", result.deletedRunCount(), result.bytesFreed());
        } catch (RuntimeException ex) {
            log.warn("workspace_cleanup_failed", ex);
        }
    }
}
