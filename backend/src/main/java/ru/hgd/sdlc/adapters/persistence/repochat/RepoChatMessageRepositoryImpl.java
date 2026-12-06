package ru.hgd.sdlc.adapters.persistence.repochat;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.repochat.port.out.RepoChatMessageRepository;
import ru.hgd.sdlc.domain.repochat.RepoChatEntity;
import ru.hgd.sdlc.domain.repochat.RepoChatMessageEntity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

@Transactional
@RequiredArgsConstructor
public class RepoChatMessageRepositoryImpl implements RepoChatMessageRepository {
    private final RepoChatMessageJpaRepository repository;

    @Override
    public RepoChatMessageEntity save(RepoChatMessageEntity message) {
        return repository.save(message);
    }

    @Override
    public List<RepoChatMessageEntity> findByChatId(UUID chatId) {
        return repository.findByChatIdOrderByCreatedAtAscIdAsc(chatId);
    }

    @Override
    public List<RepoChatEntity> findOwnerChatsByContent(UUID ownerUserId, List<UUID> projectIds, String needle) {
        String escaped = needle.toLowerCase(java.util.Locale.ROOT)
                .replace("!", "!!").replace("%", "!%").replace("_", "!_");
        return repository.findOwnerChatsByContent(ownerUserId, projectIds, "%" + escaped + "%");
    }

    @Override
    public List<RepoChatMessageEntity> findLatestByChatId(UUID chatId, int limit) {
        List<RepoChatMessageEntity> latest = new ArrayList<>(
                repository.findLatest(chatId, PageRequest.ofSize(Math.max(1, limit))));
        Collections.reverse(latest);
        return latest;
    }
}
