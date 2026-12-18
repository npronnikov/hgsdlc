package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.domain.auth.User;

public interface RunCreatorViews {
    RunView createRunView(CreateRunCommand command, User actor);
}
