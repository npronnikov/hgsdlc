package ru.hgd.sdlc.bootstrap;

interface WorkerWriterFenceReadiness {
    boolean isReadyForTraffic();

    boolean isOperatorStopping();
}
