package ru.hgd.sdlc.application.execution.result;

import java.time.Instant;
import java.util.UUID;

public record GateChatMessageView(UUID id, String role, String content, Instant createdAt) {
}
