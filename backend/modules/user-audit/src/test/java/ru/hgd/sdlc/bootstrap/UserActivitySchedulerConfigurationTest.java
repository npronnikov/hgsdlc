package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerJobResult;
import ru.hgd.sdlc.application.scheduling.SchedulerLeaseLostException;
import ru.hgd.sdlc.application.useractivity.service.UserActivityCleanupJob;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Плановые задачи журнала действий: идентификатор задачи, остановка без аренды и пустая сводка. */
class UserActivitySchedulerConfigurationTest {

    private final UserActivityCleanupJob cleanup = mock(UserActivityCleanupJob.class);
    private final ScheduledJobHandler.Context context = mock(ScheduledJobHandler.Context.class);
    private final UserActivitySchedulerConfiguration configuration = new UserActivitySchedulerConfiguration();

    @Test
    void cleanupRunsUnderTheLeaseAndReportsAnEmptySummary() {
        when(context.ownsLease()).thenReturn(true);
        ScheduledJobHandler handler = configuration.scheduledUserActivityCleanup(cleanup);

        assertThat(handler.job()).isEqualTo(SchedulerJobName.USER_ACTIVITY_CLEANUP);
        assertThat(handler.execute(context)).isEqualTo(SchedulerJobResult.succeeded(SchedulerJobResult.Summary.EMPTY));
        verify(cleanup).cleanup();
    }

    // аренду потеряли — задача останавливается, ничего не тронув: за экземпляром, который её держит, право менять журнал
    @Test
    void lostLeaseStopsTheJobBeforeItTouchesTheJournal() {
        when(context.ownsLease()).thenReturn(false);

        assertThatThrownBy(() -> configuration.scheduledUserActivityCleanup(cleanup).execute(context))
                .isInstanceOf(SchedulerLeaseLostException.class);
        verifyNoInteractions(cleanup);
    }
}
