package ru.hgd.sdlc.application.repochat.port.out;

import ru.hgd.sdlc.domain.repochat.RepoChatEntity;
import ru.hgd.sdlc.domain.repochat.RepoChatMessageEntity;

import java.util.List;
import java.util.UUID;

public interface RepoChatMessageRepository {
    RepoChatMessageEntity save(RepoChatMessageEntity message);

    /** Сообщения чата в хронологическом порядке. */
    List<RepoChatMessageEntity> findByChatId(UUID chatId);

    /** Id неудалённых чатов владельца, в сообщениях которых есть {@code needle} (без учёта регистра). */
    List<RepoChatEntity> findOwnerChatsByContent(UUID ownerUserId, List<UUID> projectIds, String needle);

    /** Последние {@code limit} сообщений чата в хронологическом порядке. */
    List<RepoChatMessageEntity> findLatestByChatId(UUID chatId, int limit);
}
