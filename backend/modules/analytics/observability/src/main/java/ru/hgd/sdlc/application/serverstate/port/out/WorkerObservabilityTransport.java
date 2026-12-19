package ru.hgd.sdlc.application.serverstate.port.out;

import ru.hgd.sdlc.application.execution.port.in.WorkerRoutingQueries.WorkerRoute;
import ru.hgd.sdlc.application.execution.result.AcpRuntimeStatusSnapshot;
import ru.hgd.sdlc.application.execution.result.DiskSpaceInfo;
import ru.hgd.sdlc.domain.serverstate.SystemJobSchedule;
import ru.hgd.sdlc.domain.serverstate.WorkerObservation;

import java.io.InputStream;
import java.util.List;

public interface WorkerObservabilityTransport {
    WorkerObservation<AcpRuntimeStatusSnapshot> acp(WorkerRoute worker, String authorization);

    WorkerObservation<DiskSpaceInfo> disk(WorkerRoute worker, String authorization);

    WorkerObservation<List<SystemJobSchedule>> jobs(WorkerRoute worker, String authorization);

    InputStream logs(WorkerRoute worker, String authorization);
}
