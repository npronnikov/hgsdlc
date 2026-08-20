package ru.hgd.sdlc.application.serverstate.service;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.scheduling.TaskScheduler;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricSamplerJob;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricSamplerService;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Duration;
import java.util.concurrent.ScheduledFuture;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ServerMetricSamplerJobTest {

    @Test
    void reschedulesOnIntervalChangeAndFallsBackOnBrokenValue() {
        ServerMetricSamplerService samplerService = Mockito.mock(ServerMetricSamplerService.class);
        SystemSettingStore settingStore = Mockito.mock(SystemSettingStore.class);
        TaskScheduler taskScheduler = Mockito.mock(TaskScheduler.class);
        @SuppressWarnings("unchecked")
        ScheduledFuture<?> future = Mockito.mock(ScheduledFuture.class);
        when(taskScheduler.scheduleAtFixedRate(any(Runnable.class), any(Duration.class))).thenAnswer(inv -> future);
        when(settingStore.getServerMetricIntervalSeconds()).thenReturn(30);
        ServerMetricSamplerJob job = new ServerMetricSamplerJob(samplerService, settingStore, taskScheduler);

        job.reschedule();

        verify(taskScheduler, times(1)).scheduleAtFixedRate(any(Runnable.class), eq(Duration.ofSeconds(30)));
        verify(future, never()).cancel(anyBoolean());

        job.reschedule();

        verify(taskScheduler, times(1)).scheduleAtFixedRate(any(Runnable.class), any(Duration.class));

        when(settingStore.getServerMetricIntervalSeconds()).thenThrow(new ValidationException("broken setting"));
        job.reschedule();

        verify(future).cancel(false);
        verify(taskScheduler, times(2)).scheduleAtFixedRate(any(Runnable.class), any(Duration.class));
        verify(taskScheduler).scheduleAtFixedRate(
                any(Runnable.class),
                eq(Duration.ofSeconds(ServerMetricSamplerJob.FALLBACK_INTERVAL_SECONDS))
        );
    }

    @Test
    void tickDelegatesToServiceAndSwallowsFailures() {
        ServerMetricSamplerService samplerService = Mockito.mock(ServerMetricSamplerService.class);
        SystemSettingStore settingStore = Mockito.mock(SystemSettingStore.class);
        TaskScheduler taskScheduler = Mockito.mock(TaskScheduler.class);
        when(settingStore.getServerMetricIntervalSeconds()).thenReturn(10);
        ServerMetricSamplerJob job = new ServerMetricSamplerJob(samplerService, settingStore, taskScheduler);

        job.tick();
        verify(samplerService).tick();

        doThrow(new RuntimeException("sample boom")).when(samplerService).tick();
        assertDoesNotThrow(job::tick);
    }
}
