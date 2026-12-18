package ru.hgd.sdlc.application.serverstate.service;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.serverstate.port.in.ServerMetricStore;
import ru.hgd.sdlc.application.serverstate.port.out.ExecutionSettingsRevisionQuery;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ServerMetricQueryServiceTest {
    private final ServerMetricStore repository = Mockito.mock(ServerMetricStore.class);
    private final ServerMetricQueryService service = new ServerMetricQueryService(
            repository, Mockito.mock(ExecutionSettingsRevisionQuery.class));

    @Test
    void findSamplesRejectsMissingBounds() {
        Instant from = Instant.parse("2026-08-20T12:00:00Z");
        Instant to = from.plusSeconds(60);

        assertThrows(ValidationException.class, () -> service.findSamples("worker-a", null, to));
        assertThrows(ValidationException.class, () -> service.findSamples("worker-a", from, null));
        verify(repository, never()).findHistory(any(), any(), any(), anyInt());
    }

    @Test
    void findSamplesRejectsEmptyAndInvertedRanges() {
        Instant from = Instant.parse("2026-08-20T12:00:00Z");

        assertThrows(ValidationException.class, () -> service.findSamples("worker-a", from, from));
        assertThrows(ValidationException.class, () -> service.findSamples("worker-a", from.plusSeconds(60), from));
    }

    @Test
    void findSamplesRejectsRangeOverSevenDays() {
        Instant from = Instant.parse("2026-08-01T00:00:00Z");
        Instant to = from.plus(Duration.ofDays(7)).plusSeconds(1);

        assertThrows(ValidationException.class, () -> service.findSamples("worker-a", from, to));
    }

    @Test
    void findSamplesDelegatesExactlySevenDayWindowCappedToMaxSamples() {
        Instant from = Instant.parse("2026-08-01T00:00:00Z");
        Instant to = from.plus(Duration.ofDays(7));
        var expected = new ServerMetricHistory("worker-a", List.of(), null);
        when(repository.findHistory(
                "worker-a", from, to, ServerMetricQueryService.MAX_SAMPLES)).thenReturn(expected);

        assertSame(expected, service.findSamples("worker-a", from, to));
    }
}
