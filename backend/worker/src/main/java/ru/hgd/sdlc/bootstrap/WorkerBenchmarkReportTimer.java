package ru.hgd.sdlc.bootstrap;

import org.springframework.scheduling.annotation.Scheduled;
import ru.hgd.sdlc.application.benchmark.BenchmarkReportPublication;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleLeadership;

public record WorkerBenchmarkReportTimer(BenchmarkReportPublication reports, WorkerScheduleLeadership leadership) {
    @Scheduled(fixedDelayString = "${benchmark.comparison-interval-ms:10000}",
            initialDelayString = "${benchmark.comparison-initial-delay-ms:25000}")
    public void publish() {
        if (leadership.elect()) {
            reports.compareCompletedAsLeader(leadership);
        }
    }
}
