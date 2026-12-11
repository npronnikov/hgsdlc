package ru.hgd.sdlc.application.serverstate.service;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.scheduling.TaskScheduler;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSettings;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Duration;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ServerMetricSamplerJobTest {

    @Test
    void startsSamplingAfterSingletonInitialization() {
        var sampler = Mockito.mock(ServerMetricSamplerService.class);
        var settings = Mockito.mock(ServerMetricSettings.class);
        var scheduler = Mockito.mock(TaskScheduler.class);
        var lastSingletonInitialized = new AtomicBoolean();
        when(settings.getServerMetricIntervalSeconds()).thenAnswer(call -> {
            assertTrue(lastSingletonInitialized.get(), "Sampling must not read settings during singleton initialization");
            return 15;
        });
        when(settings.getServerMetricRetentionDays()).thenReturn(7);

        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(ServerMetricSamplerJob.class,
                    () -> new ServerMetricSamplerJob(sampler, settings, scheduler));
            context.registerBean("lastSingleton", Object.class, () -> {
                lastSingletonInitialized.set(true);
                return new Object();
            });

            context.refresh();

            verify(scheduler).scheduleAtFixedRate(any(Runnable.class), eq(Duration.ofSeconds(15)));
        }
    }

    @Test
    void reschedulesOnIntervalChangeAndFallsBackOnBrokenValue() {
        ServerMetricSamplerService samplerService = Mockito.mock(ServerMetricSamplerService.class);
        ServerMetricSettings settings = Mockito.mock(ServerMetricSettings.class);
        TaskScheduler taskScheduler = Mockito.mock(TaskScheduler.class);
        @SuppressWarnings("unchecked")
        ScheduledFuture<?> future = Mockito.mock(ScheduledFuture.class);
        when(taskScheduler.scheduleAtFixedRate(any(Runnable.class), any(Duration.class))).thenAnswer(inv -> future);
        when(settings.getServerMetricIntervalSeconds()).thenReturn(30);
        when(settings.getServerMetricRetentionDays()).thenReturn(7);
        ServerMetricSamplerJob job = new ServerMetricSamplerJob(samplerService, settings, taskScheduler);

        job.reschedule();

        verify(taskScheduler, times(1)).scheduleAtFixedRate(any(Runnable.class), eq(Duration.ofSeconds(30)));
        verify(future, never()).cancel(anyBoolean());

        job.reschedule();

        verify(taskScheduler, times(1)).scheduleAtFixedRate(any(Runnable.class), any(Duration.class));

        when(settings.getServerMetricIntervalSeconds()).thenThrow(new ValidationException("broken setting"));
        job.reschedule();

        verify(future).cancel(false);
        verify(taskScheduler, times(2)).scheduleAtFixedRate(any(Runnable.class), any(Duration.class));
        verify(taskScheduler).scheduleAtFixedRate(
                any(Runnable.class),
                eq(Duration.ofSeconds(ServerMetricSamplerJob.FALLBACK_INTERVAL_SECONDS))
        );
    }

    @Test
    void retentionReadPerRescheduleAndKeepsLastValidOnBrokenValue() {
        ServerMetricSamplerService samplerService = Mockito.mock(ServerMetricSamplerService.class);
        ServerMetricSettings settings = Mockito.mock(ServerMetricSettings.class);
        TaskScheduler taskScheduler = Mockito.mock(TaskScheduler.class);
        @SuppressWarnings("unchecked")
        ScheduledFuture<?> future = Mockito.mock(ScheduledFuture.class);
        when(taskScheduler.scheduleAtFixedRate(any(Runnable.class), any(Duration.class))).thenAnswer(inv -> future);
        when(settings.getServerMetricIntervalSeconds()).thenReturn(10);
        when(settings.getServerMetricRetentionDays()).thenReturn(14);
        ServerMetricSamplerJob job = new ServerMetricSamplerJob(samplerService, settings, taskScheduler);

        job.reschedule();
        job.tick();
        verify(samplerService).tick(14);

        when(settings.getServerMetricRetentionDays()).thenThrow(new ValidationException("broken retention"));
        job.reschedule();
        job.tick();
        verify(samplerService, times(2)).tick(14);
    }

    @Test
    void tickDelegatesToServiceWithStartupRetentionAndSwallowsFailures() {
        ServerMetricSamplerService samplerService = Mockito.mock(ServerMetricSamplerService.class);
        ServerMetricSettings settings = Mockito.mock(ServerMetricSettings.class);
        TaskScheduler taskScheduler = Mockito.mock(TaskScheduler.class);
        when(settings.getServerMetricIntervalSeconds()).thenReturn(10);
        ServerMetricSamplerJob job = new ServerMetricSamplerJob(samplerService, settings, taskScheduler);

        job.tick();
        verify(samplerService).tick(ServerMetricSamplerJob.FALLBACK_RETENTION_DAYS);

        doThrow(new RuntimeException("sample boom")).when(samplerService).tick(anyInt());
        assertDoesNotThrow(job::tick);
    }
}
