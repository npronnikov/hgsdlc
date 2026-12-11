package ru.hgd.sdlc.application.execution.result;

import java.util.UUID;

public record GateDiffResult(
        UUID gateId,
        UUID runId,
        String path,
        String patch,
        String originalContent,
        String modifiedContent,
        boolean binary,
        boolean tooLarge,
        boolean deleted,
        String repositoryAlias,
        String filePath,
        String baseSha,
        String headSha,
        boolean workingTree,
        RunArtifactContext artifactContext
) {
    public GateDiffResult(UUID gateId, UUID runId, String path, String patch,
            String originalContent, String modifiedContent, boolean binary, boolean tooLarge, boolean deleted,
            String repositoryAlias, String filePath, String baseSha, String headSha, boolean workingTree) {
        this(gateId, runId, path, patch, originalContent, modifiedContent, binary, tooLarge, deleted,
                repositoryAlias, filePath, baseSha, headSha, workingTree, null);
    }

    public GateDiffResult(UUID gateId, UUID runId, String path, String patch,
            String originalContent, String modifiedContent, boolean binary, boolean tooLarge, boolean deleted) {
        this(gateId, runId, path, patch, originalContent, modifiedContent, binary, tooLarge, deleted,
                null, null, null, null, false);
    }

    public GateDiffResult(
            UUID gateId,
            UUID runId,
            String path,
            String patch,
            String originalContent,
            String modifiedContent
    ) {
        this(gateId, runId, path, patch, originalContent, modifiedContent, false, false, false);
    }

    public GateDiffResult(
            UUID gateId,
            UUID runId,
            String path,
            String patch,
            String originalContent,
            String modifiedContent,
            boolean binary,
            boolean tooLarge
    ) {
        this(gateId, runId, path, patch, originalContent, modifiedContent, binary, tooLarge, false);
    }
}
