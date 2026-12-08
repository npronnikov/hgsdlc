package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.RunWork;

import java.io.IOException;
import java.time.Duration;

@FunctionalInterface
public interface RunStopProcessPort {
    boolean stopAndConfirm(RunWork work, Duration timeout) throws IOException, InterruptedException;
}
