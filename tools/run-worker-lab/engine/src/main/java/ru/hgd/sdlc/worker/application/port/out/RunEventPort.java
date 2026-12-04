package ru.hgd.sdlc.worker.application.port.out;

import java.util.UUID;

public interface RunEventPort {
    /** Appends an event in the caller's transaction and propagates persistence failures. */
    void append(UUID run, String event, String detail);

    /** Records a diagnostic event and tolerates a database failure. */
    void record(UUID run, String event, String detail);
}
