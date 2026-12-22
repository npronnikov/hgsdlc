package ru.hgd.sdlc.application.execution.result;

public enum NodeLogSource {
    STDOUT,
    STDERR,
    STDOUT_TAIL, STDERR_TAIL,
    STDOUT_SNAPSHOT, STDERR_SNAPSHOT;

    public boolean stderr() {
        return this == STDERR || this == STDERR_TAIL || this == STDERR_SNAPSHOT;
    }
}
