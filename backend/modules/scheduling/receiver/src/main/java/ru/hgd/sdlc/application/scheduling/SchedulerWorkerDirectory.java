package ru.hgd.sdlc.application.scheduling;

import java.util.List;
import java.util.UUID;

/** Read-only worker availability used by the scheduler planner and diagnostics. */
public interface SchedulerWorkerDirectory {
    record Worker(String workerId, UUID incarnationId, boolean ready) {}

    List<Worker> workers();
}
