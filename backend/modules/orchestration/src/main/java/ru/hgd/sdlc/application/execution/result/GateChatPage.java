package ru.hgd.sdlc.application.execution.result;

import java.util.List;
import java.util.UUID;

public record GateChatPage(UUID conversationId, List<GateChatMessageView> messages) {}
