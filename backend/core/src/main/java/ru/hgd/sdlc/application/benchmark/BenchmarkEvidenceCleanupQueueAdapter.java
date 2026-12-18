package ru.hgd.sdlc.application.benchmark;

import org.springframework.context.annotation.Conditional;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;

import java.nio.file.Path;
import java.util.Set;

@Conditional(WorkerExecutionMode.V2Schema.class)
public class BenchmarkEvidenceCleanupQueueAdapter implements BenchmarkEvidenceCleanupQueue {
    private final WorkspaceCleanupQueue queue;

    public BenchmarkEvidenceCleanupQueueAdapter(WorkspaceCleanupQueue queue) {
        this.queue = queue;
    }

    @Override
    public boolean lockOwners(Set<String> owners) {
        return queue.lockOwners(owners);
    }

    @Override
    public void enqueue(String workerId, String targetKey, Path path) {
        queue.enqueue(workerId, WorkspaceCleanupQueue.Kind.BENCHMARK_EVIDENCE, targetKey, path);
    }
}
