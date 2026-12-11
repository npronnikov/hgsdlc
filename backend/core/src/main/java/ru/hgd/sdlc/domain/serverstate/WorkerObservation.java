package ru.hgd.sdlc.domain.serverstate;

import java.time.Instant;
import java.util.UUID;

public record WorkerObservation<T>(String workerId, UUID incarnationId, Instant capturedAt, T value) {}
