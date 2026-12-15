package ru.hgd.sdlc.application.serverstate.service;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.scheduling.TaskScheduler;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSettings;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSettings.Schedule;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Duration;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ServerMetricSamplerJobTest {

    @Test
    void startsSamplingAfterSingletonInitialization() {
        var sampler = Mockito.mock(ServerMetricSamplerService.class);
        var settings = Mockito.mock(ServerMetricSettings.class);
        var scheduler = Mockito.mock(TaskScheduler.class);
        var lastSingletonInitialized = new AtomicBoolean();
        when(settings.readSchedule()).thenAnswer(call -> {
            assertTrue(lastSingletonInitialized.get(), "Sampling must not read settings during singleton initialization");
            return new Schedule(15, 7);
        });
        when(scheduler.scheduleAtFixedRate(any(Runnable.class), any(Duration.class)))
                .thenAnswer(invocation -> Mockito.mock(ScheduledFuture.class));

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
    void rejectedIntervalChangeKeepsBothOldSettingsUntilTheSameUpdateSucceeds() {
        ServerMetricSamplerService samplerService = Mockito.mock(ServerMetricSamplerService.class);
        ServerMetricSettings settings = Mockito.mock(ServerMetricSettings.class);
        TaskScheduler taskScheduler = Mockito.mock(TaskScheduler.class);
        var original = Mockito.mock(ScheduledFuture.class);
        var replacement = Mockito.mock(ScheduledFuture.class);
        when(taskScheduler.scheduleAtFixedRate(any(Runnable.class), eq(Duration.ofSeconds(30))))
                .thenAnswer(invocation -> original);
        when(taskScheduler.scheduleAtFixedRate(any(Runnable.class), eq(Duration.ofSeconds(45))))
                .thenThrow(new RejectedExecutionException())
                .thenAnswer(invocation -> replacement);
        when(settings.readSchedule()).thenReturn(new Schedule(30, 7));
        ServerMetricSamplerJob job = new ServerMetricSamplerJob(samplerService, settings, taskScheduler);

        job.reschedule();

        var originalCallback = ArgumentCaptor.forClass(Runnable.class);
        verify(taskScheduler).scheduleAtFixedRate(originalCallback.capture(), eq(Duration.ofSeconds(30)));
        when(settings.readSchedule()).thenReturn(new Schedule(45, 14));
        job.reschedule();
        assertEquals("PT30S", job.effectiveSchedule());
        verify(original, never()).cancel(anyBoolean());
        originalCallback.getValue().run();
        verify(samplerService).tick(7);

        job.reschedule();
        assertEquals("PT45S", job.effectiveSchedule());
        verify(original).cancel(false);
        originalCallback.getValue().run();
        verify(samplerService).tick(7);
        var replacementCallbacks = ArgumentCaptor.forClass(Runnable.class);
        verify(taskScheduler, times(2)).scheduleAtFixedRate(replacementCallbacks.capture(), eq(Duration.ofSeconds(45)));
        replacementCallbacks.getValue().run();
        verify(samplerService).tick(14);

        job.stop();
        verify(replacement).cancel(false);
        replacementCallbacks.getValue().run();
        verify(samplerService).tick(14);
    }

    @Test
    void retentionOnlyChangeReusesCallbackAndReadErrorsKeepLastSettings() {
        ServerMetricSamplerService samplerService = Mockito.mock(ServerMetricSamplerService.class);
        ServerMetricSettings settings = Mockito.mock(ServerMetricSettings.class);
        TaskScheduler taskScheduler = Mockito.mock(TaskScheduler.class);
        var future = Mockito.mock(ScheduledFuture.class);
        when(taskScheduler.scheduleAtFixedRate(any(Runnable.class), any(Duration.class))).thenAnswer(inv -> future);
        when(settings.readSchedule()).thenReturn(new Schedule(10, 14));
        ServerMetricSamplerJob job = new ServerMetricSamplerJob(samplerService, settings, taskScheduler);

        job.reschedule();
        var callback = ArgumentCaptor.forClass(Runnable.class);
        verify(taskScheduler).scheduleAtFixedRate(callback.capture(), eq(Duration.ofSeconds(10)));
        callback.getValue().run();
        verify(samplerService).tick(14);

        when(settings.readSchedule()).thenReturn(new Schedule(10, 30));
        job.reschedule();
        callback.getValue().run();
        verify(samplerService).tick(30);

        when(settings.readSchedule()).thenThrow(new ValidationException("broken metric settings"));
        job.reschedule();
        callback.getValue().run();
        job.pruneWorkerSamples();
        verify(samplerService, times(2)).tick(30);
        verify(samplerService).pruneWorkerSamples(30);
        verify(future, never()).cancel(anyBoolean());
        verify(taskScheduler).scheduleAtFixedRate(any(Runnable.class), any(Duration.class));
    }

    @Test
    void samplingAndPruningWaitForTheFirstValidReadAndSamplingSwallowsFailures() {
        ServerMetricSamplerService samplerService = Mockito.mock(ServerMetricSamplerService.class);
        ServerMetricSettings settings = Mockito.mock(ServerMetricSettings.class);
        TaskScheduler taskScheduler = Mockito.mock(TaskScheduler.class);
        when(settings.readSchedule()).thenThrow(new ValidationException("unreadable metric settings"));
        when(taskScheduler.scheduleAtFixedRate(any(Runnable.class), any(Duration.class)))
                .thenAnswer(invocation -> Mockito.mock(ScheduledFuture.class));
        ServerMetricSamplerJob job = new ServerMetricSamplerJob(samplerService, settings, taskScheduler);

        job.reschedule();
        job.pruneWorkerSamples();
        assertNull(job.effectiveSchedule());
        verifyNoInteractions(taskScheduler, samplerService);

        doReturn(new Schedule(10, 7)).when(settings).readSchedule();
        job.reschedule();
        var callback = ArgumentCaptor.forClass(Runnable.class);
        verify(taskScheduler).scheduleAtFixedRate(callback.capture(), eq(Duration.ofSeconds(10)));
        job.pruneWorkerSamples();
        verify(samplerService).pruneWorkerSamples(7);

        doThrow(new RuntimeException("sample boom")).when(samplerService).tick(anyInt());
        assertDoesNotThrow(callback.getValue()::run);
    }
}
