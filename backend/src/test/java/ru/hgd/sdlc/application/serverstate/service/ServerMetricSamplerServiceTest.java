package ru.hgd.sdlc.application.serverstate.service;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSampleRepository;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricSamplerService;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.SystemMetricsPort;
import ru.hgd.sdlc.domain.serverstate.ServerMetricSampleEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ServerMetricSamplerServiceTest {

    private final SystemMetricsPort systemMetricsPort = Mockito.mock(SystemMetricsPort.class);
    private final ServerMetricSampleRepository repository = Mockito.mock(ServerMetricSampleRepository.class);
    private final ClockPort clockPort = Mockito.mock(ClockPort.class);

    private ServerMetricSamplerService service() {
        return new ServerMetricSamplerService(systemMetricsPort, repository, clockPort);
    }

    @Test
    void tickSavesSampleWithNullCpuWhenLoadUnavailable() {
        Instant now = Instant.parse("2026-08-20T12:00:00Z");
        when(clockPort.now()).thenReturn(now);
        when(systemMetricsPort.read()).thenReturn(new SystemMetricsPort.SystemMetrics(null, 7_000L, 16_000L));
        when(repository.deleteByCapturedAtBefore(any(), anyInt())).thenReturn(0);

        service().tick(7);

        ArgumentCaptor<ServerMetricSampleEntity> saved = ArgumentCaptor.forClass(ServerMetricSampleEntity.class);
        verify(repository).save(saved.capture());
        assertEquals(now, saved.getValue().getCapturedAt());
        assertNull(saved.getValue().getCpuPercent());
        assertEquals(7_000L, saved.getValue().getMemUsedBytes());
        assertEquals(16_000L, saved.getValue().getMemTotalBytes());
    }

    @Test
    void tickPrunesSamplesOlderThanRetention() {
        Instant now = Instant.parse("2026-08-20T12:00:00Z");
        when(clockPort.now()).thenReturn(now);
        when(systemMetricsPort.read()).thenReturn(new SystemMetricsPort.SystemMetrics(42.5, 7_000L, 16_000L));
        when(repository.deleteByCapturedAtBefore(any(), anyInt())).thenReturn(1);

        service().tick(7);

        verify(repository).deleteByCapturedAtBefore(
                now.minus(Duration.ofDays(7)), ServerMetricSamplerService.PRUNE_CHUNK_SIZE);
    }

    @Test
    void tickPrunesInChunksUntilPartialChunk() {
        Instant now = Instant.parse("2026-08-20T12:00:00Z");
        Instant cutoff = now.minus(Duration.ofDays(7));
        when(clockPort.now()).thenReturn(now);
        when(systemMetricsPort.read()).thenReturn(new SystemMetricsPort.SystemMetrics(42.5, 7_000L, 16_000L));
        when(repository.deleteByCapturedAtBefore(cutoff, ServerMetricSamplerService.PRUNE_CHUNK_SIZE))
                .thenReturn(ServerMetricSamplerService.PRUNE_CHUNK_SIZE,
                        ServerMetricSamplerService.PRUNE_CHUNK_SIZE, 3);

        service().tick(7);

        verify(repository, times(3)).deleteByCapturedAtBefore(cutoff, ServerMetricSamplerService.PRUNE_CHUNK_SIZE);
    }

    @Test
    void findSamplesRejectsMissingBounds() {
        Instant from = Instant.parse("2026-08-20T12:00:00Z");
        Instant to = from.plusSeconds(60);
        ServerMetricSamplerService service = service();

        assertThrows(ValidationException.class, () -> service.findSamples(null, to));
        assertThrows(ValidationException.class, () -> service.findSamples(from, null));
        verify(repository, never()).findByCapturedAtBetweenOrderByCapturedAtAsc(any(), any(), anyInt());
    }

    @Test
    void findSamplesRejectsEmptyAndInvertedRanges() {
        ServerMetricSamplerService service = service();
        Instant from = Instant.parse("2026-08-20T12:00:00Z");

        assertThrows(ValidationException.class, () -> service.findSamples(from, from));
        assertThrows(ValidationException.class, () -> service.findSamples(from.plusSeconds(60), from));
    }

    @Test
    void findSamplesRejectsRangeOverSevenDays() {
        Instant from = Instant.parse("2026-08-01T00:00:00Z");
        Instant to = from.plus(Duration.ofDays(7)).plusSeconds(1);

        assertThrows(ValidationException.class, () -> service().findSamples(from, to));
    }

    @Test
    void findSamplesDelegatesExactlySevenDayWindowCappedToMaxSamples() {
        Instant from = Instant.parse("2026-08-01T00:00:00Z");
        Instant to = from.plus(Duration.ofDays(7));
        List<ServerMetricSampleEntity> expected = List.of(ServerMetricSampleEntity.builder().build());
        when(repository.findByCapturedAtBetweenOrderByCapturedAtAsc(
                from, to, ServerMetricSamplerService.MAX_SAMPLES)).thenReturn(expected);

        assertSame(expected, service().findSamples(from, to));
    }
}
