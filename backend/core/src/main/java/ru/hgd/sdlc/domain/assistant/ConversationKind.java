package ru.hgd.sdlc.domain.assistant;

// Pure enum: persisted as @Enumerated(EnumType.STRING). ASSISTANT = user chat; GATE = gate-agent chat (read-only from the assistant surface).
public enum ConversationKind {
    ASSISTANT,
    GATE
}
