package ru.hgd.sdlc.application.execution;

import ru.hgd.sdlc.domain.execution.GateChatMessageEntity;

import java.util.List;
import java.util.UUID;

public interface ExecutionGateChatMessageRepository {
    GateChatMessageEntity save(GateChatMessageEntity message);

    List<GateChatMessageEntity> findByGateIdOrderByCreatedAtAsc(UUID gateId);
}
