package ru.hgd.sdlc.application.execution.command;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public record CreateRunCommand(
        UUID projectId,
        String targetBranch,
        String flowCanonicalName,
        String featureRequest,
        String aiSessionMode,
        String publishMode,
        String gateMode,
        String workBranch,
        String prCommitStrategy,
        Map<String, Object> env,
        Boolean debugMode,
        UUID scheduleId,
        Instant scheduledFor
) {
    public CreateRunCommand(
            UUID projectId,
            String targetBranch,
            String flowCanonicalName,
            String featureRequest,
            String aiSessionMode,
            String publishMode,
            String gateMode,
            String workBranch,
            String prCommitStrategy,
            Map<String, Object> env,
            Boolean debugMode
    ) {
        this(
                projectId,
                targetBranch,
                flowCanonicalName,
                featureRequest,
                aiSessionMode,
                publishMode,
                gateMode,
                workBranch,
                prCommitStrategy,
                env,
                debugMode,
                null,
                null
        );
    }

    public CreateRunCommand(
            UUID projectId,
            String targetBranch,
            String flowCanonicalName,
            String featureRequest,
            String aiSessionMode,
            String publishMode,
            String gateMode,
            String workBranch,
            String prCommitStrategy,
            Boolean debugMode
    ) {
        this(
                projectId,
                targetBranch,
                flowCanonicalName,
                featureRequest,
                aiSessionMode,
                publishMode,
                gateMode,
                workBranch,
                prCommitStrategy,
                null,
                debugMode,
                null,
                null
        );
    }

    public CreateRunCommand(
            UUID projectId,
            String targetBranch,
            String flowCanonicalName,
            String featureRequest,
            String aiSessionMode,
            String publishMode,
            String workBranch,
            String prCommitStrategy,
            Boolean debugMode
    ) {
        this(
                projectId,
                targetBranch,
                flowCanonicalName,
                featureRequest,
                aiSessionMode,
                publishMode,
                null,
                workBranch,
                prCommitStrategy,
                null,
                debugMode,
                null,
                null
        );
    }
}
