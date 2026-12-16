package ru.hgd.sdlc.bootstrap.scheduling;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.scheduling.support.SimpleTriggerContext;
import ru.hgd.sdlc.domain.serverstate.SystemJobSchedule.Timing;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JobRegistryTest {
    @Test
    void runsOnConfiguredSchedulerAndContinuesAfterAFailedTick() throws InterruptedException {
        var ticks = new CountDownLatch(3);
        var attempts = new AtomicInteger();
        var entered = new CountDownLatch(1);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(SchedulingConfiguration.class);
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("short delays", Map.of(
                    "runtime.pr-queue.interval-ms", "20", "runtime.pr-queue.initial-delay-ms", "300")));
            context.registerBean("taskScheduler", ThreadPoolTaskScheduler.class, () -> {
                var scheduler = new ThreadPoolTaskScheduler();
                scheduler.setThreadNamePrefix("system-job-test-");
                return scheduler;
            });
            context.registerBean(JobRegistry.class, () -> {
                var jobs = new JobRegistry(context);
                jobs.fixedDelay(SystemJobs.PR_QUEUE, () -> {
                    attempts.incrementAndGet();
                    if (entered.getCount() != 0) {
                        entered.countDown();
                        throw new IllegalStateException("test tick");
                    }
                    if (Thread.currentThread().getName().startsWith("system-job-test-")) {
                        ticks.countDown();
                    }
                });
                return jobs;
            });
            context.registerBean("startedBeforeRefresh", Boolean.class, () -> {
                context.getBean(JobRegistry.class);
                return entered.getCount() == 0;
            });
            context.refresh();
            var jobs = context.getBean(JobRegistry.class);
            assertFalse(context.getBean("startedBeforeRefresh", Boolean.class));
            assertEquals(1, jobs.registrations().size());
            assertEquals("PT0.02S / initial delay PT0.3S", jobs.registrations().getFirst().effectiveSchedule().get());
            assertEquals(20L, jobs.schedules().getFirst().timing().intervalMillis());
            context.publishEvent(new ContextRefreshedEvent(context));
            assertEquals(1, jobs.registrations().size());
            assertTrue(ticks.await(5, TimeUnit.SECONDS));
            jobs.close();
            assertTrue(jobs.registrations().isEmpty());
            assertTrue(attempts.get() >= 4);
        }
    }

    @Test
    void detectsDuplicateNamesAcrossExecutors() {
        try (var context = new AnnotationConfigApplicationContext()) {
            var jobs = new JobRegistry(context);
            jobs.fixedDelay(SystemJobs.PR_QUEUE, () -> {});
            var duplicate = SystemJobs.PR_QUEUE.job().onExecutor("dedicated");
            var timing = Timing.fixedDelay(Duration.ofSeconds(30), null);
            assertThrows(IllegalStateException.class, () -> jobs.track(duplicate, () -> timing));
            jobs.close();
            assertThrows(IllegalStateException.class, () -> jobs.track(SystemJobs.WORKER_HEARTBEAT, () -> timing));
        }
    }

    @Test
    void closesBeforeFirstTickAndIgnoresAClosingEventFromAnotherContext() {
        var callback = new AtomicReference<Runnable>();
        var invocations = new AtomicInteger();
        var scheduler = mock(TaskScheduler.class);
        var future = mock(ScheduledFuture.class);
        when(scheduler.getClock()).thenReturn(Clock.systemUTC());
        when(scheduler.scheduleWithFixedDelay(any(Runnable.class), any(Instant.class), any(Duration.class)))
                .thenAnswer(call -> {
                    callback.set(call.getArgument(0));
                    return future;
                });
        try (var context = new AnnotationConfigApplicationContext(); var other = new AnnotationConfigApplicationContext()) {
            context.register(SchedulingConfiguration.class);
            context.registerBean("taskScheduler", TaskScheduler.class, () -> scheduler);
            context.registerBean(JobRegistry.class, () -> {
                var jobs = new JobRegistry(context);
                jobs.fixedDelay(SystemJobs.PR_QUEUE, invocations::incrementAndGet);
                return jobs;
            });
            context.refresh();
            var jobs = context.getBean(JobRegistry.class);
            context.publishEvent(new ContextClosedEvent(other));
            assertEquals(1, jobs.registrations().size());
            context.close();
            callback.get().run();
            verify(future).cancel(false);
            assertEquals(0, invocations.get());
        }
    }

    @Test
    void calendarDelayUsesLegacyKeysOnlyWhenPrimaryKeysAreAbsent() {
        var environment = new MockEnvironment();
        var definition = SystemJobs.RUN_SCHEDULE_DISPATCH;
        assertEquals(Duration.ofSeconds(30), definition.resolveInterval(environment));
        assertEquals(Duration.ofSeconds(10), definition.resolveInitialDelay(environment));
        environment.setProperty("runtime.schedule.dispatch-interval-ms", "130");
        environment.setProperty("runtime.schedule.dispatch-initial-delay-ms", "120");
        assertEquals(Duration.ofMillis(130), definition.resolveInterval(environment));
        assertEquals(Duration.ofMillis(120), definition.resolveInitialDelay(environment));
        environment.setProperty("runtime.scheduler.run-schedules.dispatch-interval-ms", "50");
        environment.setProperty("runtime.scheduler.run-schedules.dispatch-initial-delay-ms", "20");
        assertEquals(Duration.ofMillis(50), definition.resolveInterval(environment));
        assertEquals(Duration.ofMillis(20), definition.resolveInitialDelay(environment));
    }

    @Test
    void evidenceAndJudgeBothDefaultToThirtySeconds() {
        var environment = new MockEnvironment();
        assertEquals(Duration.ofSeconds(30), SystemJobs.BENCHMARK_EVIDENCE.resolveInterval(environment));
        assertEquals(Duration.ofSeconds(30), SystemJobs.BENCHMARK_JUDGE.resolveInterval(environment));
    }

    @Test
    void workerMetricPruneFiresDailyAtFourInTheSchedulerZone() {
        var clock = Clock.fixed(Instant.parse("2026-12-16T00:00:00Z"), ZoneId.of("Europe/Moscow"));
        var trigger = new CronTrigger(SystemJobs.WORKER_METRIC_PRUNE.expression());
        var context = new SimpleTriggerContext(clock);
        var first = trigger.nextExecution(context);
        assertEquals(Instant.parse("2026-12-16T01:00:00Z"), first);
        context.update(first, first, first.plusMillis(100));
        assertEquals(Instant.parse("2026-12-17T01:00:00Z"), trigger.nextExecution(context));
    }

    @Test
    void chatExpiryFiresEveryHourInTheSchedulerZone() {
        var fixedClock = Clock.fixed(Instant.parse("2026-12-15T07:00:00Z"), ZoneId.of("Europe/Moscow"));
        var trigger = new CronTrigger(SystemJobs.ASSISTANT_CHAT_EXPIRY.expression());
        var context = new SimpleTriggerContext(fixedClock);
        var first = trigger.nextExecution(context);
        assertEquals(Instant.parse("2026-12-15T07:11:00Z"), first);
        context.update(first, first, first.plusMillis(100));
        assertEquals(Instant.parse("2026-12-15T08:11:00Z"), trigger.nextExecution(context));
    }

    @EnableScheduling
    static class SchedulingConfiguration {
    }
}
