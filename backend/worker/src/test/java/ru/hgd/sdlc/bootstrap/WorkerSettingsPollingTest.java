package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import ru.hgd.sdlc.application.execution.result.CleanupWorkspaceResult;
import ru.hgd.sdlc.application.execution.service.RunWorkspaceCleanupJob;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricSamplerJob;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricSamplerService;
import ru.hgd.sdlc.application.settings.SettingsNormalizer;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.settings.SystemSetting;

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
        var settings = mock(SettingsRepository.class);
        var firstPoll = new CountDownLatch(1);
        when(settings.findById(anyString())).thenAnswer(call -> {
            firstPoll.countDown();
            return Optional.empty();
        });

        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(WorkerSettingsPolling.class, () -> new WorkerSettingsPolling(() -> {}, settings, "60s"));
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
        var sampler = mock(ServerMetricSamplerService.class);
        var originalSample = new CountDownLatch(1);
        var updatedSample = new CountDownLatch(1);
        var updatedCleanup = new CountDownLatch(2);
        doAnswer(call -> {
            originalSample.countDown();
            return null;
        }).when(sampler).tick(7);
        doAnswer(call -> {
            updatedSample.countDown();
            return null;
        }).when(sampler).tick(14);

        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(ThreadPoolTaskScheduler.class);
            context.registerBean(RunWorkspaceCleanupJob.class, () -> new RunWorkspaceCleanupJob(() -> {
                updatedCleanup.countDown();
                return new CleanupWorkspaceResult(0, 0);
            }, store::getWorkspaceCleanupCron, context.getBean(ThreadPoolTaskScheduler.class), () -> true));
            context.registerBean(ServerMetricSamplerJob.class, () -> new ServerMetricSamplerJob(sampler, store,
                    context.getBean(ThreadPoolTaskScheduler.class), () -> true));
            context.registerBean(WorkerSettingsPolling.class, () -> new WorkerSettingsPolling(() -> {}, latestSettings,
                    "25ms", Map.of(
                            "workspace", context.getBean(RunWorkspaceCleanupJob.class)::reschedule,
                            "metrics", context.getBean(ServerMetricSamplerJob.class)::reschedule)));
            context.refresh();

            var workspace = context.getBean(RunWorkspaceCleanupJob.class);
            var metrics = context.getBean(ServerMetricSamplerJob.class);
            assertThat(workspace.effectiveSchedule()).isEqualTo("0 0 * * * *");
            assertThat(metrics.effectiveSchedule()).isEqualTo("PT10S");
            assertThat(originalSample.await(5, TimeUnit.SECONDS)).isTrue();

            storedValues.set(Map.of("runtime.workspace_cleanup_cron", "* * * * * *",
                    "runtime.server_metric_interval_seconds", "5", "runtime.server_metric_retention_days", "14"));

            assertThat(updatedSample.await(4, TimeUnit.SECONDS)).isTrue();
            assertThat(updatedCleanup.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(workspace.effectiveSchedule()).isEqualTo("* * * * * *");
            assertThat(metrics.effectiveSchedule()).isEqualTo("PT5S");
        }
    }

    @Test
    void oneTimerFailureLeavesOtherRefreshesAndPeriodicRetryRunning() throws InterruptedException {
        var settings = mock(SettingsRepository.class);
        var executionRefreshes = new AtomicInteger();
        var failingRefreshes = new AtomicInteger();
        var independentTimer = new CountDownLatch(2);
        var recoveredTimer = new CountDownLatch(1);
        try (var polling = new WorkerSettingsPolling(executionRefreshes::incrementAndGet, settings, "25ms", Map.of(
                "independent", independentTimer::countDown,
                "temporarily failing", () -> {
                    if (failingRefreshes.incrementAndGet() == 1) {
                        throw new IllegalStateException("unavailable");
                    }
                    recoveredTimer.countDown();
                }))) {
            polling.startPolling();

            assertThat(recoveredTimer.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(independentTimer.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(executionRefreshes.get()).isGreaterThanOrEqualTo(2);
        }
    }

    @Test
    void closingDuringTheIntervalLookupPreventsFurtherPolls() throws InterruptedException {
        var settings = mock(SettingsRepository.class);
        var pollingRef = new AtomicReference<WorkerSettingsPolling>();
        var closedDuringLookup = new CountDownLatch(1);
        var refreshCount = new AtomicInteger();
        when(settings.findById(anyString())).thenAnswer(call -> {
            pollingRef.get().close();
            closedDuringLookup.countDown();
            return Optional.empty();
        });
        try (var polling = new WorkerSettingsPolling(refreshCount::incrementAndGet, settings, "25ms")) {
            pollingRef.set(polling);
            polling.startPolling();

            assertThat(closedDuringLookup.await(5, TimeUnit.SECONDS)).isTrue();
            polling.requestRefresh();
            assertThat(polling.effectiveSchedule()).isNull();
            assertThat(refreshCount.get()).isOne();
        }
    }
}
