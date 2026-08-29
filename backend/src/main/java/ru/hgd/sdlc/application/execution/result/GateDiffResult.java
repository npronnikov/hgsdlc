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
        boolean deleted
) {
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
