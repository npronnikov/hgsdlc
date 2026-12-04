package ru.hgd.sdlc.worker.application;

import java.io.IOException;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.worker.domain.LabRunEntity;
import ru.hgd.sdlc.worker.application.port.out.AcpProcessPort;
import ru.hgd.sdlc.worker.application.port.out.RunRepositoryPort;

@Service
public class RunRecoveryService {
    private final AcpProcessPort processes;
    private final RunRepositoryPort runs;
    private final WorkerRegistryService registry;
    private final RunStateTxService tx;

    public RunRecoveryService(AcpProcessPort processes, RunRepositoryPort runs,
                              WorkerRegistryService registry, RunStateTxService tx) {
        this.processes = processes;
        this.runs = runs;
        this.registry = registry;
        this.tx = tx;
    }

    public void recover() throws IOException {
        processes.recover();
        String owner = registry.self().id();
        runs.ids(owner, LabRunEntity.Status.RUNNING).forEach(id -> tx.recoverRunning(id, registry.binding(id).assignment()));
        runs.ids(owner, LabRunEntity.Status.STOPPING).forEach(id -> tx.cancelAfterExit(id, registry.binding(id).assignment()));
    }
}
