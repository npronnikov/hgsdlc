package ru.hgd.sdlc.application.execution.result;

import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.UUID;

public record WorkspaceCleanupLogView(UUID runId, RunStatus runStatus, long sizeBytes, String reason,
                                      Instant cleanedAt, String triggeredBy, String workerId) {}
