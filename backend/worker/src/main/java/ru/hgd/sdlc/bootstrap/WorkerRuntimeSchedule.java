package ru.hgd.sdlc.bootstrap;

import org.springframework.scheduling.config.ContextLifecycleScheduledTaskRegistrar;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleTimers;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

public final class WorkerRuntimeSchedule {
    private static final int PAGE_SIZE = 100;
    private static final String LEGACY_SETTINGS_INTERVAL_KEY = "runtime.worker.settings-poll-interval";

    private final Function<String, Optional<SystemSetting>> settings;
    private final JobRegistry jobs;
    private final Duration legacySettingsInterval;

    public WorkerRuntimeSchedule(Function<String, Optional<SystemSetting>> settings, JobRegistry jobs,
            Duration legacySettingsInterval) {
        this.settings = settings;
        this.jobs = jobs;
        this.legacySettingsInterval = legacySettingsInterval;
    }

    public ScheduledTaskRegistrar createTasks(WorkerRegistrationSession session, OwnedRunDispatcher dispatcher,
            Runnable requestSettingsRefresh, Runnable pollOperatorShutdown, Runnable wakeModelDiscovery) {
        var tasks = new OwnedWorkerTimers(SystemJobs.WORKER_TIMERS, 2);
        jobs.completionDelay(tasks, SystemJobs.WORKER_HEARTBEAT, this::heartbeatInterval, () -> {
            try {
                session.heartbeat();
            } finally {
                requestSettingsRefresh.run();
            }
        });
        jobs.completionDelay(tasks, SystemJobs.WORKER_RUN_QUEUE, () -> interval(SystemJobs.QUEUE_INTERVAL),
                () -> {
                    pollOperatorShutdown.run();
                    wakeModelDiscovery.run();
                    dispatcher.poll(PAGE_SIZE);
                });
        return tasks;
    }

    static ScheduledTaskRegistrar createExternalGatePollTasks(JobRegistry jobs, Runnable poll) {
        var tasks = new OwnedWorkerTimers(SystemJobs.WORKER_EXTERNAL_GATE_POLL.executor(), 1);
        jobs.fixedDelay(tasks, SystemJobs.WORKER_EXTERNAL_GATE_POLL, ExternalGateProperties.POLL_INTERVAL, poll);
        return tasks;
    }

    private Duration heartbeatInterval() {
        var heartbeat = SystemJobs.HEARTBEAT_INTERVAL;
        var configured = WorkerScheduleTimers.interval(settings, heartbeat.key(), null);
        if (configured != null) {
            return configured;
        }
        var legacy = WorkerScheduleTimers.interval(settings, LEGACY_SETTINGS_INTERVAL_KEY, legacySettingsInterval);
        return legacy.isPositive() && legacy.compareTo(heartbeat.fallback()) < 0 ? legacy : heartbeat.fallback();
    }

    private Duration interval(SystemJobs.RuntimeInterval definition) {
        return WorkerScheduleTimers.interval(settings, definition.key(), definition.fallback());
    }

    private static final class OwnedWorkerTimers extends ContextLifecycleScheduledTaskRegistrar {
        private final ExecutorService timers;

        private OwnedWorkerTimers(String threadPrefix, int poolSize) {
            var scheduler = Executors.newScheduledThreadPool(poolSize, Thread.ofPlatform().name(threadPrefix + "-", 0).factory());
            timers = scheduler;
            setScheduler(scheduler);
        }

        @Override
        public void destroy() {
            super.destroy();
            timers.shutdownNow();
        }
    }
}
