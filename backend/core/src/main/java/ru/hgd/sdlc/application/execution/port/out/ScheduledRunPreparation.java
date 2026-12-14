package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.service.PreparedRunCreation;
import ru.hgd.sdlc.domain.auth.User;

public interface ScheduledRunPreparation {
    PreparedRunCreation prepareRun(CreateRunCommand command, User actor);

    default boolean canAcceptStart() {
        return true;
    }
}
