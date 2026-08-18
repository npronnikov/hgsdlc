package ru.hgd.sdlc.application.execution.result;

public record DiskSpaceInfo(
        long freeBytes,
        long totalBytes
) {}
