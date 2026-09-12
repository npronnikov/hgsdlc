package ru.hgd.sdlc.domain.benchmark;

public enum BenchCellStatus {
    PENDING,
    RUNNING,
    EVALUATING,
    DONE,
    FAILED,
    SKIPPED;

    public boolean isTerminal() {
        return this == DONE || this == FAILED || this == SKIPPED;
    }
}
