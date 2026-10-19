package ru.hgd.sdlc.application.execution.command;

import java.util.UUID;

public record CreateGateReviewReplyCommand(String body, UUID clientRequestId) {}
