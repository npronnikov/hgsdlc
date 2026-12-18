package ru.hgd.sdlc.application.serverstate.port.in;

import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.Worker;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.WorkerLoad;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ServerMetricStore {
    MetricSample save(MetricSample sample);

    record MetricSample(UUID id, Instant capturedAt, Double cpuPercent, long memUsedBytes, long memTotalBytes) {}

    ServerMetricHistory findHistory(String workerId, Instant from, Instant to, int limit);

    int deleteExpired(Instant now, int retentionDays, int limit);

    /** Called only in the Control Plane scheduler's fenced retention transaction. */
    default int deleteExpiredForScheduler(Instant now, int retentionDays, int limit) {
        return deleteExpired(now, retentionDays, limit);
    }

    default boolean workerScoped() {
        return false;
    }

    default List<Worker> findWorkers() {
        return List.of();
    }

    default Optional<Worker> findWorker(String workerId) {
        return Optional.empty();
    }

    default List<WorkerLoad> findWorkerLoads() {
        return List.of();
    }
}
