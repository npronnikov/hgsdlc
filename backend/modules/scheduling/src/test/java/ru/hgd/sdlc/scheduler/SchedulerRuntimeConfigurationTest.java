package ru.hgd.sdlc.scheduler;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.env.MockEnvironment;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationJournal;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerTimingDefaults;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SchedulerRuntimeConfigurationTest {
    @ParameterizedTest
    @ValueSource(strings = {"pr-queue", "run-schedule-dispatch,benchmark-judge"})
    void workerJobsRequireWorkerSync(String jobs) {
        assertThatThrownBy(() -> configure(jobs))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("hgsdlc.scheduler.jobs")
                .hasMessageContaining("scheduler-worker-sync");
    }

    @ParameterizedTest
    @ValueSource(strings = {"pr-queue,scheduler-worker-sync", "run-schedule-dispatch"})
    void validJobSelectionsCreateScheduler(String jobs) {
        assertThat(configure(jobs)).isNotNull();
    }

    private SchedulerEngine configure(String jobs) {
        var configuration = new SchedulerRuntimeConfiguration();
        var environment = new MockEnvironment().withProperty("hgsdlc.scheduler.jobs", jobs);
        var dataSource = new DriverManagerDataSource("jdbc:h2:mem:scheduler-config-" + UUID.randomUUID(), "sa", "");
        var catalog = configuration.schedulerJobCatalog(environment, new SchedulerTimingDefaults(Duration.ofSeconds(30)));
        var sync = mock(ScheduledJobHandler.class);
        when(sync.job()).thenReturn(SchedulerJobName.SCHEDULER_WORKER_SYNC);
        var dispatch = mock(ScheduledJobHandler.class);
        when(dispatch.job()).thenReturn(SchedulerJobName.RUN_SCHEDULE_DISPATCH);
        return configuration.schedulerEngine(dataSource, mock(SchedulerInvocationJournal.class), catalog,
                mock(SchedulerJobProcessor.class), environment, List.of(sync, dispatch));
    }
}
