package ru.hgd.sdlc.worker.domain;

import java.util.List;
import java.util.Optional;

public record WorkerPool(List<Candidate> candidates) {
    public record Candidate(String workerId, String status, int capacity, long queued,
                            boolean heartbeatFresh, String exclusion) {}

    public Optional<String> shortestQueue() {
        return candidates.stream().filter(candidate -> candidate.exclusion() == null)
                .map(Candidate::workerId).findFirst();
    }
}
