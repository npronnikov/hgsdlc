package ru.hgd.sdlc.worker.domain;

import java.net.URI;
import java.util.UUID;

public record WorkerInstance(String id, UUID incarnation, URI url) {
    public record Assignment(String workerId, UUID incarnation, long version) {}
    public record Binding(Assignment assignment, URI url, boolean available) {}
}
