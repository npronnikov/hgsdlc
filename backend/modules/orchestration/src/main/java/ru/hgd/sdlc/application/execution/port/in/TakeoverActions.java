package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.command.CompleteTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.StartTakeoverCommand;
import ru.hgd.sdlc.application.execution.result.TakeoverResult;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

public interface TakeoverActions {
    TakeoverResult startTakeover(UUID gateId, StartTakeoverCommand command, User user, String authorization);

    TakeoverResult completeTakeover(UUID gateId, CompleteTakeoverCommand command, User user, String authorization);
}
