package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.result.GateChatInfoView;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

public interface GateChatBacklinkReader {
    Map<UUID, GateChatInfoView> findChatInfoByGateIds(Collection<UUID> gateIds, UUID userId);
}
