package ru.hgd.sdlc.scheduler;

import ru.hgd.sdlc.application.scheduling.SchedulerExecution;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerTaskData;

import java.time.Instant;
import java.util.List;

public interface SchedulerScheduleQueries {
    List<Entry> schedules(SchedulerJobName filter);

    record Entry(SchedulerTaskData task, Instant nextExecution, boolean paused, boolean picked, String pickedBy,
                 Instant lastSuccess, Instant lastFailure, int consecutiveFailures, SchedulerExecution execution) {}
}
