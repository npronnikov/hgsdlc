package ru.hgd.sdlc.application.execution.result;

import java.util.UUID;

/** Результат чтения сырых байтов файла workspace (бинарный preview: изображения/SVG). */
public record RunRawFileResult(
        UUID runId,
        String path,
        byte[] content,
        String contentType,
        long sizeBytes,
        boolean tooLarge
) {}
