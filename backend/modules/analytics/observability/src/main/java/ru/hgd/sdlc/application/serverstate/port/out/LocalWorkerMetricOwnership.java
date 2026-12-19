package ru.hgd.sdlc.application.serverstate.port.out;

import ru.hgd.sdlc.application.execution.port.in.WorkerRoutingQueries.WorkerIdentity;

public interface LocalWorkerMetricOwnership {
    WorkerIdentity identity();
}
