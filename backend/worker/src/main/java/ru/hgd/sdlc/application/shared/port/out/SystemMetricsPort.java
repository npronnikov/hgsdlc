package ru.hgd.sdlc.application.shared.port.out;

public interface SystemMetricsPort {
    SystemMetrics read();

    record SystemMetrics(Double cpuPercent, long memUsedBytes, long memTotalBytes) {}
}
