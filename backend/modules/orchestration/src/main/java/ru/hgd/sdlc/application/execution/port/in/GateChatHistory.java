package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.GateChatPage;

import java.util.UUID;

public interface GateChatHistory {
    GateChatPage history(UUID gateId, UUID userId);

    void reset(UUID gateId, UUID userId, UUID expectedId);
}
