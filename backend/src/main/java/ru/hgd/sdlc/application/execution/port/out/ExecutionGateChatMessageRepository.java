package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.domain.execution.GateChatMessageEntity;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface ExecutionGateChatMessageRepository {
    GateChatMessageEntity save(GateChatMessageEntity message);

    List<GateChatMessageEntity> findByGateIdOrderByCreatedAtAsc(UUID gateId);

    void deleteByGateIdIn(Collection<UUID> gateIds);
}
