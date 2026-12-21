package ru.hgd.sdlc.adapters.persistence.useractivity;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface UserActivityJpaRepository
        extends JpaRepository<UserActivityEventEntity, UUID>, JpaSpecificationExecutor<UserActivityEventEntity> {

    @Query("select e.id from UserActivityEventEntity e "
            + "where e.eventType in :eventTypes and e.occurredAt < :before order by e.seq")
    List<UUID> findExpiredIds(@Param("eventTypes") Collection<UserActivityType> eventTypes,
                              @Param("before") Instant before,
                              Pageable pageable);

    @Query("select e.id from UserActivityEventEntity e "
            + "where e.occurredAt < :before order by e.occurredAt asc, e.seq asc")
    List<UUID> findOldestIds(@Param("before") Instant before, Pageable pageable);

    /** Одна строка с числом строк порции, самым ранним и самым поздним её событием. */
    @Query("select count(e), min(e.occurredAt), max(e.occurredAt) from UserActivityEventEntity e where e.id in :ids")
    List<Object[]> summarizeByIds(@Param("ids") Collection<UUID> ids);
}
