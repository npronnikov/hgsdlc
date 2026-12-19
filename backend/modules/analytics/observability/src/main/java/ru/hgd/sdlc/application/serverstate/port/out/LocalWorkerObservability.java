package ru.hgd.sdlc.application.serverstate.port.out;

import ru.hgd.sdlc.application.execution.port.in.WorkerRoutingQueries.WorkerIdentity;
import ru.hgd.sdlc.application.execution.result.AcpRuntimeStatusSnapshot;
import ru.hgd.sdlc.application.execution.result.DiskSpaceInfo;
import ru.hgd.sdlc.domain.serverstate.SystemJobSchedule;
import ru.hgd.sdlc.domain.serverstate.WorkerObservation;

import java.util.List;

public interface LocalWorkerObservability {
    boolean isLocal(WorkerIdentity identity);

    boolean isCurrent(WorkerIdentity identity);

    WorkerObservation<AcpRuntimeStatusSnapshot> acp(WorkerIdentity identity);

    WorkerObservation<DiskSpaceInfo> disk(WorkerIdentity identity);

    WorkerObservation<List<SystemJobSchedule>> jobs(WorkerIdentity identity);
}
