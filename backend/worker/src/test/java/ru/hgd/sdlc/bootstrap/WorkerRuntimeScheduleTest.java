package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class WorkerRuntimeScheduleTest {
    @Test
    void firstTimerScheduleWaitsForSingletonInitialization() throws InterruptedException {
        var cadenceLookup = new CountDownLatch(1);
        try (var context = new AnnotationConfigApplicationContext()) {
            var schedule = new WorkerRuntimeSchedule(key -> {
                if (key.equals("runtime.worker.heartbeat-interval")) {
                    cadenceLookup.countDown();
                }
                return Optional.empty();
            }, mock(WorkerRegistryRepository.class), mock(WorkerRouteDirectory.class), new JobRegistry(context));
            context.registerBean(ScheduledTaskRegistrar.class, () -> schedule.createTasks(
                    mock(WorkerRegistrationSession.class), mock(OwnedRunDispatcher.class), () -> {}, () -> {},
                    Duration.ofSeconds(5)));
            context.registerBean("tasksScheduledDuringInitialization", Boolean.class,
                    () -> !context.getBean(ScheduledTaskRegistrar.class).getScheduledTasks().isEmpty());
            context.refresh();

            assertThat(context.getBean("tasksScheduledDuringInitialization", Boolean.class)).isFalse();
            assertThat(cadenceLookup.await(5, TimeUnit.SECONDS)).isTrue();
        }
    }
}
