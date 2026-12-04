package ru.hgd.sdlc.worker.application.port.out;

import ru.hgd.sdlc.worker.domain.WorkerPool;

public interface WorkerPoolRepositoryPort {
    void lockAll();

    WorkerPool assignmentPool(long staleMs, String excluded);
}
