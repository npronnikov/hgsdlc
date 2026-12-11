package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.command.RunModelPreflightCommand;
import ru.hgd.sdlc.application.execution.result.RunModelPreflightResult;
import ru.hgd.sdlc.domain.auth.User;

public interface RunModelPreflightUseCase {
    RunModelPreflightResult preflight(RunModelPreflightCommand command, User user);
}
