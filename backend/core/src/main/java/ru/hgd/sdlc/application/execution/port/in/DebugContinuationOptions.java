package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.DebugContinuationOptionsResult;
import ru.hgd.sdlc.domain.execution.RunEntity;

public interface DebugContinuationOptions {
    DebugContinuationOptionsResult options(RunEntity run, String nodeId, String authorization);
}
