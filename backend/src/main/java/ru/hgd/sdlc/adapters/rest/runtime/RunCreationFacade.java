package ru.hgd.sdlc.adapters.rest.runtime;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.adapters.rest.idempotency.IdempotencyAspect;
import ru.hgd.sdlc.adapters.rest.runtime.RuntimeController.RunCreateRequest;
import ru.hgd.sdlc.adapters.rest.runtime.RuntimeController.RunCreateResponse;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCommandUseCase;
import ru.hgd.sdlc.application.execution.port.in.RunCreationUseCase;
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
    private final RunCreationUseCase ownedCreation;
    private final AuthorizationService authorization;

    public RunCreateResponse create(RunCreateRequest request, UUID projectId,
            RunLaunchSource launchSource, User actor) {
        if (request == null) {
            throw new ValidationException("Request body is required");
        }
        var receipt = IdempotencyAspect.delegatedRequest(RunCreateResponse.class);
        if (receipt != null) {
            Runnable requireAccess = () -> {
                if (projectId == null) {
                    throw new ValidationException("project_id is required");
                }
                if (launchSource == RunLaunchSource.PRODUCT_UI) {
                    authorization.requireLaunchFromProductUi(projectId, actor);
                } else {
                    authorization.requireLaunchFromRunConsole(projectId, actor);
                }
            };
            return ownedCreation.createWithReceipt(receipt, projectId, actor, requireAccess,
                    () -> mapper.toCreateRunCommand(request, projectId, launchSource), mapper::toRunCreateResponse);
        }
        RunEntity run = commands.createRun(mapper.toCreateRunCommand(request, projectId, launchSource), actor);
        RunCreateResponse created = mapper.toRunCreateResponse(run);
        runWorkers.wakeAfterCommit(run.getId());
        return created;
    }
}
