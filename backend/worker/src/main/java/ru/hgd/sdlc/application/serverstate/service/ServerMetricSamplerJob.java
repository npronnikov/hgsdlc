package ru.hgd.sdlc.application.serverstate.service;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSettings;
import ru.hgd.sdlc.application.settings.RuntimeSettingsUpdatedEvent;
import ru.hgd.sdlc.application.shared.scheduling.ReplaceableJobSchedule;

import java.time.Duration;
import java.util.function.BooleanSupplier;

public class ServerMetricSamplerJob {
    private static final Logger log = LoggerFactory.getLogger(ServerMetricSamplerJob.class);

    private final ServerMetricSamplerService samplerService;
    private final ServerMetricSettings settings;
    private final TaskScheduler taskScheduler;
    private final BooleanSupplier settingsPollingEnabled;
    private final ReplaceableJobSchedule<Duration, Integer> schedule = new ReplaceableJobSchedule<>(this::tick, true);

    public ServerMetricSamplerJob(ServerMetricSamplerService samplerService, ServerMetricSettings settings,
            TaskScheduler taskScheduler) {
        this(samplerService, settings, taskScheduler, () -> false);
    }

    public ServerMetricSamplerJob(ServerMetricSamplerService samplerService, ServerMetricSettings settings,
            TaskScheduler taskScheduler, BooleanSupplier settingsPollingEnabled) {
        this.samplerService = samplerService;
        this.settings = settings;
        this.taskScheduler = taskScheduler;
        this.settingsPollingEnabled = settingsPollingEnabled;
    }

    // Repository metrics can resolve Spring beans while worker timers are already active.
    @EventListener(ContextRefreshedEvent.class)
    public synchronized void reschedule() {
        Duration interval;
        int retentionDays;
        try {
            var current = settings.readSchedule();
            interval = Duration.ofSeconds(current.intervalSeconds());
            retentionDays = current.retentionDays();
            if (interval.isNegative() || interval.isZero() || retentionDays <= 0) {
                throw new IllegalArgumentException("Metrics interval and retention must be positive");
            }
        } catch (RuntimeException failure) {
            log.warn("server_metric_schedule_deferred phase=settings active_interval={} reason={}",
                    effectiveSchedule(), failure.getClass().getSimpleName());
            return;
        }
        try {
            if (schedule.replace(interval, retentionDays, task -> taskScheduler.scheduleAtFixedRate(task, interval))) {
                log.info("server_metric_schedule_applied interval_seconds={} retention_days={}",
                        interval.toSeconds(), retentionDays);
            }
        } catch (RuntimeException failure) {
            log.warn("server_metric_schedule_deferred phase=registration active_interval={} reason={}",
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
        var interval = activeInterval();
        return interval == null ? null : interval.toString();
    }

    public Duration activeInterval() {
        return schedule.activeKey();
    }

    @PreDestroy
    public void stop() {
        schedule.close();
    }

    private void tick(int retentionDays) {
        try {
            samplerService.tick(retentionDays);
        } catch (RuntimeException ex) {
            log.warn("server_metric_sample_failed", ex);
        }
    }

    public void pruneWorkerSamples() {
        var retentionDays = schedule.activeValue();
        if (retentionDays == null) {
            return;
        }
        try {
            samplerService.pruneWorkerSamples(retentionDays);
        } catch (RuntimeException ex) {
            log.warn("worker_metric_retention_failed", ex);
        }
    }
}
