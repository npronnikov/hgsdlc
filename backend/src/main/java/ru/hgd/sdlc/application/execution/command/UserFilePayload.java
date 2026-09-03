package ru.hgd.sdlc.application.execution.command;

public record UserFilePayload(
        String name,
        String contentBase64
) {}
