package ru.hgd.sdlc.bootstrap.scheduling;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.core.env.MapPropertySource;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import ru.hgd.sdlc.domain.serverstate.SystemJobSchedule.Timing;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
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
                    "test.acp-cleanup.interval-ms", "20", "test.acp-cleanup.initial-delay-ms", "300")));
            context.registerBean("taskScheduler", ThreadPoolTaskScheduler.class, () -> {
                var scheduler = new ThreadPoolTaskScheduler();
                scheduler.setThreadNamePrefix("system-job-test-");
                return scheduler;
            });
            context.registerBean(JobRegistry.class, () -> {
                var jobs = new JobRegistry(context);
                var cleanup = new SystemJobs.FixedDelay(SystemJobs.ACP_DEFERRED_CLEANUP.job(),
                        "${test.acp-cleanup.interval-ms}", "${test.acp-cleanup.initial-delay-ms}");
                jobs.fixedDelay(cleanup, () -> {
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
            jobs.fixedDelay(SystemJobs.ACP_DEFERRED_CLEANUP, () -> {});
            var duplicate = SystemJobs.ACP_DEFERRED_CLEANUP.job().onExecutor("dedicated");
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
                jobs.fixedDelay(SystemJobs.ACP_DEFERRED_CLEANUP, invocations::incrementAndGet);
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

    @EnableScheduling
    static class SchedulingConfiguration {
    }
}
