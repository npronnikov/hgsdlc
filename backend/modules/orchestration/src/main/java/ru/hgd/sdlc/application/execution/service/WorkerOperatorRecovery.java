package ru.hgd.sdlc.application.execution.service;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.port.in.WorkerOperatorRecoveryUseCase;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.result.WorkerRecoveryConfirmation;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

@Service
public class WorkerOperatorRecovery implements WorkerOperatorRecoveryUseCase {
    private final WorkerRegistryRepository registry;
    private final WorkerSettingQueries settings;

    public WorkerOperatorRecovery(WorkerRegistryRepository registry, WorkerSettingQueries settings) {
        this.registry = registry;
        this.settings = settings;
    }

    @Override
    public WorkerRecoveryConfirmation confirm(String workerId, UUID incarnationId, UUID predecessorId,
            String comment, UUID actorId, String actorName) {
        if (workerId == null || workerId.isBlank() || workerId.length() > 160
                || incarnationId == null || predecessorId == null) {
            throw new ValidationException("Worker and generation identifiers are required");
        }
        String normalized = comment == null ? "" : comment.strip();
        if (normalized.isEmpty() || normalized.codePointCount(0, normalized.length()) > 1000) {
            throw new ValidationException("Recovery comment must contain between 1 and 1000 characters");
        }
        var saved = registry.confirmRecovery(new Identity(workerId, incarnationId), predecessorId,
                        normalized, actorId.toString(), actorName, WorkerScheduleTimers.heartbeatStaleAfter(settings::findById))
                .orElseThrow(() -> new ConflictException("Worker recovery has changed. Refresh and retry."));
        return new WorkerRecoveryConfirmation(saved.predecessorIncarnationId(), saved.volumeId(),
                saved.comment(), saved.actorName(), saved.confirmedAt());
    }
}
