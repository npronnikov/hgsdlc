package ru.hgd.sdlc.application.benchmark;

import java.util.UUID;

/** Legacy worker leadership is retained during the scheduler transition. */
public interface BenchmarkReportLease {
    boolean lockCurrentLeader();
    boolean isCurrentLeader();
    default UUID incarnationId() { return null; }
}
