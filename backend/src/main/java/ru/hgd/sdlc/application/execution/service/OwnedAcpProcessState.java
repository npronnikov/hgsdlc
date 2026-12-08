package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class OwnedAcpProcessState {
    private final RunWorkerQueueRepository queue;
    private final ExecutionRunRepository runs;

    public Optional<OwnedRun> snapshot(Identity owner, UUID runId) {
        return queue.findOwnedRun(owner, runId);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean record(OwnedRun expected, ProcessState process) {
        if (expected.status().isStoppingOrCancelled()) {
            return false;
        }
        var run = lockCurrentRun(expected);
        if (run.isEmpty()) {
            return false;
        }
        var current = run.get();
        current.setAcpProcessStatus(process.status());
        current.setAcpProcessPid(process.pid());
        current.setAcpProcessStartedAt(process.startedAt());
        current.setAcpProcessLastSeenAt(process.lastSeenAt());
        current.setAcpProcessCommand(process.command());
        runs.save(current);
        return true;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean clear(OwnedRun expected, AcpProcessStatus status, Instant lastSeenAt) {
        var run = lockCurrentRun(expected);
        if (run.isEmpty()) {
            return false;
        }
        var current = run.get();
        current.setAcpProcessStatus(status);
        current.setAcpProcessPid(null);
        current.setAcpProcessLastSeenAt(lastSeenAt);
        runs.save(current);
        return true;
    }

    private Optional<RunEntity> lockCurrentRun(OwnedRun expected) {
        if (!queue.lockForTransition(expected.fence(), expected.status())) {
            return Optional.empty();
        }
        return runs.findByIdForUpdate(expected.fence().runId());
    }

    public record ProcessState(AcpProcessStatus status, Long pid, Instant startedAt, Instant lastSeenAt,
                               String command) {}
}
