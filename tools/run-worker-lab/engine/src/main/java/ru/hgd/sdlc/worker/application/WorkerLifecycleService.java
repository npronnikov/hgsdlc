package ru.hgd.sdlc.worker.application;

import java.io.IOException;
import java.net.URI;
import java.util.UUID;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.worker.application.port.in.WorkerLifecyclePort;
import ru.hgd.sdlc.worker.domain.LabException;

@Service
public class WorkerLifecycleService implements WorkerLifecyclePort {
    private final WorkerRegistryService registry;
    private final RunRecoveryService recovery;
    private final LocalRunAdmission admission;

    public WorkerLifecycleService(WorkerRegistryService registry, RunRecoveryService recovery, LocalRunAdmission admission) {
        this.registry = registry;
        this.recovery = recovery;
        this.admission = admission;
    }

    @Override
    public void start(URI address, UUID volumeId) throws IOException {
        registry.register(address, volumeId);
        recovery.recover();
        registry.ready();
    }

    @Override
    public void stop() {
        try {
            registry.close();
        } finally {
            admission.shutdown();
        }
    }

    @Override
    public WorkerStatus status() {
        if (!registry.isReady()) throw LabException.unavailable("Worker is starting");
        return new WorkerStatus(registry.self().id(), registry.self().incarnation(), admission.occupied());
    }
}
