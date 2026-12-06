package ru.hgd.sdlc.adapters.persistence.repochat;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.domain.repochat.RepoChatEntity;
import ru.hgd.sdlc.domain.repochat.RepoChatStatus;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RepoChatJpaRepository extends JpaRepository<RepoChatEntity, UUID> {
    Optional<RepoChatEntity> findByIdAndDeletedAtIsNull(UUID id);

    @Query("select c from RepoChatEntity c where c.ownerUserId = :owner and c.projectId in :projects and c.deletedAt is null "
            + "order by c.updatedAt desc, c.id desc")
    List<RepoChatEntity> findActiveByOwner(@Param("owner") UUID ownerUserId, @Param("projects") List<UUID> projectIds, Pageable pageable);

    @Query("select c from RepoChatEntity c where c.deletedAt is null and c.status in :statuses "
            + "and c.updatedAt < :before")
    List<RepoChatEntity> findActiveIdleBefore(
            @Param("statuses") Collection<RepoChatStatus> statuses,
            @Param("before") Instant before);

    @Query("select count(c) > 0 from RepoChatEntity c where c.id = :id and (c.deletedAt is not null or c.status = :closed)")
    boolean hasReleasedSandbox(@Param("id") UUID id, @Param("closed") RepoChatStatus closed);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update RepoChatEntity c set c.updatedAt = :now, c.title = coalesce(c.title, :title) "
            + "where c.id = :id and c.deletedAt is null")
    int touch(@Param("id") UUID id, @Param("title") String title, @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update RepoChatEntity c set c.status = :to, c.baseHeadSha = :sha, c.errorMessage = :error, "
            + "c.updatedAt = :now where c.id = :id and c.deletedAt is null and c.status = :from")
    int transition(@Param("id") UUID id, @Param("from") RepoChatStatus from, @Param("to") RepoChatStatus to,
                   @Param("sha") String baseHeadSha, @Param("error") String errorMessage, @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update RepoChatEntity c set c.status = :to, c.updatedAt = :now "
            + "where c.id = :id and c.deletedAt is null and c.updatedAt < :before")
    int closeIfIdle(@Param("id") UUID id, @Param("to") RepoChatStatus to, @Param("before") Instant before,
                    @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update RepoChatEntity c set c.deletedAt = :now, c.updatedAt = :now where c.id = :id and c.deletedAt is null")
    int markDeleted(@Param("id") UUID id, @Param("now") Instant now);
}
