package ru.hgd.sdlc.worker.application.port.in;

public interface RunQueuePort {
    void heartbeat() throws InterruptedException;

    void scan();

    void stopScan();

    void admitProjectWaiters();
}
