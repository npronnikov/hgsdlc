package ru.hgd.sdlc.adapters.internal.worker;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.Optional;
import java.util.UUID;

@Component
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
public final class WorkerRunAccess {
    private final ObjectProvider<WorkerRegistrationSession> registration;
    private final RunWorkerQueueRepository queue;
    private final ExecutionGateInstanceRepository gates;

    public WorkerRunAccess(ObjectProvider<WorkerRegistrationSession> registration, RunWorkerQueueRepository queue,
            ExecutionGateInstanceRepository gates) {
        this.registration = registration;
        this.queue = queue;
        this.gates = gates;
    }

    Optional<OwnedRun> findOwnedRun(UUID runId, String workerId, UUID incarnationId, User actor) {
        if (actor == null) {
            throw new AccessDeniedException("A user credential is required for worker I/O");
        }
        if (workerId == null || workerId.isBlank() || incarnationId == null) {
            throw new ValidationException("Worker identity is required");
        }
        var session = registration.getIfAvailable();
        if (session == null) {
            throw new RunWorkerUnavailableException("The assigned Run worker is unavailable");
        }
        var identity = new Identity(workerId, incarnationId);
        return identity.equals(session.identity()) && session.canAccessOwnedWorkspace()
                ? queue.findOwnedRun(identity, runId) : Optional.empty();
    }

    UUID requireOwnedGate(UUID runId, UUID gateId) {
        if (gates.findRunIdByGateId(gateId).filter(runId::equals).isEmpty()) {
            throw new NotFoundException("Gate not found: " + gateId);
        }
        return gateId;
    }
}
