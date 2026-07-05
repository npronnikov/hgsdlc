package ru.hgd.sdlc.application.execution.result;

public record GitChangeEntry(
        String path,
        String status,
        int added,
        int removed,
        boolean binary,
        boolean produced
) {}

