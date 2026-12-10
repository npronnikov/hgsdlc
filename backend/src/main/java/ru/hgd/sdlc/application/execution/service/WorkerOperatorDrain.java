package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.port.in.WorkerOperatorDrainUseCase;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class WorkerOperatorDrain implements WorkerOperatorDrainUseCase {
    private final WorkerRegistryRepository registry;

    @Override
    public void request(String workerId, UUID incarnationId) {
        if (incarnationId == null) {
            throw new ValidationException("Worker incarnation is required");
        }
        var target = new Identity(workerId, incarnationId);
        if (registry.beginOperatorDrain(target)) {
            return;
        }
        if (registry.findByWorkerId(target.workerId()).isEmpty()) {
            throw new NotFoundException("Worker not found");
        }
        throw new ConflictException("The selected worker incarnation cannot enter operator drain");
    }
}
