package ru.hgd.sdlc.scheduler;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.env.MockEnvironment;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationJournal;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerTimingDefaults;
import ru.hgd.sdlc.scheduler.SchedulerRuntimeConfiguration.SchedulerJobSelection;

import java.time.Duration;
import java.util.Arrays;
import java.util.EnumSet;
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
        assertThatThrownBy(() -> configure(selection(jobs)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Scheduler job selection")
                .hasMessageContaining("scheduler-worker-sync");
    }

    @ParameterizedTest
    @ValueSource(strings = {"pr-queue,scheduler-worker-sync", "run-schedule-dispatch", "run-retention-purge"})
    void validJobSelectionsCreateScheduler(String jobs) {
        assertThat(configure(selection(jobs))).isNotNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"worker-metric-prune", "idempotency-prune", "scheduler-history-prune"})
    void historicalJobNamesCannotBeSelected(String name) {
        assertThatThrownBy(() -> selection(name)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Historical jobs cannot be scheduled");
    }

    @Test
    void missingRequiredGlobalHandlerRejectsProductionSelection() {
        var production = new SchedulerRuntimeConfiguration().schedulerJobSelection();
        assertThatThrownBy(() -> configure(production))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Scheduled global job lacks a handler");
    }

    private SchedulerJobSelection selection(String jobs) {
        var names = EnumSet.noneOf(SchedulerJobName.class);
        Arrays.stream(jobs.split(",")).map(SchedulerJobName::of).forEach(names::add);
        return new SchedulerJobSelection(names);
    }

    private SchedulerEngine configure(SchedulerJobSelection selection) {
        var configuration = new SchedulerRuntimeConfiguration();
        var environment = new MockEnvironment();
        var dataSource = new DriverManagerDataSource("jdbc:h2:mem:scheduler-config-" + UUID.randomUUID(), "sa", "");
        var catalog = configuration.schedulerJobCatalog(environment, new SchedulerTimingDefaults(Duration.ofSeconds(30)), selection, () -> "0 0 3 * * *");
        var sync = mock(ScheduledJobHandler.class);
        when(sync.job()).thenReturn(SchedulerJobName.SCHEDULER_WORKER_SYNC);
        var dispatch = mock(ScheduledJobHandler.class);
        when(dispatch.job()).thenReturn(SchedulerJobName.RUN_SCHEDULE_DISPATCH);
        var purge = mock(ScheduledJobHandler.class);
        when(purge.job()).thenReturn(SchedulerJobName.RUN_RETENTION_PURGE);
        return configuration.schedulerEngine(dataSource, mock(SchedulerInvocationJournal.class), catalog,
                mock(SchedulerJobProcessor.class), environment, List.of(sync, dispatch, purge), selection);
    }
}
