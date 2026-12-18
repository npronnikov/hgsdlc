package ru.hgd.sdlc.application.execution.exception;

import ru.hgd.sdlc.domain.shared.ConflictException;

/** A launch rejected by the global project/branch parallelism policy. */
public class RunParallelismConflictException extends ConflictException {
    public RunParallelismConflictException(String message) {
        super(message);
    }
}
