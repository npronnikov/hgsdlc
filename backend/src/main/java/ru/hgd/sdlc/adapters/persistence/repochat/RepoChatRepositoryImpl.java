package ru.hgd.sdlc.adapters.persistence.repochat;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.repochat.port.out.RepoChatRepository;
import ru.hgd.sdlc.domain.repochat.RepoChatEntity;
import ru.hgd.sdlc.domain.repochat.RepoChatStatus;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Transactional
@RequiredArgsConstructor
public class RepoChatRepositoryImpl implements RepoChatRepository {
    private static final int MAX_PAGE = 200;

    private final RepoChatJpaRepository repository;

    @Override
    public RepoChatEntity save(RepoChatEntity chat) {
        return repository.save(chat);
    }

    @Override
    public Optional<RepoChatEntity> findActiveById(UUID id) {
        return repository.findByIdAndDeletedAtIsNull(id);
    }

    @Override
    public List<RepoChatEntity> findActiveByOwner(UUID ownerUserId, List<UUID> projectIds, int limit) {
        int size = Math.max(1, Math.min(limit, MAX_PAGE));
        return repository.findActiveByOwner(ownerUserId, projectIds, PageRequest.ofSize(size));
    }

    @Override
    public List<RepoChatEntity> findActiveIdleBefore(Collection<RepoChatStatus> statuses, Instant before) {
        return repository.findActiveIdleBefore(statuses, before);
    }

    @Override
    public int touch(UUID id, String title, Instant now) {
        return repository.touch(id, title, now);
    }

    @Override
    public int transition(UUID id, RepoChatStatus from, RepoChatStatus to, String baseHeadSha, String errorMessage,
                          Instant now) {
        return repository.transition(id, from, to, baseHeadSha, errorMessage, now);
    }

    @Override
    public int closeIfIdle(UUID id, Instant before, Instant now) {
        return repository.closeIfIdle(id, RepoChatStatus.CLOSED, before, now);
    }

    @Override
    public boolean hasReleasedSandbox(UUID id) {
        return repository.hasReleasedSandbox(id, RepoChatStatus.CLOSED);
    }

    @Override
    public int markDeleted(UUID id, Instant now) {
        return repository.markDeleted(id, now);
    }
}
