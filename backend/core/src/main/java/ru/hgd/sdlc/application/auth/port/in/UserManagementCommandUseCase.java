package ru.hgd.sdlc.application.auth.port.in;

import ru.hgd.sdlc.application.auth.command.ChangePasswordCommand;
import ru.hgd.sdlc.application.auth.command.CreateUserCommand;
import ru.hgd.sdlc.application.auth.command.DeleteUserCommand;
import ru.hgd.sdlc.application.auth.command.UpdateUserCommand;
import ru.hgd.sdlc.application.auth.result.UserResult;

public interface UserManagementCommandUseCase {
    UserResult createUser(CreateUserCommand command);

    UserResult updateUser(UpdateUserCommand command);

    void changePassword(ChangePasswordCommand command);

    void deleteUser(DeleteUserCommand command);
}
