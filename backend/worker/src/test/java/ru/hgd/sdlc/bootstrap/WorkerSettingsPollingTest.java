package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerWorkspaceCleanupSchedule;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricSamplerJob;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricSamplerService;
import ru.hgd.sdlc.application.settings.SettingsNormalizer;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.settings.WorkspaceRetentionSettings;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WorkerSettingsPollingTest {
    @Test
    void firstPollWaitsForSingletonInitialization() throws InterruptedException {
        var firstPoll = new CountDownLatch(1);

        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(WorkerSettingsPolling.class, () -> new WorkerSettingsPolling(firstPoll::countDown, Map.of()));
            registerHeartbeat(context);
            context.registerBean("settingsPolledDuringInitialization", Boolean.class, () -> {
                try {
                    return firstPoll.await(1, TimeUnit.SECONDS);
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(stopped);
                }
            });
            context.refresh();

            assertThat(context.getBean("settingsPolledDuringInitialization", Boolean.class)).isFalse();
            assertThat(firstPoll.await(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void runningTimersUseTheNewSettingsOnTheNextPollWithoutAnExecutionRevision() throws InterruptedException {
        var storedValues = new AtomicReference<>(Map.<String, String>of());
        var latestSettings = mock(SettingsRepository.class);
        when(latestSettings.findById(anyString())).thenAnswer(call -> Optional.ofNullable(
                        storedValues.get().get(call.getArgument(0, String.class)))
                .map(value -> SystemSetting.builder().settingValue(value).build()));
        when(latestSettings.findAllById(anyList())).thenAnswer(call -> {
            List<String> keys = call.getArgument(0);
            var snapshot = storedValues.get();
            return keys.stream().filter(snapshot::containsKey).map(key ->
                    SystemSetting.builder().settingKey(key).settingValue(snapshot.get(key)).build()).toList();
        });
        var store = new SystemSettingStore(latestSettings, new SettingsNormalizer(), null, null, null);
        var retentionSettings = new WorkspaceRetentionSettings(latestSettings, new SettingsNormalizer());
        var sampler = mock(ServerMetricSamplerService.class);
        var originalSample = new CountDownLatch(1);
        var updatedSample = new CountDownLatch(1);
        var cleanupFired = new CountDownLatch(2);
        try (var context = new AnnotationConfigApplicationContext()) {
            doAnswer(call -> {
                var interval = context.getBean(ServerMetricSamplerJob.class).activeInterval();
                if (Duration.ofSeconds(5).equals(interval)) {
                    updatedSample.countDown();
                } else if (Duration.ofSeconds(10).equals(interval)) {
                    originalSample.countDown();
                }
                return null;
            }).when(sampler).tick();
            context.registerBean(ThreadPoolTaskScheduler.class);
            context.registerBean(ServerMetricSamplerJob.class, () -> new ServerMetricSamplerJob(sampler, store,
                    context.getBean(ThreadPoolTaskScheduler.class), () -> true));
            context.registerBean(WorkerWorkspaceCleanupSchedule.class, () -> new WorkerWorkspaceCleanupSchedule(
                    retentionSettings::getWorkspaceCleanupCron, context.getBean(ThreadPoolTaskScheduler.class),
                    cleanupFired::countDown));
            context.registerBean(WorkerSettingsPolling.class, () -> new WorkerSettingsConfiguration().workerSettingsPolling(
                    mock(WorkerRuntimeLifecycle.class), context.getBeanProvider(ServerMetricSamplerJob.class),
                    context.getBeanProvider(WorkerWorkspaceCleanupSchedule.class)));
            registerHeartbeat(context);
            context.refresh();

            var metrics = context.getBean(ServerMetricSamplerJob.class);
            var cleanup = context.getBean(WorkerWorkspaceCleanupSchedule.class);
            assertThat(metrics.effectiveSchedule()).isEqualTo("PT10S");
            assertThat(cleanup.effectiveSchedule()).isEqualTo(WorkspaceRetentionSettings.DAILY_CLEANUP_CRON);
            assertThat(originalSample.await(5, TimeUnit.SECONDS)).isTrue();

            storedValues.set(Map.of("runtime.server_metric_interval_seconds", "5",
                    "runtime.server_metric_retention_days", "14",
                    WorkspaceRetentionSettings.WORKSPACE_CLEANUP_CRON_KEY, "* * * * * *"));

            assertThat(updatedSample.await(4, TimeUnit.SECONDS)).isTrue();
            assertThat(metrics.effectiveSchedule()).isEqualTo("PT5S");
            assertThat(cleanupFired.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(cleanup.effectiveSchedule()).isEqualTo("* * * * * *");
        }
    }

    @Test
    void oneTimerFailureLeavesOtherRefreshesAndPeriodicRetryRunning() throws InterruptedException {
        var executionRefreshes = new AtomicInteger();
        var failingRefreshes = new AtomicInteger();
        var independentTimer = new CountDownLatch(2);
        var recoveredTimer = new CountDownLatch(1);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(WorkerSettingsPolling.class, () -> new WorkerSettingsPolling(
                    executionRefreshes::incrementAndGet, Map.of(
                            "independent", independentTimer::countDown,
                            "temporarily failing", () -> {
                                if (failingRefreshes.incrementAndGet() == 1) {
                                    throw new IllegalStateException("unavailable");
                                }
                                recoveredTimer.countDown();
                            })));
            registerHeartbeat(context);
            context.refresh();

            assertThat(recoveredTimer.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(independentTimer.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(executionRefreshes.get()).isGreaterThanOrEqualTo(2);
        }
    }

    @Test
    void closingDuringARefreshPreventsLaterRequestsFromRunning() throws InterruptedException {
        var pollingRef = new AtomicReference<WorkerSettingsPolling>();
        var closed = new CountDownLatch(1);
        var refreshCount = new AtomicInteger();
        try (var polling = new WorkerSettingsPolling(() -> {
            refreshCount.incrementAndGet();
            pollingRef.get().close();
            closed.countDown();
        }, Map.of())) {
            pollingRef.set(polling);
            polling.requestRefresh();

            assertThat(closed.await(5, TimeUnit.SECONDS)).isTrue();
            polling.requestRefresh();
            assertThat(refreshCount.get()).isOne();
        }
    }

    private void registerHeartbeat(AnnotationConfigApplicationContext context) {
        context.registerBean(ScheduledTaskRegistrar.class, () -> {
            var schedule = new WorkerRuntimeSchedule(key -> "runtime.worker.heartbeat-interval".equals(key)
                    ? Optional.of(SystemSetting.builder().settingValue("25ms").build()) : Optional.empty(),
                    new JobRegistry(context));
            return schedule.createTasks(mock(WorkerRegistrationSession.class), mock(OwnedRunDispatcher.class),
                    context.getBean(WorkerSettingsPolling.class)::requestRefresh, () -> {}, () -> {});
        });
    }
}
