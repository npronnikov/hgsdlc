package ru.hgd.sdlc.application.execution.result;

import java.util.UUID;

/**
 * Single-file diff for the run code editor, relative to the run diff base.
 *
 * @param binary   true when the file is binary; patch/content are empty
 * @param tooLarge true when the file exceeds the content cap; patch/content are empty
 */
public record RunFileDiffResult(
        UUID runId,
        String path,
        String diffBase,
        String patch,
        String originalContent,
        String modifiedContent,
        boolean binary,
        boolean tooLarge
) {}
