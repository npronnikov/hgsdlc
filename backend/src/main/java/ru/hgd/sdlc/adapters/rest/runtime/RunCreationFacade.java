package ru.hgd.sdlc.adapters.rest.runtime;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.hgd.sdlc.adapters.rest.runtime.RuntimeController.RunCreateRequest;
import ru.hgd.sdlc.adapters.rest.runtime.RuntimeController.RunCreateResponse;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCommandUseCase;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

@Component
@RequiredArgsConstructor
public class RunCreationFacade {
    private final ExecutionCommandUseCase commands;
    private final RuntimeRestMapper mapper;

    public RunCreateResponse create(RunCreateRequest request, UUID projectId,
            RunLaunchSource launchSource, User actor) {
        if (request == null) {
            throw new ValidationException("Request body is required");
        }
        RunEntity run = commands.createRun(mapper.toCreateRunCommand(request, projectId, launchSource), actor);
        RunCreateResponse created = mapper.toRunCreateResponse(run);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            UUID runId = run.getId();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    commands.dispatchStartRun(runId);
                }
            });
        } else {
            commands.dispatchStartRun(run.getId());
        }
        return created;
    }
}
