package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.result.AcpRuntimeStatusSnapshot;

public interface AcpRuntimeStatusPort {
    AcpRuntimeStatusSnapshot snapshot();
}
