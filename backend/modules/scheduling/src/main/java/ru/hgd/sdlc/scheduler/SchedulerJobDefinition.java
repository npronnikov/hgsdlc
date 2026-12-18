package ru.hgd.sdlc.scheduler;

import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.domain.serverstate.SystemJobSchedule.Timing;

import java.time.Instant;

public interface SchedulerJobDefinition {
    SchedulerJobName name();

    Timing timing();

    Instant firstDue(Instant now);

    Instant nextDue(Instant completedAt);
}
