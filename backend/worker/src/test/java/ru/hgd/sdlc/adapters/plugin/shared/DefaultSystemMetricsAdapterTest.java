package ru.hgd.sdlc.adapters.plugin.shared;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import ru.hgd.sdlc.application.shared.port.out.SystemMetricsPort;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DefaultSystemMetricsAdapterTest {

    @Test
    @EnabledOnOs(OS.MAC)
    void vmStatUsesOnlyTheCLocaleAndProducesParseableStatistics() throws Exception {
        var builder = DefaultSystemMetricsAdapter.vmStatCommand();
        assertFalse(builder.environment().containsKey("HGSDLC_ENV_CANARY"));
        assertEquals(1, builder.environment().size());
        assertEquals("C", builder.environment().get("LC_ALL"));
        var process = builder.start();
        String stats = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor());
        assertTrue(DefaultSystemMetricsAdapter.parseMacAvailable(stats) >= 0);
    }

    private com.sun.management.OperatingSystemMXBean sunBean(double cpuLoad, long totalBytes, long freeBytes) {
        return new com.sun.management.OperatingSystemMXBean() {
            @Override
            public double getCpuLoad() {
                return cpuLoad;
            }

            @Override
            public long getTotalMemorySize() {
                return totalBytes;
            }

            @Override
            public long getFreeMemorySize() {
                return freeBytes;
            }

            @Override
            public long getCommittedVirtualMemorySize() {
                return 0;
            }

            @Override
            public long getTotalSwapSpaceSize() {
                return 0;
            }

            @Override
            public long getFreeSwapSpaceSize() {
                return 0;
            }

            @Override
            public double getProcessCpuLoad() {
                return 0;
            }

            @Override
            public long getProcessCpuTime() {
                return 0;
            }

            @Override
            public String getName() {
                return "test";
            }

            @Override
            public String getArch() {
                return "test";
            }

            @Override
            public String getVersion() {
                return "test";
            }

            @Override
            public int getAvailableProcessors() {
                return 1;
            }

            @Override
            public double getSystemLoadAverage() {
                return 0;
            }

            @Override
            public javax.management.ObjectName getObjectName() {
                return null;
            }
        };
    }

    @Test
    void readsCpuPercentAndMemoryFromSunBean() {
        SystemMetricsPort.SystemMetrics metrics = new DefaultSystemMetricsAdapter()
                .read(sunBean(0.125, 16_000L, 4_000L));

        assertEquals(12.5, metrics.cpuPercent());
        assertEquals(12_000L, metrics.memUsedBytes());
        assertEquals(16_000L, metrics.memTotalBytes());
    }

    @Test
    void negativeCpuLoadBecomesNullPercent() {
        SystemMetricsPort.SystemMetrics metrics = new DefaultSystemMetricsAdapter()
                .read(sunBean(-1.0, 16_000L, 4_000L));

        assertNull(metrics.cpuPercent());
        assertEquals(12_000L, metrics.memUsedBytes());
        assertEquals(16_000L, metrics.memTotalBytes());
    }

    @Test
    void linuxAvailableMemoryExcludesReclaimableCacheFromUsedMemory() {
        String memInfo = "MemTotal:       16384 kB\nMemFree:         1024 kB\nMemAvailable:   10240 kB\n";

        Long available = DefaultSystemMetricsAdapter.parseLinuxAvailable(memInfo, 16_384L * 1024);
        SystemMetricsPort.SystemMetrics metrics = new DefaultSystemMetricsAdapter()
                .read(sunBean(0.25, 16_384L * 1024, 1_024L * 1024), available);

        assertEquals(6_144L * 1024, metrics.memUsedBytes());
        assertEquals(16_384L * 1024, metrics.memTotalBytes());
    }

    @Test
    void linuxHostAvailabilityIsNotAppliedToCgroupLimitedMemory() {
        String memInfo = "MemTotal:       65536 kB\nMemAvailable:   49152 kB\n";

        assertNull(DefaultSystemMetricsAdapter.parseLinuxAvailable(memInfo, 16_384L * 1024));
    }

    @Test
    void macAvailableMemoryIncludesInactiveAndSpeculativePages() {
        String vmStat = "Mach Virtual Memory Statistics: (page size of 16384 bytes)\n"
                + "Pages free: 100.\nPages inactive: 300.\nPages speculative: 50.\n";

        assertEquals(450L * 16_384, DefaultSystemMetricsAdapter.parseMacAvailable(vmStat));
    }

    @Test
    void beanWithoutSunExtensionsIsRejected() {
        java.lang.management.OperatingSystemMXBean plain = new java.lang.management.OperatingSystemMXBean() {
            @Override
            public String getName() {
                return "test";
            }

            @Override
            public String getArch() {
                return "test";
            }

            @Override
            public String getVersion() {
                return "test";
            }

            @Override
            public int getAvailableProcessors() {
                return 1;
            }

            @Override
            public double getSystemLoadAverage() {
                return 0;
            }

            @Override
            public javax.management.ObjectName getObjectName() {
                return null;
            }
        };

        assertThrows(IllegalStateException.class, () -> new DefaultSystemMetricsAdapter().read(plain));
    }

    @Test
    void liveReadFallsBackToRealBean() {
        SystemMetricsPort.SystemMetrics metrics = new DefaultSystemMetricsAdapter().read();

        assertTrue(metrics.memTotalBytes() > 0);
        assertTrue(metrics.memUsedBytes() > 0 && metrics.memUsedBytes() <= metrics.memTotalBytes());
    }
}
