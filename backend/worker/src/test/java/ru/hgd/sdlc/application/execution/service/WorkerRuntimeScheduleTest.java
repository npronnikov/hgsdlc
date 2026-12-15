package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.scheduling.support.SimpleTriggerContext;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.bootstrap.WorkerRuntimeSchedule;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class WorkerRuntimeScheduleTest {
    @Test
    void workerUsesIndependentTimersAndReadsNewIntervalsAfterCompletion() {
        Map<String, SystemSetting> settings = new HashMap<>();
        var registry = mock(WorkerRegistryRepository.class);
        var routes = mock(WorkerRouteDirectory.class);
        var worker = mock(WorkerRegistrationSession.class);
        var dispatcher = mock(OwnedRunDispatcher.class);
        var snapshots = mock(Runnable.class);
        var schedule = new WorkerRuntimeSchedule(key -> Optional.ofNullable(settings.get(key)), registry, routes,
                new JobRegistry(new GenericApplicationContext()));
        var tasks = schedule.createTasks(worker, dispatcher, () -> {}, snapshots, Duration.ofSeconds(5));
        try {
            var registered = tasks.getTriggerTaskList();
            assertEquals(5, registered.size());
            var completed = Instant.parse("2026-01-01T10:00:10Z");
            var context = new SimpleTriggerContext(completed.minusSeconds(12), completed.minusSeconds(8), completed);
            assertEquals(completed.plusSeconds(60), registered.get(0).getTrigger().nextExecution(context));
            assertEquals(completed.plusSeconds(30), registered.get(1).getTrigger().nextExecution(context));
            assertEquals(completed.plusSeconds(60), registered.get(2).getTrigger().nextExecution(context));
            assertEquals(completed.plusSeconds(30), registered.get(3).getTrigger().nextExecution(context));
            assertEquals(completed.plusSeconds(60), registered.get(4).getTrigger().nextExecution(context));

            settings.put("runtime.worker.queue-poll-interval", setting("5s"));
            settings.put("runtime.worker.heartbeat-stale-after", setting("3m"));
            settings.put("runtime.worker.registry-refresh-interval", setting("9s"));
            assertEquals(completed.plusSeconds(5), registered.get(1).getTrigger().nextExecution(context));
            assertEquals(completed.plusSeconds(5), registered.get(3).getTrigger().nextExecution(context));
            assertEquals(completed.plusSeconds(9), registered.get(4).getTrigger().nextExecution(context));

            registered.forEach(task -> task.getRunnable().run());
            verify(worker).heartbeat();
            verify(dispatcher).poll(anyInt());
            verify(registry).findStaleHeartbeats(Duration.ofMinutes(3), null, 100);
            verify(routes).refresh();
            verify(snapshots).run();
        } finally {
            tasks.destroy();
        }
    }

    private SystemSetting setting(String value) {
        return SystemSetting.builder().settingValue(value).build();
    }
}
