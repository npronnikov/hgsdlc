package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

class WorkerRuntimeScheduleTest {
    @Test
    void externalGatePollingUsesItsOwnThreadAndThirtySecondDelay() throws Exception {
        var thread = new CompletableFuture<String>();
        try (var context = new AnnotationConfigApplicationContext()) {
            var jobs = new JobRegistry(context);
            context.registerBean(ScheduledTaskRegistrar.class, () -> WorkerRuntimeSchedule.createExternalGatePollTasks(
                    jobs, () -> thread.complete(Thread.currentThread().getName())));
            context.refresh();

            var tasks = context.getBean(ScheduledTaskRegistrar.class);
            assertThat(tasks.getFixedDelayTaskList()).singleElement().satisfies(
                    task -> assertThat(task.getIntervalDuration()).isEqualTo(Duration.ofSeconds(30)));
            assertThat(thread.get(5, TimeUnit.SECONDS)).startsWith("owned-external-gate-timer-");
        }
    }

    @Test
    void timersWaitForSingletonInitializationAndTheRunQueuePollsRepeatedly() throws InterruptedException {
        var cadenceLookup = new CountDownLatch(1);
        var queuePolls = new CountDownLatch(2);
        var dispatcher = mock(OwnedRunDispatcher.class);
        doAnswer(call -> {
            queuePolls.countDown();
            return null;
        }).when(dispatcher).poll(100);
        try (var context = new AnnotationConfigApplicationContext()) {
            var schedule = new WorkerRuntimeSchedule(key -> {
                if (key.equals("runtime.worker.heartbeat-interval")) {
                    cadenceLookup.countDown();
                }
                if (key.equals(SystemJobs.QUEUE_INTERVAL.key())) {
                    return Optional.of(SystemSetting.builder().settingValue("10ms").build());
                }
                return Optional.empty();
            }, new JobRegistry(context), Duration.ofMinutes(1));
            context.registerBean(ScheduledTaskRegistrar.class, () -> schedule.createTasks(
                    mock(WorkerRegistrationSession.class), dispatcher, () -> {}, () -> {}, () -> {}));
            context.registerBean("tasksScheduledDuringInitialization", Boolean.class,
                    () -> !context.getBean(ScheduledTaskRegistrar.class).getScheduledTasks().isEmpty());
            context.refresh();

            assertThat(context.getBean("tasksScheduledDuringInitialization", Boolean.class)).isFalse();
            assertThat(cadenceLookup.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(queuePolls.await(5, TimeUnit.SECONDS)).isTrue();
        }
    }
}
