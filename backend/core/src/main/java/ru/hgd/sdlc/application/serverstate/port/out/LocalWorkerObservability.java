package ru.hgd.sdlc.application.serverstate.port.out;

import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.result.AcpRuntimeStatusSnapshot;
import ru.hgd.sdlc.application.execution.result.DiskSpaceInfo;
import ru.hgd.sdlc.domain.serverstate.WorkerObservation;

public interface LocalWorkerObservability {
    boolean isLocal(Identity identity);

    boolean isCurrent(Identity identity);

    WorkerObservation<AcpRuntimeStatusSnapshot> acp(Identity identity);

    WorkerObservation<DiskSpaceInfo> disk(Identity identity);
}
