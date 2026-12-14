package ru.hgd.sdlc.application.serverstate.service;

import lombok.RequiredArgsConstructor;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSampleRepository;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.SystemMetricsPort;
import ru.hgd.sdlc.domain.serverstate.ServerMetricSampleEntity;

import java.time.Instant;
import java.util.UUID;

@RequiredArgsConstructor
public class ServerMetricSamplerService {
    static final int PRUNE_CHUNK_SIZE = 5000;

    private final SystemMetricsPort systemMetricsPort;
    private final ServerMetricSampleRepository repository;
    private final ClockPort clockPort;

    public void tick(int retentionDays) {
        Instant now = clockPort.now();
        SystemMetricsPort.SystemMetrics metrics = systemMetricsPort.read();
        repository.save(ServerMetricSampleEntity.builder()
                .id(UUID.randomUUID())
                .capturedAt(now)
                .cpuPercent(metrics.cpuPercent())
                .memUsedBytes(metrics.memUsedBytes())
                .memTotalBytes(metrics.memTotalBytes())
                .build());
        if (!repository.workerScoped()) {
            prune(now, retentionDays);
        }
    }

    public void pruneWorkerSamples(int retentionDays) {
        if (repository.workerScoped()) {
            prune(clockPort.now(), retentionDays);
        }
    }

    private void prune(Instant now, int retentionDays) {
        int deleted;
        do {
            deleted = repository.deleteExpired(now, retentionDays, PRUNE_CHUNK_SIZE);
        } while (deleted == PRUNE_CHUNK_SIZE);
    }
}
