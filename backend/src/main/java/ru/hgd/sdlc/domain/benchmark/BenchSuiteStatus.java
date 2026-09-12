package ru.hgd.sdlc.domain.benchmark;

public enum BenchSuiteStatus {
    RUNNING,
    CANCELLED,
    COMPLETED,
    FAILED;

    public boolean isTerminal() {
        return this == COMPLETED || this == FAILED || this == CANCELLED;
    }
}
