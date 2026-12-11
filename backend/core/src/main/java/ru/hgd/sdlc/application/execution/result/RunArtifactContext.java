package ru.hgd.sdlc.application.execution.result;

import java.util.UUID;

/** Revision of the displayed Source, independently of the artifact registry or Git. */
public record RunArtifactContext(String workspacePath, String contentSha256, String producerNodeId,
        UUID producerNodeExecutionId, Integer producerAttemptNo) {}
