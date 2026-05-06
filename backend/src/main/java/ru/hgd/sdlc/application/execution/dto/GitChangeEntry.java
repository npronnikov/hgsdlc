package ru.hgd.sdlc.application.execution.dto;

public record GitChangeEntry(
        String path,
        String status,
        int added,
        int removed,
        boolean binary
) {}

