package ru.hgd.sdlc.application.serverstate.port.out;

import ru.hgd.sdlc.domain.serverstate.ServerMetricSampleEntity;

import java.time.Instant;
import java.util.List;

public interface ServerMetricSampleRepository {
    ServerMetricSampleEntity save(ServerMetricSampleEntity sample);

    List<ServerMetricSampleEntity> findByCapturedAtBetweenOrderByCapturedAtAsc(Instant from, Instant to);

    void deleteByCapturedAtBefore(Instant capturedAt);
}
