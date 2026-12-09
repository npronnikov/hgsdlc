package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.scheduling.support.SimpleTriggerContext;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkerRuntimeScheduleTest {
    @Test
    void workerUsesIndependentTimersAndReadsNewIntervalsAfterCompletion() {
        var settings = mock(SystemSettingStore.class);
        var registry = mock(WorkerRegistryRepository.class);
        var routes = mock(WorkerRouteDirectory.class);
        var worker = mock(WorkerRegistrationSession.class);
        var dispatcher = mock(OwnedRunDispatcher.class);
        var snapshots = mock(Runnable.class);
        var schedule = new WorkerRuntimeSchedule(settings, registry, routes);
        var tasks = new ScheduledTaskRegistrar();
        schedule.registerWorkerTasks(tasks, worker, dispatcher);
        schedule.registerRouteRefresh(tasks);
        schedule.registerFailureSnapshotRecovery(tasks, snapshots);

        var registered = tasks.getTriggerTaskList();
        assertEquals(5, registered.size());
        var completed = Instant.parse("2026-01-01T10:00:10Z");
        var context = new SimpleTriggerContext(completed.minusSeconds(12), completed.minusSeconds(8), completed);
        assertEquals(completed.plusSeconds(60), registered.get(0).getTrigger().nextExecution(context));
        assertEquals(completed.plusSeconds(30), registered.get(1).getTrigger().nextExecution(context));
        assertEquals(completed.plusSeconds(60), registered.get(2).getTrigger().nextExecution(context));
        assertEquals(completed.plusSeconds(60), registered.get(3).getTrigger().nextExecution(context));
        assertEquals(completed.plusSeconds(30), registered.get(4).getTrigger().nextExecution(context));

        when(settings.findSetting("runtime.worker.queue-poll-interval")).thenReturn(setting("5s"));
        when(settings.findSetting("runtime.worker.heartbeat-stale-after")).thenReturn(setting("3m"));
        when(settings.findSetting("runtime.worker.registry-refresh-interval")).thenReturn(setting("9s"));
        assertEquals(completed.plusSeconds(5), registered.get(1).getTrigger().nextExecution(context));
        assertEquals(completed.plusSeconds(9), registered.get(3).getTrigger().nextExecution(context));
        assertEquals(completed.plusSeconds(5), registered.get(4).getTrigger().nextExecution(context));

        registered.forEach(task -> task.getRunnable().run());
        verify(worker).heartbeat();
        verify(dispatcher).poll(anyInt());
        verify(registry).findStaleHeartbeats(Duration.ofMinutes(3), null, 100);
        verify(routes).refresh();
        verify(snapshots).run();
    }

    private Optional<SystemSetting> setting(String value) {
        return Optional.of(SystemSetting.builder().settingValue(value).build());
    }
}
