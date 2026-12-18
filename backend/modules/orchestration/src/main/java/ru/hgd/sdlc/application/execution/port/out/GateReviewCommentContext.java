package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.command.CreateGateReviewCommentCommand;
import ru.hgd.sdlc.application.execution.result.RunArtifactContext;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.function.BiConsumer;

public interface GateReviewCommentContext {
    String confirmContext(GateInstanceEntity gate, RunEntity run, CreateGateReviewCommentCommand selection, User actor,
            BiConsumer<RunEntity, GateInstanceEntity> requireAccess);

    RunArtifactContext validateContext(CreateGateReviewCommentCommand command, GateInstanceEntity gate, RunEntity run, User actor);
}
