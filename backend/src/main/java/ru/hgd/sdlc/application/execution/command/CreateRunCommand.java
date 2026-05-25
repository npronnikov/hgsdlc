package ru.hgd.sdlc.application.execution.command;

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
        Boolean debugMode
) {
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
                debugMode
        );
    }
}
