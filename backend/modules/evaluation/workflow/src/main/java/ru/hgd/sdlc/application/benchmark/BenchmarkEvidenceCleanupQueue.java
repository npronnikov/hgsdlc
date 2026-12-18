package ru.hgd.sdlc.application.benchmark;

import java.nio.file.Path;
import java.util.Set;

/** Requests destruction of the evidence by its current workspace owner after commit. */
public interface BenchmarkEvidenceCleanupQueue {
    boolean lockOwners(Set<String> owners);
    void enqueue(String workerId, String targetKey, Path path);
}
