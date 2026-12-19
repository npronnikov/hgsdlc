package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerJobResult;
import ru.hgd.sdlc.application.scheduling.SchedulerLeaseLostException;

import java.time.Duration;
import java.time.Instant;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ApiIdempotencyPruneSchedulerTest {
    private static final Instant NOW = Instant.parse("2026-12-19T12:00:00Z");
    private static final Instant CUTOFF = NOW.minus(Duration.ofHours(24));
    private final IdempotencyRepository receipts = mock(IdempotencyRepository.class);
    private final ScheduledJobHandler.Context context = mock(ScheduledJobHandler.Context.class);
    private final ScheduledJobHandler handler = new ApiSchedulerDomainConfiguration().scheduledIdempotencyPrune(receipts);

    @BeforeEach
    void executeEachFencedBatch() {
        when(receipts.databaseNow()).thenReturn(NOW);
        when(context.transaction(any())).thenAnswer(call -> call.<Supplier<?>>getArgument(0).get());
    }

    @Test
    void usesOneDatabaseCutoffForSeparatelyFencedBatches() {
        when(receipts.deleteCompletedBefore(CUTOFF, 1000)).thenReturn(1000, 1000, 7);
        assertEquals(SchedulerJobName.IDEMPOTENCY_PRUNE, handler.job());
        assertEquals(processed(2007), handler.execute(context));
        verify(receipts).databaseNow();
        verify(receipts, times(3)).deleteCompletedBefore(CUTOFF, 1000);
        verify(context, times(3)).transaction(any());
        verifyNoMoreInteractions(receipts, context);
    }

    @Test
    void stopsOnLeaseLossAndTheNextInvocationContinuesPruning() {
        when(receipts.deleteCompletedBefore(CUTOFF, 1000)).thenReturn(1000, 19, 0);
        doAnswer(call -> call.<Supplier<?>>getArgument(0).get())
                .doThrow(new SchedulerLeaseLostException())
                .doAnswer(call -> call.<Supplier<?>>getArgument(0).get()).when(context).transaction(any());
        assertThrows(SchedulerLeaseLostException.class, () -> handler.execute(context));
        verify(receipts).deleteCompletedBefore(CUTOFF, 1000);
        assertEquals(processed(19), handler.execute(context));
        assertEquals(processed(0), handler.execute(context));
        verify(receipts, times(3)).databaseNow();
        verify(receipts, times(3)).deleteCompletedBefore(CUTOFF, 1000);
        verify(context, times(4)).transaction(any());
    }

    private SchedulerJobResult processed(long count) {
        return SchedulerJobResult.succeeded(new SchedulerJobResult.Summary(count, 0, 0, 0));
    }
}
