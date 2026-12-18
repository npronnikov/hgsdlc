package ru.hgd.sdlc.application.execution.port.in;

import java.util.Collection;
import java.util.Map;

/** Number of ready work items currently assigned to each addressed worker. */
@FunctionalInterface
public interface WorkerQueuedRunCounts {
    Map<String, Long> countReadyByWorker(Collection<String> workerIds);
}
