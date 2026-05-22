package ru.hgd.sdlc.adapters.plugin.shared;

import ru.hgd.sdlc.application.shared.port.out.SystemMetricsPort;

import java.lang.management.ManagementFactory;

public class DefaultSystemMetricsAdapter implements SystemMetricsPort {
    @Override
    public SystemMetrics read() {
        return read(ManagementFactory.getOperatingSystemMXBean());
    }

    SystemMetrics read(java.lang.management.OperatingSystemMXBean bean) {
        if (!(bean instanceof com.sun.management.OperatingSystemMXBean sunBean)) {
            throw new IllegalStateException("OS MX bean does not expose system metrics");
        }
        double load = sunBean.getCpuLoad();
        Double cpuPercent = load < 0 ? null : load * 100.0;
        long total = sunBean.getTotalMemorySize();
        return new SystemMetrics(cpuPercent, total - sunBean.getFreeMemorySize(), total);
    }
}
