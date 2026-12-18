package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerJobResult;
import ru.hgd.sdlc.application.serverstate.port.in.ServerMetricStore;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSettings;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSettings.Schedule;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class ApiMetricPruneSchedulerTest {
    private static final Instant NOW = Instant.parse("2026-08-20T12:00:00Z");
    private final ServerMetricStore samples = mock(ServerMetricStore.class);
    private final ServerMetricSettings settings = mock(ServerMetricSettings.class);
    private final ClockPort clock = mock(ClockPort.class);
    private final ScheduledJobHandler.Context context = mock(ScheduledJobHandler.Context.class);
    private final ScheduledJobHandler handler = new ApiSchedulerDomainConfiguration().scheduledMetricPrune(samples, settings, clock);

    @BeforeEach
    void executeEachFencedBatch() {
        when(context.transaction(any())).thenAnswer(call -> call.<Supplier<?>>getArgument(0).get());
        when(clock.now()).thenReturn(NOW);
    }

    @Test
    void schedulerPrunesTwoFullChunksAndOnePartialChunkInFencedTransactions() {
        when(settings.readSchedule()).thenReturn(new Schedule(10, 7));
        when(samples.deleteExpiredForScheduler(NOW, 7, 5000)).thenReturn(5000, 5000, 3);

        assertEquals(SchedulerJobName.WORKER_METRIC_PRUNE, handler.job());
        assertEquals(SchedulerJobResult.succeeded(new SchedulerJobResult.Summary(10003, 0, 0, 0)), handler.execute(context));

        verify(settings).readSchedule();
        verify(context, times(3)).transaction(any());
        verify(clock, times(3)).now();
        verify(samples, times(3)).deleteExpiredForScheduler(NOW, 7, 5000);
        verifyNoMoreInteractions(samples, context, clock, settings);
    }

    @Test
    void schedulerRejectsUnreadableRetentionAndReadsCorrectedSettingsOnTheNextInvocation() {
        var unreadable = new ValidationException("unreadable metric settings");
        when(settings.readSchedule()).thenThrow(unreadable).thenReturn(new Schedule(10, 30));
        when(samples.deleteExpiredForScheduler(NOW, 30, 5000)).thenReturn(1);

        assertEquals(unreadable, assertThrows(ValidationException.class, () -> handler.execute(context)));
        verifyNoInteractions(samples, context, clock);

        assertEquals(SchedulerJobResult.succeeded(new SchedulerJobResult.Summary(1, 0, 0, 0)), handler.execute(context));
        verify(settings, times(2)).readSchedule();
        verify(context).transaction(any());
        verify(clock).now();
        verify(samples).deleteExpiredForScheduler(NOW, 30, 5000);
        verifyNoMoreInteractions(samples, context, clock, settings);
    }
}
