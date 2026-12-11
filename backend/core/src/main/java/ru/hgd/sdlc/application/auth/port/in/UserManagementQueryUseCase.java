package ru.hgd.sdlc.application.auth.port.in;

import ru.hgd.sdlc.application.auth.result.UserResult;

import java.util.List;

public interface UserManagementQueryUseCase {
    List<UserResult> listAll();
}
