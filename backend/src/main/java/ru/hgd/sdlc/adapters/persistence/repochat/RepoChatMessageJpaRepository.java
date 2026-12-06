package ru.hgd.sdlc.adapters.persistence.repochat;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.domain.repochat.RepoChatEntity;
import ru.hgd.sdlc.domain.repochat.RepoChatMessageEntity;

import java.util.List;
import java.util.UUID;

public interface RepoChatMessageJpaRepository extends JpaRepository<RepoChatMessageEntity, UUID> {
    List<RepoChatMessageEntity> findByChatIdOrderByCreatedAtAscIdAsc(UUID chatId);

    @Query("select c from RepoChatEntity c "
            + "where c.ownerUserId = :owner and c.projectId in :projects and c.deletedAt is null "
            + "and exists (select m.id from RepoChatMessageEntity m where m.chatId = c.id and lower(m.content) like :pattern escape '!') order by c.updatedAt desc")
    List<RepoChatEntity> findOwnerChatsByContent(@Param("owner") UUID ownerUserId, @Param("projects") List<UUID> projectIds, @Param("pattern") String pattern);

    @Query("select m from RepoChatMessageEntity m where m.chatId = :chatId order by m.createdAt desc, m.id desc")
    List<RepoChatMessageEntity> findLatest(@Param("chatId") UUID chatId, Pageable pageable);
}
