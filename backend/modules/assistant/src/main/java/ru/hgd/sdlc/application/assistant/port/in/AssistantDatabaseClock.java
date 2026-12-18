package ru.hgd.sdlc.application.assistant.port.in;

import java.time.Instant;

/** Database time used consistently for conversation admission and owner freshness checks. */
public interface AssistantDatabaseClock {
    Instant now();
}
