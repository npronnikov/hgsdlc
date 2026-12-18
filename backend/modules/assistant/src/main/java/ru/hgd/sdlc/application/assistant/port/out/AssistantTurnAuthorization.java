package ru.hgd.sdlc.application.assistant.port.out;

import ru.hgd.sdlc.domain.auth.User;

/** Per-turn access to operator-only runtime artifacts. */
@FunctionalInterface
public interface AssistantTurnAuthorization {
    boolean canViewAppLogs(User user);
}
