package ru.hgd.sdlc.application.serverstate.port.out;

import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.Worker;
import ru.hgd.sdlc.domain.serverstate.ServerMetricSampleEntity;

import java.time.Instant;
import java.util.List;

public interface ServerMetricSampleRepository {
    ServerMetricSampleEntity save(ServerMetricSampleEntity sample);

    ServerMetricHistory findHistory(String workerId, Instant from, Instant to, int limit);

    int deleteExpired(Instant now, int retentionDays, int limit);

    default boolean workerScoped() {
        return false;
    }

    default List<Worker> findWorkers() {
        return List.of();
    }
}
