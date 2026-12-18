package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.service.RuntimeViewMapper;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;

public interface RunCreator extends RunCreatorViews {
    RunEntity createRun(CreateRunCommand command, User user);

    default RunView createRunView(CreateRunCommand command, User user) {
        return RuntimeViewMapper.run(createRun(command, user));
    }
}
