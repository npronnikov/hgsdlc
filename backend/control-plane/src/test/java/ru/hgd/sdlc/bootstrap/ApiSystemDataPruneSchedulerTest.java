package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import ru.hgd.sdlc.application.auth.port.in.AuthSessionCleanup;
import ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.SchedulerExecutionState;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerJobResult;
import ru.hgd.sdlc.application.scheduling.SchedulerLeaseLostException;
import ru.hgd.sdlc.application.serverstate.port.in.ServerMetricStore;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSettings;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSettings.Schedule;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.scheduler.SchedulerHistoryCleanup;

import java.time.Duration;
import java.time.Instant;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ApiSystemDataPruneSchedulerTest {
    private static final Instant NOW = Instant.parse("2026-12-19T12:00:00Z");
    private static final Instant RECEIPT_CUTOFF = NOW.minus(Duration.ofHours(24));
    private static final Instant HISTORY_CUTOFF = NOW.minus(Duration.ofDays(7));

    private final AuthSessionCleanup sessions = mock(AuthSessionCleanup.class);
    private final ServerMetricStore samples = mock(ServerMetricStore.class);
    private final ServerMetricSettings settings = mock(ServerMetricSettings.class);
    private final IdempotencyRepository receipts = mock(IdempotencyRepository.class);
    private final SchedulerHistoryCleanup history = mock(SchedulerHistoryCleanup.class);
    private final ScheduledJobHandler.Context context = mock(ScheduledJobHandler.Context.class);
    private final ScheduledJobHandler handler = new ApiSchedulerDomainConfiguration()
            .scheduledSystemDataPrune(sessions, samples, settings, receipts, history);

    @BeforeEach
    void executeEachFencedBatch() {
        when(context.ownsLease()).thenReturn(true);
        when(context.transaction(any())).thenAnswer(call -> call.<Supplier<?>>getArgument(0).get());
        when(receipts.databaseNow()).thenReturn(NOW);
        when(settings.readSchedule()).thenReturn(new Schedule(10, 7));
        when(history.prepareCutoff(NOW)).thenReturn(HISTORY_CUTOFF);
    }

    @Test
    void usesOneDatabaseTimeAndSeparatelyFencesAllBatchesWithoutHistoryCap() {
        when(sessions.deleteExpired(NOW, 1000)).thenReturn(1000, 3);
        when(samples.deleteExpiredForScheduler(NOW, 7, 5000)).thenReturn(5000, 5000, 3);
        when(receipts.deleteCompletedBefore(RECEIPT_CUTOFF, 1000)).thenReturn(1000, 1000, 7);
        when(history.deleteBefore(HISTORY_CUTOFF, 1000)).thenReturn(
                1000, 1000, 1000, 1000, 1000, 1000, 1000, 1000, 1000, 1000, 1000, 8);

        assertEquals(SchedulerJobName.SYSTEM_DATA_PRUNE, handler.job());
        assertEquals(processed(24021), handler.execute(context));
        verify(receipts).databaseNow();
        verify(settings).readSchedule();
        verify(history).prepareCutoff(NOW);
        verify(sessions, times(2)).deleteExpired(NOW, 1000);
        verify(samples, times(3)).deleteExpiredForScheduler(NOW, 7, 5000);
        verify(receipts, times(3)).deleteCompletedBefore(RECEIPT_CUTOFF, 1000);
        verify(history, times(12)).deleteBefore(HISTORY_CUTOFF, 1000);
        verify(context, times(20)).transaction(any());
        verifyNoMoreInteractions(sessions, samples, receipts, history, settings);
    }

    @Test
    void partialFailureRetainsCommittedCountsAndContinuesIndependentActions() {
        when(sessions.deleteExpired(NOW, 1000)).thenReturn(1000)
                .thenThrow(new DataAccessResourceFailureException("session batch failure")).thenReturn(19);
        when(settings.readSchedule()).thenThrow(new ValidationException("unreadable metric settings"))
                .thenReturn(new Schedule(10, 30));
        when(receipts.deleteCompletedBefore(RECEIPT_CUTOFF, 1000)).thenReturn(2, 0);
        when(history.deleteBefore(HISTORY_CUTOFF, 1000)).thenReturn(3);
        var updatedHistoryCutoff = NOW.minus(Duration.ofDays(30));
        when(history.prepareCutoff(NOW)).thenReturn(HISTORY_CUTOFF, updatedHistoryCutoff);
        when(history.deleteBefore(updatedHistoryCutoff, 1000)).thenReturn(4);
        when(samples.deleteExpiredForScheduler(NOW, 30, 5000)).thenReturn(1);

        assertEquals(new SchedulerJobResult(SchedulerExecutionState.FAILED, "SYSTEM_DATA_PRUNE_FAILED",
                new SchedulerJobResult.Summary(1005, 0, 0, 2)), handler.execute(context));
        verifyNoInteractions(samples);
        verify(context, times(4)).transaction(any());

        assertEquals(processed(24), handler.execute(context));
        verify(settings, times(2)).readSchedule();
        verify(samples).deleteExpiredForScheduler(NOW, 30, 5000);
        verify(history).deleteBefore(updatedHistoryCutoff, 1000);
        verify(context, times(8)).transaction(any());
    }

    @Test
    void stopsOnLeaseLossAndTheNextInvocationContinuesPruning() {
        when(sessions.deleteExpired(NOW, 1000)).thenReturn(1000, 19, 0);
        doAnswer(call -> call.<Supplier<?>>getArgument(0).get())
                .doThrow(new SchedulerLeaseLostException())
                .doAnswer(call -> call.<Supplier<?>>getArgument(0).get()).when(context).transaction(any());

        assertThrows(SchedulerLeaseLostException.class, () -> handler.execute(context));
        verify(sessions).deleteExpired(NOW, 1000);
        verifyNoInteractions(samples, history);
        verify(receipts, never()).deleteCompletedBefore(any(), anyInt());

        assertEquals(processed(19), handler.execute(context));
        assertEquals(processed(0), handler.execute(context));
        verify(receipts, times(3)).databaseNow();
        verify(sessions, times(3)).deleteExpired(NOW, 1000);
        verify(context, times(10)).transaction(any());
    }

    @Test
    void failureWithLostLeaseAbortsBeforeOtherActions() {
        when(sessions.deleteExpired(NOW, 1000)).thenThrow(new DataAccessResourceFailureException("batch failed"));
        when(context.ownsLease()).thenReturn(true, true, false);

        assertThrows(SchedulerLeaseLostException.class, () -> handler.execute(context));
        verifyNoInteractions(samples, history);
        verify(receipts, never()).deleteCompletedBefore(any(), anyInt());
    }

    private SchedulerJobResult processed(long count) {
        return SchedulerJobResult.succeeded(new SchedulerJobResult.Summary(count, 0, 0, 0));
    }
}
