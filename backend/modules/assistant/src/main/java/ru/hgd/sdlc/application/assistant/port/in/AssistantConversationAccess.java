package ru.hgd.sdlc.application.assistant.port.in;

import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.domain.auth.User;

import java.net.URI;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Conversation admission returns only the exact owner identity and transport address. */
public interface AssistantConversationAccess {
    record OwnerIdentity(String workerId, UUID incarnationId) {
        public OwnerIdentity {
            if (workerId == null || workerId.isBlank() || workerId.length() > 160) {
                throw new IllegalArgumentException("Invalid worker identity");
            }
            Objects.requireNonNull(incarnationId);
        }
    }

    record OwnerAddress(OwnerIdentity identity, URI endpoint) {}

    OwnerAddress previewOwner(ChatContext context, User user);
    void requirePreviewOwner(ChatContext context, User user, OwnerIdentity addressed);

    OwnerAddress bind(UUID id, User user, ChatContext context);

    Optional<OwnerAddress> ownerForModels(UUID id, User user);

    void requireLocal(UUID id, User user, OwnerIdentity addressed, ChatContext context);
}
