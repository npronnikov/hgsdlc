package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.command.CreateGateReviewCommentCommand;

import java.util.UUID;

public interface RunOwnerGateContext {
    String confirmComment(UUID runId, UUID gateId, CreateGateReviewCommentCommand selection, String authorization);
}
