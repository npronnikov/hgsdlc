package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;

public interface RunCreator {
    RunEntity createRun(CreateRunCommand command, User user);
}
