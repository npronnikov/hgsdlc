package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.scheduling.support.SimpleTriggerContext;
import ru.hgd.sdlc.bootstrap.WorkerRuntimeSchedule;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;

class WorkerRuntimeScheduleTest {
    @Test
    void workerUsesIndependentTimersAndReadsNewIntervalsAfterCompletion() {
        Map<String, SystemSetting> settings = new HashMap<>();
        var worker = mock(WorkerRegistrationSession.class);
        var dispatcher = mock(OwnedRunDispatcher.class);
        var refresh = mock(Runnable.class);
        var shutdown = mock(Runnable.class);
        var modelDiscovery = mock(Runnable.class);
        var schedule = new WorkerRuntimeSchedule(key -> Optional.ofNullable(settings.get(key)),
                new JobRegistry(new GenericApplicationContext()), Duration.ofMinutes(1));
        var tasks = schedule.createTasks(worker, dispatcher, refresh, shutdown, modelDiscovery);
        try {
            var registered = tasks.getTriggerTaskList();
            assertEquals(2, registered.size());
            var completed = Instant.parse("2026-01-01T10:00:10Z");
            var context = new SimpleTriggerContext(completed.minusSeconds(12), completed.minusSeconds(8), completed);
            assertEquals(completed.plusSeconds(60), registered.get(0).getTrigger().nextExecution(context));
            assertEquals(completed.plusSeconds(30), registered.get(1).getTrigger().nextExecution(context));

            settings.put("runtime.worker.settings-poll-interval", setting("5m"));
            assertEquals(completed.plusSeconds(60), registered.get(0).getTrigger().nextExecution(context));
            settings.put("runtime.worker.settings-poll-interval", setting("2s"));
            assertEquals(completed.plusSeconds(2), registered.get(0).getTrigger().nextExecution(context));

            settings.put("runtime.worker.queue-poll-interval", setting("5s"));
            settings.put("runtime.worker.heartbeat-interval", setting("9s"));
            assertEquals(completed.plusSeconds(9), registered.get(0).getTrigger().nextExecution(context));
            assertEquals(completed.plusSeconds(5), registered.get(1).getTrigger().nextExecution(context));

            registered.forEach(task -> task.getRunnable().run());
            var order = inOrder(worker, refresh, shutdown, modelDiscovery, dispatcher);
            order.verify(worker).heartbeat();
            order.verify(refresh).run();
            order.verify(shutdown).run();
            order.verify(modelDiscovery).run();
            order.verify(dispatcher).poll(100);
        } finally {
            tasks.destroy();
        }
    }

    private SystemSetting setting(String value) {
        return SystemSetting.builder().settingValue(value).build();
    }
}
