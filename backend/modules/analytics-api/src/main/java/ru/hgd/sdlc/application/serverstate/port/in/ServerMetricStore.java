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
    int deleteExpiredForScheduler(Instant now, int retentionDays, int limit);

    List<Worker> findWorkers();

    Optional<Worker> findWorker(String workerId);

    List<WorkerLoad> findWorkerLoads();
}
