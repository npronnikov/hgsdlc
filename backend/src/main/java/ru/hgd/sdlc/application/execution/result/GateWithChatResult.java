package ru.hgd.sdlc.application.execution.result;

import ru.hgd.sdlc.domain.execution.GateInstanceEntity;

import java.util.UUID;

// Gate list item with the gate's chat backlink; chat fields are null until the first ask or after soft-delete.
public record GateWithChatResult(
        GateInstanceEntity gate,
        UUID chatConversationId,
        String chatTitle
) {
}
