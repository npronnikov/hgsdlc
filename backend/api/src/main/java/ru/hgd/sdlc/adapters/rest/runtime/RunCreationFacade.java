package ru.hgd.sdlc.adapters.rest.runtime;

import ru.hgd.sdlc.adapters.rest.idempotency.IdempotencyAspect;
import ru.hgd.sdlc.adapters.rest.runtime.RunCreationController.RunCreateRequest;
import ru.hgd.sdlc.adapters.rest.runtime.RunCreationController.RunCreateResponse;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.port.in.RunCreationUseCase;
import ru.hgd.sdlc.application.execution.port.in.RunCreator;
import ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

public class RunCreationFacade {
    private final Optional<RunCreator> legacyCreator;
    private final RunCreationMapper mapper;
    private final RunWakeUseCase runWorkers;
    private final RunCreationUseCase ownedCreation;
    private final AuthorizationService authorization;

    public RunCreationFacade(Optional<RunCreator> legacyCreator, RunCreationMapper mapper, RunWakeUseCase runWorkers,
            RunCreationUseCase ownedCreation, AuthorizationService authorization) {
        this.legacyCreator = legacyCreator;
        this.mapper = mapper;
        this.runWorkers = runWorkers;
        this.ownedCreation = ownedCreation;
        this.authorization = authorization;
    }

    public RunCreateResponse create(RunCreateRequest request, UUID projectId,
            RunLaunchSource launchSource, User actor) {
        if (request == null) {
            throw new ValidationException("Request body is required");
        }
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
        return create(projectId, actor, requireAccess, () -> mapper.toCreateRunCommand(request, projectId, launchSource));
    }

    public RunCreateResponse createFromProfile(UUID projectId, User actor, Runnable requireAccess,
            Supplier<RunCreateRequest> prepareRequest) {
        return create(projectId, actor, requireAccess,
                () -> mapper.toCreateRunCommand(prepareRequest.get(), projectId, RunLaunchSource.PRODUCT_UI));
    }

    private RunCreateResponse create(UUID projectId, User actor, Runnable requireAccess,
            Supplier<CreateRunCommand> prepareCommand) {
        var receipt = IdempotencyAspect.delegatedRequest(RunCreateResponse.class);
        if (receipt != null) {
            return ownedCreation.createWithReceipt(receipt, projectId, actor, requireAccess,
                    prepareCommand, mapper::toRunCreateResponse);
        }
        var creator = legacyCreator.orElseThrow(() -> new IllegalStateException("Local Run creation is not configured"));
        RunEntity run = creator.createRun(prepareCommand.get(), actor);
        RunCreateResponse created = mapper.toRunCreateResponse(run);
        runWorkers.wakeAfterCommit(run.getId());
        return created;
    }
}
