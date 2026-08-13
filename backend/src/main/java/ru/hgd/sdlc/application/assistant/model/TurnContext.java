package ru.hgd.sdlc.application.assistant.model;

import ru.hgd.sdlc.application.assistant.service.ContextDedup;

// freshlyCreated is the single cold-session signal; deriving it from acquire() avoids a TOCTOU vs separate hasAliveSession+getOrCreate.
public record TurnContext(ContextDedup dedup, boolean freshlyCreated) {
}
