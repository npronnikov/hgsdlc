package ru.hgd.sdlc.worker.application;

import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.worker.domain.LabRunEntity;
import ru.hgd.sdlc.worker.domain.WorkerInstance;
import ru.hgd.sdlc.worker.domain.WorkerInstance.Assignment;
import ru.hgd.sdlc.worker.domain.WorkerInstance.Binding;
import ru.hgd.sdlc.worker.application.port.out.RunRepositoryPort;
import ru.hgd.sdlc.worker.application.port.out.WorkerRepositoryPort;

@Service
public class WorkerRegistryService {
    private final WorkerRepositoryPort workers;
    private final RunRepositoryPort runs;
    private final long staleMs;
    private final int capacity;
    private final String workerId;
    private final UUID incarnation = UUID.randomUUID();
    private volatile WorkerInstance self;
    private volatile boolean ready;

    public WorkerRegistryService(WorkerRepositoryPort workers, RunRepositoryPort runs,
                                 @Value("${lab.stale-ms}") long staleMs,
                                 @Value("${lab.capacity}") int capacity,
                                 @Value("${lab.worker-id}") String workerId) {
        this.workers = workers;
        this.runs = runs;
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

    public List<UUID> abandoned() {
        workers.observe(staleMs);
        return runs.abandonedCreated(staleMs);
    }

    @Transactional
    public boolean transferCreated(UUID id) {
        workers.lockAll();
        LabRunEntity run = runs.lock(id);
        if (run.status() != LabRunEntity.Status.CREATED || !workers.expired(run.workerId(), staleMs)) {
            return false;
        }
        var target = workers.shortestQueue(staleMs, run.workerId());
        if (target.isEmpty()) {
            return false;
        }
        runs.transfer(id, target.get());
        runs.event(id, self.id(), self.incarnation(), "REASSIGNED", run.workerId() + " -> " + target.get());
        return true;
    }
}
