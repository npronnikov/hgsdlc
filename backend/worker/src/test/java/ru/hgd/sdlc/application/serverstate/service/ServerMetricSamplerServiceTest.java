package ru.hgd.sdlc.application.serverstate.service;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSampleRepository;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.SystemMetricsPort;
import ru.hgd.sdlc.domain.serverstate.ServerMetricSampleEntity;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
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
        when(repository.deleteExpired(any(), anyInt(), anyInt())).thenReturn(0);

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
        when(repository.deleteExpired(any(), anyInt(), anyInt())).thenReturn(1);

        service().tick(7);

        verify(repository).deleteExpired(
                now, 7, ServerMetricSamplerService.PRUNE_CHUNK_SIZE);
    }

    @Test
    void tickPrunesInChunksUntilPartialChunk() {
        Instant now = Instant.parse("2026-08-20T12:00:00Z");
        when(clockPort.now()).thenReturn(now);
        when(systemMetricsPort.read()).thenReturn(new SystemMetricsPort.SystemMetrics(42.5, 7_000L, 16_000L));
        when(repository.deleteExpired(now, 7, ServerMetricSamplerService.PRUNE_CHUNK_SIZE))
                .thenReturn(ServerMetricSamplerService.PRUNE_CHUNK_SIZE,
                        ServerMetricSamplerService.PRUNE_CHUNK_SIZE, 3);

        service().tick(7);

        verify(repository, times(3)).deleteExpired(now, 7, ServerMetricSamplerService.PRUNE_CHUNK_SIZE);
    }
}
