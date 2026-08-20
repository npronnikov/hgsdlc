package ru.hgd.sdlc.adapters.persistence.serverstate;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.serverstate.ServerMetricSampleEntity;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface ServerMetricSampleJpaRepository extends JpaRepository<ServerMetricSampleEntity, UUID> {
    List<ServerMetricSampleEntity> findByCapturedAtBetweenOrderByCapturedAtAsc(Instant from, Instant to);

    void deleteByCapturedAtBefore(Instant capturedAt);
}
