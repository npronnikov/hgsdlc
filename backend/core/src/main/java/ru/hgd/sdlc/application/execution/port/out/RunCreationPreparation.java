package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.service.PreparedRunCreation;
import ru.hgd.sdlc.domain.auth.User;

public interface RunCreationPreparation {
    /** Prepare the inputs before the receipt transaction takes any database locks. */
    PreparedRunCreation prepareRun(CreateRunCommand command, User actor);
}
