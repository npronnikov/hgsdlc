package ru.hgd.sdlc.application.execution.result;

import java.util.UUID;

/**
 * Read-only current content of a file in the run workspace.
 *
 * @param content     file content, or null when binary or too large
 * @param language    best-effort Monaco language id derived from the extension, or null
 * @param contentHash SHA-256 hex of {@code content}, or null when binary or too large
 */
public record RunFileContentResult(
        UUID runId,
        String path,
        String content,
        long sizeBytes,
        boolean binary,
        boolean tooLarge,
        String language,
        String contentHash
) {}
