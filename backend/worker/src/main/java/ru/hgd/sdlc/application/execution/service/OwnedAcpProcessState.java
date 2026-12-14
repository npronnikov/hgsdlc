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
        return queue.lockForTransition(expected.fence(), expected.status())
                && runs.recordAcpProcess(expected.fence().runId(), process.status(), process.pid(),
                        process.startedAt(), process.lastSeenAt(), process.command()) == 1;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean clear(OwnedRun expected, AcpProcessStatus status, Instant lastSeenAt) {
        return queue.lockForTransition(expected.fence(), expected.status())
                && runs.clearAcpProcess(expected.fence().runId(), status, lastSeenAt) == 1;
    }

    public record ProcessState(AcpProcessStatus status, Long pid, Instant startedAt, Instant lastSeenAt,
                               String command) {}
}
