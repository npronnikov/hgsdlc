package ru.hgd.sdlc.adapters.plugin.shared;

import ru.hgd.sdlc.application.shared.port.out.SystemMetricsPort;

import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class DefaultSystemMetricsAdapter implements SystemMetricsPort {
    private static final Pattern MAC_PAGE_SIZE = Pattern.compile("page size of (\\d+) bytes");
    private static final Pattern MAC_PAGE_COUNT = Pattern.compile("^Pages (free|inactive|speculative):\\s*(\\d+)\\.$", Pattern.MULTILINE);

    @Override
    public SystemMetrics read() {
        return read(ManagementFactory.getOperatingSystemMXBean());
    }

    SystemMetrics read(java.lang.management.OperatingSystemMXBean bean) {
        if (!(bean instanceof com.sun.management.OperatingSystemMXBean sunBean)) {
            throw new IllegalStateException("OS MX bean does not expose system metrics");
        }
        return read(bean, availableMemory(sunBean.getTotalMemorySize()));
    }

    SystemMetrics read(java.lang.management.OperatingSystemMXBean bean, Long availableBytes) {
        if (!(bean instanceof com.sun.management.OperatingSystemMXBean sunBean)) {
            throw new IllegalStateException("OS MX bean does not expose system metrics");
        }
        double load = sunBean.getCpuLoad();
        Double cpuPercent = load < 0 ? null : load * 100.0;
        long total = sunBean.getTotalMemorySize();
        long free = availableBytes != null && availableBytes >= 0 && availableBytes <= total
                ? availableBytes : sunBean.getFreeMemorySize();
        return new SystemMetrics(cpuPercent, total - free, total);
    }

    private Long availableMemory(long totalBytes) {
        String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (osName.startsWith("linux")) {
            try {
                return parseLinuxAvailable(Files.readString(Path.of("/proc/meminfo")), totalBytes);
            } catch (IOException | NumberFormatException ignored) {
                return null;
            }
        }
        if (osName.startsWith("mac")) {
            Process process = null;
            try {
                process = vmStatCommand().start();
                if (!process.waitFor(2, TimeUnit.SECONDS) || process.exitValue() != 0) {
                    return null;
                }
                return parseMacAvailable(new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
            } catch (IOException | NumberFormatException ignored) {
                return null;
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return null;
            } finally {
                if (process != null && process.isAlive()) process.destroyForcibly();
            }
        }
        return null;
    }

    static ProcessBuilder vmStatCommand() {
        var builder = new ProcessBuilder("/usr/bin/vm_stat");
        ChildProcessEnvironment.install(builder, java.util.Map.of("LC_ALL", "C"));
        return builder;
    }

    static Long parseLinuxAvailable(String memInfo, long totalBytes) {
        Long hostTotal = null;
        Long available = null;
        for (String line : memInfo.split("\\R")) {
            if (line.startsWith("MemTotal:")) hostTotal = parseKilobytes(line);
            if (line.startsWith("MemAvailable:")) available = parseKilobytes(line);
        }
        if (hostTotal == null || available == null || hostTotal <= 0 || available < 0) return null;
        // /proc/meminfo reports host values. Do not mix them with a JVM cgroup memory limit.
        if (Math.abs(totalBytes - hostTotal) > hostTotal / 20) return null;
        return Math.min(available, totalBytes);
    }

    private static Long parseKilobytes(String line) {
        String[] parts = line.substring(line.indexOf(':') + 1).trim().split("\\s+");
        if (parts.length != 2 || !parts[1].equals("kB")) return null;
        try {
            return Math.multiplyExact(Long.parseLong(parts[0]), 1024);
        } catch (ArithmeticException ex) {
            return null;
        }
    }

    static Long parseMacAvailable(String vmStat) {
        Matcher pageSizeMatch = MAC_PAGE_SIZE.matcher(vmStat);
        if (!pageSizeMatch.find()) return null;
        long pageSize = Long.parseLong(pageSizeMatch.group(1));
        long pages = 0;
        int found = 0;
        Matcher countMatch = MAC_PAGE_COUNT.matcher(vmStat);
        while (countMatch.find()) {
            pages = Math.addExact(pages, Long.parseLong(countMatch.group(2)));
            found++;
        }
        return found == 3 ? Math.multiplyExact(pages, pageSize) : null;
    }
}
