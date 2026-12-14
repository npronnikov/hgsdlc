package ru.hgd.sdlc.application.benchmark;

import java.util.UUID;

public interface BenchmarkLocalEvidenceCleanup {
    void deleteEvidence(UUID runId);
}
