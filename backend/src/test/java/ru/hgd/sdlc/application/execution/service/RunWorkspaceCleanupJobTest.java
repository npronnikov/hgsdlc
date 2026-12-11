package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.Trigger;
import org.springframework.scheduling.support.CronTrigger;
import ru.hgd.sdlc.application.execution.command.CleanupWorkspacesCommand;
import ru.hgd.sdlc.application.settings.SystemSettingStore;

import java.util.List;
import java.util.concurrent.ScheduledFuture;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RunWorkspaceCleanupJobTest {

    @Test
    void reschedulesOnCronChangeAndFallsBackOnInvalidStoredCron() {
        RunWorkspaceCleanupService cleanupService = Mockito.mock(RunWorkspaceCleanupService.class);
        SystemSettingStore settingStore = Mockito.mock(SystemSettingStore.class);
        TaskScheduler taskScheduler = Mockito.mock(TaskScheduler.class);
        @SuppressWarnings("unchecked")
        ScheduledFuture<Void> future = Mockito.mock(ScheduledFuture.class);
        when(taskScheduler.schedule(any(Runnable.class), any(Trigger.class))).thenAnswer(inv -> future);
        when(settingStore.getWorkspaceCleanupCron()).thenReturn("0 0 3 * * *");
        RunWorkspaceCleanupJob job = new RunWorkspaceCleanupJob(
                () -> cleanupService.cleanupWorkspaces(new CleanupWorkspacesCommand("system")),
                settingStore::getWorkspaceCleanupCron, taskScheduler);

        job.reschedule();

        ArgumentCaptor<Trigger> triggers = ArgumentCaptor.forClass(Trigger.class);
        verify(taskScheduler, times(1)).schedule(any(Runnable.class), triggers.capture());
        assertEquals("0 0 3 * * *", ((CronTrigger) triggers.getValue()).getExpression());
        verify(future, never()).cancel(anyBoolean());

        job.reschedule();

        verify(taskScheduler, times(1)).schedule(any(Runnable.class), any(Trigger.class));

        when(settingStore.getWorkspaceCleanupCron()).thenThrow(new RuntimeException("corrupted setting"));
        job.reschedule();

        verify(future).cancel(false);
        ArgumentCaptor<Trigger> allTriggers = ArgumentCaptor.forClass(Trigger.class);
        verify(taskScheduler, times(2)).schedule(any(Runnable.class), allTriggers.capture());
        List<String> expressions = allTriggers.getAllValues().stream()
                .map(trigger -> ((CronTrigger) trigger).getExpression())
                .toList();
        assertEquals(List.of("0 0 3 * * *", RunWorkspaceCleanupJob.FALLBACK_CRON), expressions);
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
