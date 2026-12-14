package ru.hgd.sdlc.application.serverstate.port.in;

import ru.hgd.sdlc.application.execution.result.AcpRuntimeStatusSnapshot;
import ru.hgd.sdlc.application.execution.result.DiskSpaceInfo;

public interface LegacyRuntimeMonitoring {
    AcpRuntimeStatusSnapshot getAcpProcessesStatus();

    DiskSpaceInfo getWorkspaceDiskSpace();
}
