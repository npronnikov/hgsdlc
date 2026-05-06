package ru.hgd.sdlc.application.execution.result;

import java.util.UUID;

public record GateDiffResult(
        UUID gateId,
        UUID runId,
        String path,
        String patch,
        String originalContent,
        String modifiedContent
) {}

