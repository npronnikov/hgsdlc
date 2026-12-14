package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.command.CompleteTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.StartTakeoverCommand;
import ru.hgd.sdlc.application.execution.result.TakeoverResult;

import java.util.UUID;

public interface RunOwnerTakeover {
    TakeoverResult startTakeover(UUID runId, UUID gateId, StartTakeoverCommand command, String authorization);

    TakeoverResult completeTakeover(UUID runId, UUID gateId, CompleteTakeoverCommand command, String authorization);
}
