package ru.hgd.sdlc.application.execution.service;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

@Service
public class WorkerPlacementService {
    private final WorkerRegistryRepository registry;
    private final RunWorkerQueueRepository queue;

    public WorkerPlacementService(WorkerRegistryRepository registry, RunWorkerQueueRepository queue) {
        this.registry = registry;
        this.queue = queue;
    }

    /** Called after locking the project, in the same READ COMMITTED transaction that will insert the Run. */
    public Optional<Identity> select(String profileKey, long settingsRevision, Duration heartbeatTimeout) {
        return selectLocked(lockCandidates(profileKey, settingsRevision, heartbeatTimeout));
    }

    List<Identity> lockCandidates(String profileKey, long settingsRevision, Duration heartbeatTimeout) {
        return registry.lockAssignableWorkers(profileKey, settingsRevision, heartbeatTimeout);
    }

    Optional<Identity> selectLocked(List<Identity> eligible) {
        var counts = queue.countReadyByWorker(eligible.stream().map(Identity::workerId).toList());
        return eligible.stream().min(Comparator
                .comparingLong((Identity identity) -> counts.getOrDefault(identity.workerId(), 0L))
                .thenComparing(Identity::workerId));
    }
}
