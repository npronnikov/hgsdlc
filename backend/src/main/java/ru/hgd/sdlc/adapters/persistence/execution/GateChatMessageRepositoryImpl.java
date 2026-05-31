package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateChatMessageRepository;
import ru.hgd.sdlc.domain.execution.GateChatMessageEntity;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
@Transactional
public class GateChatMessageRepositoryImpl implements ExecutionGateChatMessageRepository {
    private final GateChatMessageJpaRepository repository;
    public GateChatMessageRepositoryImpl(GateChatMessageJpaRepository repository) {
        this.repository = repository;
    }
    @Override
    public GateChatMessageEntity save(GateChatMessageEntity message) {
        return repository.save(message);
    }
    @Override
    public List<GateChatMessageEntity> findByGateIdOrderByCreatedAtAsc(UUID gateId) {
        return repository.findByGateIdOrderByCreatedAtAsc(gateId);
    }

    @Override
    public void deleteByGateIdIn(Collection<UUID> gateIds) {
        repository.deleteByGateIdIn(gateIds);
    }
}
