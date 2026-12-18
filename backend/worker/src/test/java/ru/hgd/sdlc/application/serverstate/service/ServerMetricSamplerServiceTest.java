package ru.hgd.sdlc.application.serverstate.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.serverstate.port.in.ServerMetricStore;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.SystemMetricsPort;
import ru.hgd.sdlc.application.serverstate.port.in.ServerMetricStore.MetricSample;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ServerMetricSamplerServiceTest {

    private final SystemMetricsPort systemMetricsPort = Mockito.mock(SystemMetricsPort.class);
    private final ServerMetricStore repository = Mockito.mock(ServerMetricStore.class);
    private final ClockPort clockPort = Mockito.mock(ClockPort.class);

    private ServerMetricSamplerService service() {
        return new ServerMetricSamplerService(systemMetricsPort, repository, clockPort);
    }

    @BeforeEach
    void workerScopedStore() {
        when(repository.workerScoped()).thenReturn(true);
    }

    @Test
    void tickSavesSampleWithNullCpuWhenLoadUnavailable() {
        Instant now = Instant.parse("2026-08-20T12:00:00Z");
        when(clockPort.now()).thenReturn(now);
        when(systemMetricsPort.read()).thenReturn(new SystemMetricsPort.SystemMetrics(null, 7_000L, 16_000L));

        service().tick(7);

        ArgumentCaptor<MetricSample> saved = ArgumentCaptor.forClass(MetricSample.class);
        verify(repository).save(saved.capture());
        assertEquals(now, saved.getValue().capturedAt());
        assertNull(saved.getValue().cpuPercent());
        assertEquals(7_000L, saved.getValue().memUsedBytes());
        assertEquals(16_000L, saved.getValue().memTotalBytes());
        verify(repository, never()).deleteExpired(any(), anyInt(), anyInt());
        verify(repository, never()).deleteExpiredForScheduler(any(), anyInt(), anyInt());
    }

    @Test
    void tickSavesSampleWithoutPruningInWorkerScopedStore() {
        Instant now = Instant.parse("2026-08-20T12:00:00Z");
        when(clockPort.now()).thenReturn(now);
        when(systemMetricsPort.read()).thenReturn(new SystemMetricsPort.SystemMetrics(42.5, 7_000L, 16_000L));

        service().tick(7);

        ArgumentCaptor<MetricSample> saved = ArgumentCaptor.forClass(MetricSample.class);
        verify(repository).save(saved.capture());
        assertEquals(now, saved.getValue().capturedAt());
        assertEquals(42.5, saved.getValue().cpuPercent());
        assertEquals(7_000L, saved.getValue().memUsedBytes());
        assertEquals(16_000L, saved.getValue().memTotalBytes());
        verify(repository, never()).deleteExpired(any(), anyInt(), anyInt());
        verify(repository, never()).deleteExpiredForScheduler(any(), anyInt(), anyInt());
    }
}
