package ru.hgd.sdlc.application.execution.support;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public record PreparedCheckpoint(String sha, String ref, Instant createdAt, String auditEvent,
                                 List<Map<String, Object>> repositories) {
    public PreparedCheckpoint {
        repositories = List.copyOf(repositories);
    }
}
