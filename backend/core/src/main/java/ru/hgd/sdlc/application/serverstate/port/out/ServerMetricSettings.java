package ru.hgd.sdlc.application.serverstate.port.out;

public interface ServerMetricSettings {
    Schedule readSchedule();

    record Schedule(int intervalSeconds, int retentionDays) { }
}
