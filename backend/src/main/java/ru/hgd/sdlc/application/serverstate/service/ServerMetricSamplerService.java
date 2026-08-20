package ru.hgd.sdlc.application.serverstate.service;

import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSampleRepository;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.SystemMetricsPort;
import ru.hgd.sdlc.domain.serverstate.ServerMetricSampleEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RequiredArgsConstructor
@Component
public class ServerMetricSamplerService {
    private static final Duration MAX_QUERY_RANGE = Duration.ofDays(7);

    private final SystemMetricsPort systemMetricsPort;
    private final ServerMetricSampleRepository repository;
    private final SystemSettingStore settingStore;
    private final ClockPort clockPort;

    public void tick() {
        Instant now = clockPort.now();
        SystemMetricsPort.SystemMetrics metrics = systemMetricsPort.read();
        repository.save(ServerMetricSampleEntity.builder()
                .id(UUID.randomUUID())
                .capturedAt(now)
                .cpuPercent(metrics.cpuPercent())
                .memUsedBytes(metrics.memUsedBytes())
                .memTotalBytes(metrics.memTotalBytes())
                .build());
        int retentionDays = settingStore.getServerMetricRetentionDays();
        if (retentionDays > 0) {
            repository.deleteByCapturedAtBefore(now.minus(Duration.ofDays(retentionDays)));
        }
    }

    public List<ServerMetricSampleEntity> findSamples(Instant from, Instant to) {
        if (from == null || to == null) {
            throw new ValidationException("from and to are required");
        }
        if (!from.isBefore(to)) {
            throw new ValidationException("from must be before to");
        }
        if (Duration.between(from, to).compareTo(MAX_QUERY_RANGE) > 0) {
            throw new ValidationException("time range must not exceed 7 days");
        }
        return repository.findByCapturedAtBetweenOrderByCapturedAtAsc(from, to);
    }
}
