package ru.hgd.sdlc.worker.application;

import java.net.URI;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.worker.domain.WorkerInstance;
import ru.hgd.sdlc.worker.domain.WorkerInstance.Assignment;
import ru.hgd.sdlc.worker.domain.WorkerInstance.Binding;
import ru.hgd.sdlc.worker.application.port.out.WorkerRepositoryPort;

@Service
public class WorkerRegistryService {
    private final WorkerRepositoryPort workers;
    private final long staleMs;
    private final int capacity;
    private final String workerId;
    private final UUID incarnation = UUID.randomUUID();
    private volatile WorkerInstance self;
    private volatile boolean ready;

    public WorkerRegistryService(WorkerRepositoryPort workers,
                                 @Value("${lab.stale-ms}") long staleMs,
                                 @Value("${lab.capacity}") int capacity,
                                 @Value("${lab.worker-id}") String workerId) {
        this.workers = workers;
        this.staleMs = staleMs;
        this.capacity = capacity;
        this.workerId = workerId;
    }

    public void register(URI advertised, UUID volumeId) {
        WorkerInstance worker = new WorkerInstance(workerId, incarnation, advertised);
        workers.register(worker, volumeId, capacity);
        self = worker;
    }

    public void ready() {
        if (!workers.heartbeat(self, capacity, "READY")) {
            throw new IllegalStateException("Worker registration replaced");
        }
        ready = true;
    }

    public void heartbeat() {
        if (ready && !workers.heartbeat(self, capacity, "READY")) {
            ready = false;
        }
    }

    public void close() {
        ready = false;
        if (self != null) {
            workers.heartbeat(self, capacity, "UNREACHABLE");
        }
    }

    public boolean isReady() { return ready; }
    public String workerId() { return workerId; }
    public UUID incarnation() { return incarnation; }
    public WorkerInstance self() { return self; }
    public Binding binding(UUID id) { return workers.binding(id, staleMs); }

    public boolean local(UUID id, Assignment expected) {
        if (!ready || !self.id().equals(expected.workerId()) || !self.incarnation().equals(expected.incarnation())) {
            return false;
        }
        return binding(id).assignment().equals(expected);
    }

    public void observeAvailability() {
        workers.observe(staleMs);
    }
}
