package ru.hgd.sdlc.application.serverstate.port.out;

public interface ServerMetricSettings {
    int getServerMetricIntervalSeconds();

    int getServerMetricRetentionDays();
}
