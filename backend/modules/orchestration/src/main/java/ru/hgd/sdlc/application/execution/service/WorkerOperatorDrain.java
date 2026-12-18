package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.port.in.WorkerOperatorDrainUseCase;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class WorkerOperatorDrain implements WorkerOperatorDrainUseCase {
    private final WorkerRegistryRepository registry;
    private final WorkerSettingQueries settings;

    @Override
    public void request(String workerId, UUID incarnationId) {
        var target = target(workerId, incarnationId);
        if (registry.beginOperatorDrain(target)) {
            return;
        }
        requireRegistered(target);
        throw new ConflictException("The selected worker incarnation cannot enter operator drain");
    }

    @Override
    public void requestShutdown(String workerId, UUID incarnationId, String actorId) {
        var target = target(workerId, incarnationId);
        var staleAfter = WorkerScheduleTimers.heartbeatStaleAfter(settings::findById);
        if (registry.requestOperatorShutdown(target, actorId, staleAfter)) {
            return;
        }
        requireRegistered(target);
        throw new ConflictException("The selected worker incarnation cannot be stopped");
    }

    private Identity target(String workerId, UUID incarnationId) {
        if (incarnationId == null) {
            throw new ValidationException("Worker incarnation is required");
        }
        return new Identity(workerId, incarnationId);
    }

    private void requireRegistered(Identity target) {
        if (registry.findByWorkerId(target.workerId()).isEmpty()) {
            throw new NotFoundException("Worker not found");
        }
    }
}
