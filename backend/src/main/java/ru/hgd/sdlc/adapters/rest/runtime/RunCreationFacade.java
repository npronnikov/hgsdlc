package ru.hgd.sdlc.adapters.rest.runtime;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.adapters.rest.runtime.RuntimeController.RunCreateRequest;
import ru.hgd.sdlc.adapters.rest.runtime.RuntimeController.RunCreateResponse;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCommandUseCase;
import ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase;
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
    private final RunWakeUseCase runWorkers;

    public RunCreateResponse create(RunCreateRequest request, UUID projectId,
            RunLaunchSource launchSource, User actor) {
        if (request == null) {
            throw new ValidationException("Request body is required");
        }
        RunEntity run = commands.createRun(mapper.toCreateRunCommand(request, projectId, launchSource), actor);
        RunCreateResponse created = mapper.toRunCreateResponse(run);
        runWorkers.wakeAfterCommit(run.getId());
        return created;
    }
}
