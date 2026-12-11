package ru.hgd.sdlc.application.serverstate.service;

import lombok.RequiredArgsConstructor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSettings;
import ru.hgd.sdlc.application.settings.RuntimeSettingsUpdatedEvent;

import java.time.Duration;
import java.util.concurrent.ScheduledFuture;

@RequiredArgsConstructor
public class ServerMetricSamplerJob {
    private static final Logger log = LoggerFactory.getLogger(ServerMetricSamplerJob.class);
    static final int FALLBACK_INTERVAL_SECONDS = 10;
    static final int FALLBACK_RETENTION_DAYS = 7;

    private final ServerMetricSamplerService samplerService;
    private final ServerMetricSettings settings;
    private final TaskScheduler taskScheduler;
    private ScheduledFuture<?> scheduled;
    private int activeIntervalSeconds = -1;
    private volatile int retentionDays = FALLBACK_RETENTION_DAYS;

    // Repository metrics can resolve Spring beans while worker timers are already active.
    @EventListener(ContextRefreshedEvent.class)
    public synchronized void reschedule() {
        int intervalSeconds = readIntervalSeconds();
        retentionDays = readRetentionDays();
        if (intervalSeconds == activeIntervalSeconds) {
            return;
        }
        if (scheduled != null) {
            scheduled.cancel(false);
        }
        activeIntervalSeconds = intervalSeconds;
        scheduled = taskScheduler.scheduleAtFixedRate(this::tick, Duration.ofSeconds(intervalSeconds));
        log.info("server_metrics_scheduled interval_seconds={}", intervalSeconds);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onRuntimeSettingsUpdated(RuntimeSettingsUpdatedEvent event) {
        reschedule();
    }

    void tick() {
        try {
            samplerService.tick(retentionDays);
        } catch (RuntimeException ex) {
            log.warn("server_metric_sample_failed", ex);
        }
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    void pruneWorkerSamples() {
        try {
            samplerService.pruneWorkerSamples(retentionDays);
        } catch (RuntimeException ex) {
            log.warn("worker_metric_retention_failed", ex);
        }
    }

    private int readIntervalSeconds() {
        try {
            return settings.getServerMetricIntervalSeconds();
        } catch (RuntimeException ex) {
            log.warn("server_metric_interval_invalid_fallback seconds={}", FALLBACK_INTERVAL_SECONDS, ex);
            return FALLBACK_INTERVAL_SECONDS;
        }
    }

    private int readRetentionDays() {
        try {
            return settings.getServerMetricRetentionDays();
        } catch (RuntimeException ex) {
            log.warn("server_metric_retention_invalid_keep_last days={}", retentionDays, ex);
            return retentionDays;
        }
    }
}
