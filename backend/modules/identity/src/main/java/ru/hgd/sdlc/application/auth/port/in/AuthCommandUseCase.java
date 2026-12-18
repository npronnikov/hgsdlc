package ru.hgd.sdlc.application.auth.port.in;

import ru.hgd.sdlc.application.auth.command.LoginCommand;
import ru.hgd.sdlc.application.auth.command.LogoutCommand;
import ru.hgd.sdlc.application.auth.result.LoginResult;

public interface AuthCommandUseCase {
    LoginResult login(LoginCommand command);

    void logout(LogoutCommand command);
}
