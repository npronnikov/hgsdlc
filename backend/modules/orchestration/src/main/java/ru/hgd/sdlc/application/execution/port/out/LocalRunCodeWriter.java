package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.result.SaveRunFileResult;

import java.util.UUID;

public interface LocalRunCodeWriter {
    SaveRunFileResult saveFile(UUID runId, String path, String content, String baseHash);
}
