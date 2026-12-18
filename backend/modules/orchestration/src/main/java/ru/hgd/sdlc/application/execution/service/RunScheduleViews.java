package ru.hgd.sdlc.application.execution.service;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.command.CreateRunScheduleCommand;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.ScheduleView;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

/** Maps schedule responses after the owner operation returns from its transaction. */
@Component
public class RunScheduleViews {
    private final RunScheduleService schedules;

    public RunScheduleViews(RunScheduleService schedules) {
        this.schedules = schedules;
    }

    public ScheduleView create(CreateRunScheduleCommand command, User actor) {
        return RuntimeViewMapper.schedule(schedules.create(command, actor));
    }

    public ScheduleView update(UUID scheduleId, CreateRunScheduleCommand command) {
        return RuntimeViewMapper.schedule(schedules.update(scheduleId, command));
    }

    public ScheduleView pause(UUID scheduleId) {
        return RuntimeViewMapper.schedule(schedules.pause(scheduleId));
    }

    public ScheduleView resume(UUID scheduleId) {
        return RuntimeViewMapper.schedule(schedules.resume(scheduleId));
    }

    public ScheduleView triggerNow(UUID scheduleId, String clientKey, User actor) {
        return RuntimeViewMapper.schedule(schedules.triggerNow(scheduleId, clientKey, actor));
    }

    public void delete(UUID scheduleId) {
        schedules.delete(scheduleId);
    }
}
