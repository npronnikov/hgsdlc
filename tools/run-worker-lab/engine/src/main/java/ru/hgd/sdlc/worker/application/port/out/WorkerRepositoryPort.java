package ru.hgd.sdlc.worker.application.port.out;

import java.util.Optional;
import java.util.UUID;
import ru.hgd.sdlc.worker.domain.WorkerInstance;
import ru.hgd.sdlc.worker.domain.WorkerInstance.Binding;

public interface WorkerRepositoryPort extends WorkerPoolRepositoryPort {
    void register(WorkerInstance self, UUID volumeId, int capacity);

    boolean heartbeat(WorkerInstance worker, int capacity, String status);

    boolean lockIncarnation(WorkerInstance worker);

    Optional<String> shortestQueue(long staleMs, String excluded);

    boolean expired(String id, long staleMs);

    void observe(long staleMs);

    Binding binding(UUID id, long staleMs);
}
