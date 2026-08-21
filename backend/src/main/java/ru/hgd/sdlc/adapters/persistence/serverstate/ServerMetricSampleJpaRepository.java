package ru.hgd.sdlc.adapters.persistence.serverstate;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.domain.serverstate.ServerMetricSampleEntity;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface ServerMetricSampleJpaRepository extends JpaRepository<ServerMetricSampleEntity, UUID> {
    List<ServerMetricSampleEntity> findByCapturedAtBetweenOrderByCapturedAtDesc(Instant from, Instant to, Pageable pageable);

    @Query("select s.id from ServerMetricSampleEntity s where s.capturedAt < :capturedAt order by s.capturedAt")
    List<UUID> findExpiredIds(@Param("capturedAt") Instant capturedAt, Pageable pageable);

    @Modifying
    @Query("delete from ServerMetricSampleEntity s where s.id in :ids")
    int deleteByIdIn(@Param("ids") Collection<UUID> ids);
}
