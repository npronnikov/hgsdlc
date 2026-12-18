package ru.hgd.sdlc.application.assistant.port.in;

import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.domain.auth.User;

import java.io.IOException;
import java.io.OutputStream;
import java.util.UUID;

public interface AssistantTurns {
    Reply chat(UUID id, ChatContext context, String idempotencyKey, User user);

    Stream stream(UUID id, ChatContext context, String idempotencyKey, User user);

    @FunctionalInterface
    interface Stream {
        void write(OutputStream output) throws IOException;
    }

    record Reply(String reply, String createdAt) {}
}
