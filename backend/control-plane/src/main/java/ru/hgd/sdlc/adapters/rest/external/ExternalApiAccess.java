package ru.hgd.sdlc.adapters.rest.external;

import java.util.UUID;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.auth.port.in.UserIdentityQueries;
import ru.hgd.sdlc.application.authz.port.in.RunAccess;
import ru.hgd.sdlc.application.execution.port.in.RuntimeReadViews;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.GateView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.application.project.port.in.ProjectAccess;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import ru.hgd.sdlc.domain.auth.ApiKeyPrincipal;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

public class ExternalApiAccess {
    private final UserIdentityQueries users;
    private final ProjectAccess projects;
    private final RunAccess runs;
    private final RuntimeReadViews runtime;

    public ExternalApiAccess(UserIdentityQueries users, ProjectAccess projects, RunAccess runs, RuntimeReadViews runtime) {
        this.users = users;
        this.projects = projects;
        this.runs = runs;
        this.runtime = runtime;
    }

    public ExternalActor actor(ApiKeyPrincipal principal) {
        User user = null;
        if (principal.keyType() == ApiKeyActor.Type.USER) {
            user = users.findById(principal.actorUserId()).filter(User::isEnabled)
                    .orElseThrow(() -> new BadCredentialsException("Inactive API key"));
        } else if (principal.keyType() != ApiKeyActor.Type.SYSTEM) {
            throw new BadCredentialsException("Inactive API key");
        }
        var key = principal.apiKey();
        return new ExternalActor(key.getId(), key.getName(), principal.keyType(),
                java.util.Set.copyOf(principal.allowedProjectIds()), principal.createdBy(), user);
    }

    public void requireLaunch(ExternalActor actor, UUID projectId) {
        if (!actor.includes(projectId)) {
            throw new ForbiddenException("This API key is not authorized for project: " + projectId);
        }
        if (!actor.system()) {
            try {
                projects.requireLaunchFromRunConsole(projectId, actor.requireUser());
            } catch (NotFoundException hidden) {
                throw new ForbiddenException("This API key is not authorized for project: " + projectId);
            }
        }
    }

    public void requireProject(ExternalActor actor, UUID projectId) {
        var user = actor.requireUser();
        if (!actor.includes(projectId)) {
            throw new NotFoundException("Project not found");
        }
        projects.requireProjectView(projectId, user);
    }

    public RunView requireRun(ExternalActor actor, UUID runId) {
        RunView run = actor.system() ? runtime.findRunView(runId) : runs.requireRunViewSnapshot(runId, actor.requireUser());
        if (run == null || !actor.includes(run.projectId())) {
            throw new NotFoundException("Run not found");
        }
        return run;
    }

    // Keep the access snapshot out of the command's persistence context. The stop service
    // must read the latest status under the Run lock, even if a worker just finished.
    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public void requireRunOperate(ExternalActor actor, UUID runId) {
        requireRun(actor, runId);
        runs.requireRunOperateSnapshot(runId, actor.requireUser());
    }

    public GateView requireGate(ExternalActor actor, UUID gateId) {
        GateView gate = runs.requireGateRespondSnapshot(gateId, actor.requireUser());
        requireRun(actor, gate.runId());
        return gate;
    }
}
