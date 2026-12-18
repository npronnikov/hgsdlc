package ru.hgd.sdlc.application.execution.result;

public record RunScopeChangeEntry(
        String path,
        String status,
        long sizeBytes,
        String checksum
) {
}
