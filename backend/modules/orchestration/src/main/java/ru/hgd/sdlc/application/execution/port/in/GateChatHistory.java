package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.GateChatMessageView;

import java.util.List;
import java.util.UUID;

public interface GateChatHistory {
    /** Returns the Gate conversation oldest first. */
    List<GateChatMessageView> findMessagesByGateId(UUID gateId);
}
