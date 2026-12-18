package ru.hgd.sdlc.application.assistant.model;

import java.util.Objects;
import java.util.UUID;

/** Identifier-only Assistant signal. The API reads and authorizes the proposal locally. */
public record AssistantChangedEvent(int schemaVersion, UUID ownerUserId, UUID proposalId, AssistantEventType type) {
    public static final int SCHEMA_VERSION = 1;
    public static final String CHANNEL = "hgsdlc_assistant_events_v1";

    public AssistantChangedEvent {
        if (schemaVersion != SCHEMA_VERSION) {
            throw new IllegalArgumentException("Unsupported Assistant change version");
        }
        Objects.requireNonNull(ownerUserId, "ownerUserId");
        Objects.requireNonNull(proposalId, "proposalId");
        Objects.requireNonNull(type, "type");
    }
}
