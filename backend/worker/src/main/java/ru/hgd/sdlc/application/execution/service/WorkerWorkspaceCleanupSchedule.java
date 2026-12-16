package ru.hgd.sdlc.application.execution.service;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.support.CronTrigger;
import ru.hgd.sdlc.application.shared.scheduling.ReplaceableJobSchedule;

import java.util.function.Supplier;

public class WorkerWorkspaceCleanupSchedule {
    private static final Logger log = LoggerFactory.getLogger(WorkerWorkspaceCleanupSchedule.class);
    private final Supplier<String> cron;
    private final TaskScheduler scheduler;
    private final ReplaceableJobSchedule<String, Void> schedule;

    public WorkerWorkspaceCleanupSchedule(Supplier<String> cron, TaskScheduler scheduler, Runnable cleanup) {
        this.cron = cron;
        this.scheduler = scheduler;
        this.schedule = new ReplaceableJobSchedule<>(unused -> cleanup.run(), false);
    }

    @EventListener(ContextRefreshedEvent.class)
    public void start() {
        reschedule();
    }

    public synchronized boolean reschedule() {
        try {
            var trigger = new CronTrigger(cron.get());
            if (schedule.replace(trigger.getExpression(), null, task -> scheduler.schedule(task, trigger))) {
                log.info("workspace_cleanup_schedule_applied cron={}", trigger.getExpression());
            }
            return true;
        } catch (RuntimeException failure) {
            log.warn("workspace_cleanup_schedule_deferred active_cron={} reason={}", effectiveSchedule(),
                    failure.getClass().getSimpleName());
            return false;
        }
    }

    public String effectiveSchedule() {
        return schedule.activeKey();
    }

    @PreDestroy
    public void stop() {
        schedule.close();
    }
}
