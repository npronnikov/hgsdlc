package ru.hgd.sdlc.application.execution.port.out;

public interface ScheduleLeadership extends ru.hgd.sdlc.application.benchmark.BenchmarkReportLease {
    default boolean elect() { return true; }

    default java.util.UUID incarnationId() { return null; }

    void lockElection();

    boolean lockCurrentLeader();

    boolean isCurrentLeader();
}
