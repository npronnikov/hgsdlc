package ru.hgd.sdlc.bootstrap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.event.TransactionalEventListener;
import ru.hgd.sdlc.application.settings.ExecutionSettingsChangedEvent;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

final class WorkerSettingsPolling implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(WorkerSettingsPolling.class);
    private static final String POLL_INTERVAL_KEY = SystemJobs.WORKER_SETTINGS_INTERVAL_KEY;

    private final Runnable refresh;
    private final Map<String, Runnable> timerRefreshes;
    private final SettingsRepository settings;
    private final Duration defaultInterval;
    private final ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(
            1, Thread.ofPlatform().name(SystemJobs.WORKER_SETTINGS_POLL.executor() + "-", 0).factory());
    private final AtomicBoolean refreshQueued = new AtomicBoolean();
    private final Runnable monitoredPoll = JobRegistry.monitor(SystemJobs.WORKER_SETTINGS_POLL, this::poll);
    private ScheduledFuture<?> nextPoll;
    private volatile Duration activeInterval;

    WorkerSettingsPolling(Runnable refresh, SettingsRepository settings, String defaultInterval) {
        this(refresh, settings, defaultInterval, Map.of());
    }

    WorkerSettingsPolling(Runnable refresh, SettingsRepository settings, String defaultInterval,
            Map<String, Runnable> timerRefreshes) {
        this.refresh = refresh;
        this.timerRefreshes = Map.copyOf(timerRefreshes);
        this.settings = settings;
        this.defaultInterval = DurationStyle.detectAndParse(defaultInterval);
        if (this.defaultInterval.toMillis() <= 0) {
            throw new IllegalArgumentException("Worker settings poll interval must be positive");
        }
        timer.setRemoveOnCancelPolicy(true);
    }

    @EventListener(ContextRefreshedEvent.class)
    void startPolling() {
        requestRefresh();
    }

    @TransactionalEventListener
    void refreshAfterCommit(ExecutionSettingsChangedEvent event) {
        requestRefresh();
    }

    void requestRefresh() {
        if (refreshQueued.compareAndSet(false, true)) {
            try {
                timer.execute(() -> {
                    refreshQueued.set(false);
                    if (nextPoll != null) {
                        nextPoll.cancel(false);
                    }
                    monitoredPoll.run();
                });
            } catch (RejectedExecutionException stopped) {
                refreshQueued.set(false);
                if (!timer.isShutdown()) {
                    throw stopped;
                }
            }
        }
    }

    private void poll() {
        try {
            refresh("execution", refresh);
            timerRefreshes.forEach(this::refresh);
        } finally {
            if (!timer.isShutdown()) {
                var interval = interval();
                try {
                    nextPoll = timer.schedule(monitoredPoll, interval.toMillis(), TimeUnit.MILLISECONDS);
                    if (!interval.equals(activeInterval)) {
                        activeInterval = interval;
                        log.info("system_job_schedule_changed name={} source={} schedule={}",
                                SystemJobs.WORKER_SETTINGS_POLL.name(), POLL_INTERVAL_KEY, interval);
                    }
                } catch (RejectedExecutionException stopped) {
                    if (!timer.isShutdown()) {
                        throw stopped;
                    }
                }
            }
        }
    }

    private void refresh(String name, Runnable listener) {
        try {
            listener.run();
        } catch (RuntimeException failure) {
            log.warn("Worker settings refresh deferred for {} ({})", name, failure.getClass().getSimpleName());
        }
    }

    String effectiveSchedule() {
        var interval = activeInterval;
        return interval == null || timer.isShutdown() ? null : interval.toString();
    }

    private Duration interval() {
        try {
            return settings.findById(POLL_INTERVAL_KEY)
                    .map(SystemSetting::getSettingValue)
                    .map(String::trim)
                    .filter(value -> !value.isEmpty())
                    .map(DurationStyle::detectAndParse)
                    .filter(duration -> duration.toMillis() > 0)
                    .orElse(defaultInterval);
        } catch (RuntimeException failure) {
            log.warn("Using default duration for {} ({})", POLL_INTERVAL_KEY, failure.getClass().getSimpleName());
            return defaultInterval;
        }
    }

    @Override
    public void close() {
        timer.shutdownNow();
    }
}
