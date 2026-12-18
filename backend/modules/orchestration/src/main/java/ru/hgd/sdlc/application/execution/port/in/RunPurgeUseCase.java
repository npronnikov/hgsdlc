package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.command.PurgeRunsBeforeCommand;
import ru.hgd.sdlc.application.execution.result.PurgeRunsBeforeResult;

public interface RunPurgeUseCase {
    PurgeRunsBeforeResult purgeRunsBefore(PurgeRunsBeforeCommand command);
}
