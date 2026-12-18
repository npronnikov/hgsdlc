package ru.hgd.sdlc.application.serverstate.service;

import lombok.RequiredArgsConstructor;
import ru.hgd.sdlc.application.serverstate.port.in.ServerMetricStore;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.SystemMetricsPort;
import ru.hgd.sdlc.application.serverstate.port.in.ServerMetricStore.MetricSample;

import java.time.Instant;
import java.util.UUID;

@RequiredArgsConstructor
public class ServerMetricSamplerService {
    private final SystemMetricsPort systemMetricsPort;
    private final ServerMetricStore repository;
    private final ClockPort clockPort;

    public void tick() {
        Instant now = clockPort.now();
        SystemMetricsPort.SystemMetrics metrics = systemMetricsPort.read();
        repository.save(new MetricSample(UUID.randomUUID(), now, metrics.cpuPercent(),
                metrics.memUsedBytes(), metrics.memTotalBytes()));
    }

}
