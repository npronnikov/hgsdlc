package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.SaveRunFileResult;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

public interface RunFileEditUseCase {
    SaveRunFileResult saveRunFile(UUID runId, String path, String content, String baseHash, User user);

    SaveRunFileResult saveRunFile(UUID runId, String path, String content, String baseHash, User user, String authorization);
}
