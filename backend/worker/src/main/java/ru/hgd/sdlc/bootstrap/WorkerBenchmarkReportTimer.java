package ru.hgd.sdlc.bootstrap;

import ru.hgd.sdlc.application.benchmark.BenchmarkReportPublication;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleLeadership;

public record WorkerBenchmarkReportTimer(BenchmarkReportPublication reports, WorkerScheduleLeadership leadership) {
    public void publish() {
        if (leadership.elect()) {
            reports.compareCompletedAsLeader(leadership);
        }
    }
}
