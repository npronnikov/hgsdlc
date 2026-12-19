package ru.hgd.sdlc.adapters.rest.runtime;

import ru.hgd.sdlc.adapters.rest.idempotency.IdempotencyAspect;
import ru.hgd.sdlc.adapters.rest.runtime.RunCreationController.RunCreateRequest;
import ru.hgd.sdlc.adapters.rest.runtime.RunCreationController.RunCreateResponse;
import ru.hgd.sdlc.application.auth.port.in.UserIdentityQueries;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.authz.IdentityAuthorization;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.port.in.RunCreationViews;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

public class RunCreationFacade {
    private final RunCreationMapper mapper;
    private final RunCreationViews ownedCreation;
    private final AuthorizationService authorization;
    private final UserIdentityQueries users;

    public RunCreationFacade(RunCreationMapper mapper,
            RunCreationViews ownedCreation, AuthorizationService authorization, UserIdentityQueries users) {
        this.mapper = mapper;
        this.ownedCreation = ownedCreation;
        this.authorization = authorization;
        this.users = users;
    }

    public RunCreateResponse create(RunCreateRequest request, UUID projectId,
            RunLaunchSource launchSource, User actor) {
        if (request == null) {
            throw new ValidationException("Request body is required");
        }
        Consumer<User> requireAccess = currentActor -> {
            if (projectId == null) {
                throw new ValidationException("project_id is required");
            }
            if (launchSource == RunLaunchSource.PRODUCT_UI) {
                authorization.requireLaunchFromRunConsole(projectId, currentActor);
                authorization.requireLaunchFromProductUi(projectId, currentActor);
            } else {
                authorization.requireLaunchFromRunConsole(projectId, currentActor);
            }
        };
        return create(projectId, actor, requireAccess, () -> mapper.toCreateRunCommand(request, projectId, launchSource));
    }

    public RunCreateResponse createFromProfile(UUID projectId, User actor, Consumer<User> requireAccess,
            Function<User, RunCreateRequest> prepareRequest) {
        return create(projectId, actor, requireAccess,
                () -> mapper.toCreateRunCommand(prepareRequest.apply(currentActor(actor)),
                        projectId, RunLaunchSource.PRODUCT_UI));
    }

    private RunCreateResponse create(UUID projectId, User actor, Consumer<User> requireAccess,
            Supplier<CreateRunCommand> prepareCommand) {
        var receipt = IdempotencyAspect.delegatedRequest(RunCreateResponse.class);
        return ownedCreation.createWithViewReceipt(receipt, projectId, actor,
                () -> requireAccess.accept(currentActor(actor)),
                prepareCommand, mapper::toRunCreateResponse);
    }

    private User currentActor(User actor) {
        User current = actor == null || actor.getId() == null ? null : users.findById(actor.getId()).orElse(null);
        IdentityAuthorization.requireAuthenticated(current, "Authentication is required to launch runs");
        return current;
    }
}
