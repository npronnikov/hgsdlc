package ru.hgd.sdlc.application.scheduling;

import java.util.function.Supplier;

/** A job's domain owner supplies one handler. I/O stays outside the fenced transaction. */
public interface ScheduledJobHandler {
    SchedulerJobName job();

    SchedulerJobResult execute(Context context);

    interface Context {
        SchedulerTaskData task();
        SchedulerTarget target();
        SchedulerExecution.Lease lease();
        boolean ownsLease();

        /** Guard each transaction that changes protected business data. */
        <T> T transaction(Supplier<T> operation);
    }
}
