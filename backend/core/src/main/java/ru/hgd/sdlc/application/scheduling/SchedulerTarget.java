package ru.hgd.sdlc.application.scheduling;

import java.util.Objects;
import java.util.UUID;

/** An unbound worker target may be journaled while the worker is offline; execution needs its incarnation. */
public record SchedulerTarget(SchedulerJobName.Scope kind, String workerId, UUID incarnationId) {
    public SchedulerTarget {
        Objects.requireNonNull(kind, "kind");
        if (kind == SchedulerJobName.Scope.GLOBAL) {
            if (workerId != null || incarnationId != null) {
                throw new IllegalArgumentException("Global scheduler target has no worker identity");
            }
        } else if (workerId == null || workerId.isBlank() || workerId.length() > 160) {
            throw new IllegalArgumentException("Worker scheduler target requires worker ID");
        }
    }

    public static SchedulerTarget global() {
        return new SchedulerTarget(SchedulerJobName.Scope.GLOBAL, null, null);
    }

    public static SchedulerTarget worker(String workerId, UUID incarnationId) {
        return new SchedulerTarget(SchedulerJobName.Scope.WORKER, workerId, Objects.requireNonNull(incarnationId));
    }

    public static SchedulerTarget initial(SchedulerTaskData task) {
        return task.workerId() == null ? global()
                : new SchedulerTarget(SchedulerJobName.Scope.WORKER, task.workerId(), null);
    }

    public boolean bound() {
        return kind == SchedulerJobName.Scope.GLOBAL || incarnationId != null;
    }

    public boolean matches(SchedulerTaskData task) {
        return kind == task.job().scope() && Objects.equals(workerId, task.workerId());
    }
}
