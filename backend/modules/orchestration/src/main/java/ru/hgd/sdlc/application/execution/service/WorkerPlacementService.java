package ru.hgd.sdlc.application.execution.service;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;

import java.time.Duration;
import java.util.Comparator;
import java.util.Optional;

@Service
public class WorkerPlacementService {
    private final WorkerRegistryRepository registry;
    private final RunWorkerQueueRepository queue;

    public WorkerPlacementService(WorkerRegistryRepository registry, RunWorkerQueueRepository queue) {
        this.registry = registry;
        this.queue = queue;
    }

    /** Uses current queue counts to rank candidates and locks the selected owner until the caller commits. */
    public Optional<Identity> select(String profileKey, long settingsRevision, Duration heartbeatTimeout) {
        var candidates = registry.findAssignableWorkers(profileKey, settingsRevision, heartbeatTimeout);
        var counts = queue.countReadyByWorker(candidates.stream().map(Identity::workerId).toList());
        return candidates.stream().sorted(Comparator
                .comparingLong((Identity identity) -> counts.getOrDefault(identity.workerId(), 0L))
                .thenComparing(Identity::workerId))
                .filter(candidate -> registry.lockAssignableWorker(candidate, profileKey, settingsRevision, heartbeatTimeout))
                .findFirst();
    }
}
