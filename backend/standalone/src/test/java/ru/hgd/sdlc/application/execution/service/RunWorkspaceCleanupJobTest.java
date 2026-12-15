package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.Trigger;
import org.springframework.scheduling.support.CronTrigger;
import ru.hgd.sdlc.application.execution.command.CleanupWorkspacesCommand;
import ru.hgd.sdlc.application.settings.RuntimeSettingsUpdatedEvent;
import ru.hgd.sdlc.application.settings.SystemSettingStore;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RunWorkspaceCleanupJobTest {

    @Test
    void retriesTheSameCronAndKeepsItsOriginalRegistrationUntilReplacementSucceeds() {
        RunWorkspaceCleanupService cleanupService = Mockito.mock(RunWorkspaceCleanupService.class);
        SystemSettingStore settingStore = Mockito.mock(SystemSettingStore.class);
        TaskScheduler taskScheduler = Mockito.mock(TaskScheduler.class);
        @SuppressWarnings("unchecked")
        ScheduledFuture<Void> original = Mockito.mock(ScheduledFuture.class);
        @SuppressWarnings("unchecked")
        ScheduledFuture<Void> replacement = Mockito.mock(ScheduledFuture.class);
        when(taskScheduler.schedule(any(Runnable.class), any(Trigger.class)))
                .thenAnswer(invocation -> original)
                .thenThrow(new RejectedExecutionException())
                .thenReturn(null)
                .thenAnswer(invocation -> replacement);
        when(settingStore.getWorkspaceCleanupCron()).thenReturn("0 0 3 * * *");
        RunWorkspaceCleanupJob job = new RunWorkspaceCleanupJob(
                () -> cleanupService.cleanupWorkspaces(new CleanupWorkspacesCommand("system")),
                settingStore::getWorkspaceCleanupCron, taskScheduler);

        job.reschedule();

        ArgumentCaptor<Trigger> triggers = ArgumentCaptor.forClass(Trigger.class);
        verify(taskScheduler, times(1)).schedule(any(Runnable.class), triggers.capture());
        assertEquals("0 0 3 * * *", ((CronTrigger) triggers.getValue()).getExpression());
        verify(original, never()).cancel(anyBoolean());

        job.reschedule();

        verify(taskScheduler, times(1)).schedule(any(Runnable.class), any(Trigger.class));

        when(settingStore.getWorkspaceCleanupCron()).thenThrow(new RuntimeException("corrupted setting"));
        job.reschedule();
        assertEquals("0 0 3 * * *", job.effectiveSchedule());
        verify(taskScheduler, times(1)).schedule(any(Runnable.class), any(Trigger.class));

        doReturn("0 30 3 * * *").when(settingStore).getWorkspaceCleanupCron();
        job.reschedule();
        job.reschedule();
        verify(original, never()).cancel(anyBoolean());
        assertEquals("0 0 3 * * *", job.effectiveSchedule());

        job.reschedule();
        verify(original).cancel(false);
        assertEquals("0 30 3 * * *", job.effectiveSchedule());
        verify(taskScheduler, times(4)).schedule(any(Runnable.class), any(Trigger.class));

        job.stop();
        assertNull(job.effectiveSchedule());
        verify(replacement).cancel(false);
    }

    @Test
    void failedStartupReadWaitsForSettingsUpdate() {
        var cleanupService = Mockito.mock(RunWorkspaceCleanupService.class);
        var settingStore = Mockito.mock(SystemSettingStore.class);
        var taskScheduler = Mockito.mock(TaskScheduler.class);
        when(settingStore.getWorkspaceCleanupCron()).thenThrow(new RuntimeException("database unavailable"));
        when(taskScheduler.schedule(any(Runnable.class), any(Trigger.class)))
                .thenAnswer(invocation -> Mockito.mock(ScheduledFuture.class));
        var job = new RunWorkspaceCleanupJob(() -> cleanupService.cleanupWorkspaces(new CleanupWorkspacesCommand("system")),
                settingStore::getWorkspaceCleanupCron, taskScheduler);
        job.reschedule();

        assertNull(job.effectiveSchedule());
        verify(taskScheduler, never()).schedule(any(Runnable.class), any(Trigger.class));

        doReturn("0 0 * * * *").when(settingStore).getWorkspaceCleanupCron();
        job.onRuntimeSettingsUpdated(new RuntimeSettingsUpdatedEvent(false));
        assertEquals("0 0 * * * *", job.effectiveSchedule());
    }

    @Test
    void cleanupFailureIsSwallowedToKeepSchedulerAlive() {
        RunWorkspaceCleanupService cleanupService = Mockito.mock(RunWorkspaceCleanupService.class);
        SystemSettingStore settingStore = Mockito.mock(SystemSettingStore.class);
        TaskScheduler taskScheduler = Mockito.mock(TaskScheduler.class);
        when(settingStore.getWorkspaceCleanupCron()).thenReturn("0 0 * * * *");
        RunWorkspaceCleanupJob job = new RunWorkspaceCleanupJob(
                () -> cleanupService.cleanupWorkspaces(new CleanupWorkspacesCommand("system")),
                settingStore::getWorkspaceCleanupCron, taskScheduler);
        when(cleanupService.cleanupWorkspaces(any()))
                .thenThrow(new RuntimeException("cleanup boom"));

        assertDoesNotThrow(job::cleanupWorkspaces);
    }
}
