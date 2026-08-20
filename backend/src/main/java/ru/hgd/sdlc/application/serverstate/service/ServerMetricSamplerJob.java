package ru.hgd.sdlc.application.serverstate.service;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import ru.hgd.sdlc.application.settings.RuntimeSettingsUpdatedEvent;
import ru.hgd.sdlc.application.settings.SystemSettingStore;

import java.time.Duration;
import java.util.concurrent.ScheduledFuture;

@Component
@RequiredArgsConstructor
public class ServerMetricSamplerJob {
    private static final Logger log = LoggerFactory.getLogger(ServerMetricSamplerJob.class);
    static final int FALLBACK_INTERVAL_SECONDS = 10;

    private final ServerMetricSamplerService samplerService;
    private final SystemSettingStore settingStore;
    private final TaskScheduler taskScheduler;
    private ScheduledFuture<?> scheduled;
    private int activeIntervalSeconds = -1;

    @PostConstruct
    public synchronized void reschedule() {
        int intervalSeconds = FALLBACK_INTERVAL_SECONDS;
        try {
            intervalSeconds = settingStore.getServerMetricIntervalSeconds();
        } catch (RuntimeException ex) {
            log.warn("server_metric_interval_invalid_fallback seconds={}", FALLBACK_INTERVAL_SECONDS, ex);
        }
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
            samplerService.tick();
        } catch (RuntimeException ex) {
            log.warn("server_metric_sample_failed", ex);
        }
    }
}
