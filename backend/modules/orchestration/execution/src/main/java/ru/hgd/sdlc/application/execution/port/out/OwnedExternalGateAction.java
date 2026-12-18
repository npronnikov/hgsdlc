package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.RunWork;

public interface OwnedExternalGateAction {
    void process(RunWork work);
}
