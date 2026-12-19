package ru.hgd.sdlc.adapters.rest.project;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import ru.hgd.sdlc.adapters.rest.idempotency.Idempotent;
import ru.hgd.sdlc.adapters.rest.runtime.RunCreationController.RunCreateRequest;
import ru.hgd.sdlc.adapters.rest.runtime.RunCreationController.RunCreateResponse;
import ru.hgd.sdlc.adapters.rest.runtime.RunCreationFacade;
import ru.hgd.sdlc.application.project.service.ProjectLaunchProfileService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/projects/{projectId}/launch-profiles/{profileId}/runs")
public class ProductOwnerProfileRunController {
    private final ProjectLaunchProfileService launchProfiles;
    private final RunCreationFacade runCreationFacade;

    public ProductOwnerProfileRunController(ProjectLaunchProfileService launchProfiles, RunCreationFacade runCreationFacade) {
        this.launchProfiles = launchProfiles;
        this.runCreationFacade = runCreationFacade;
    }

    public record Request(@JsonProperty("feature_request") String featureRequest,
            @JsonProperty("expected_resource_version") Long expectedResourceVersion) {
    }

    @PostMapping
    @Idempotent(scope = "runs.product-owner-profile.create")
    @ResponseStatus(HttpStatus.CREATED)
    public RunCreateResponse create(@PathVariable UUID projectId, @PathVariable UUID profileId,
            @RequestBody Request request, @AuthenticationPrincipal User actor) {
        if (request == null || request.expectedResourceVersion() == null) {
            throw new ValidationException("expected_resource_version is required");
        }
        return runCreationFacade.createFromProfile(projectId, actor,
                currentActor -> launchProfiles.requireProductOwnerProfileAccess(projectId, profileId, currentActor),
                currentActor -> prepareRequest(projectId, profileId, request, currentActor));
    }

    private RunCreateRequest prepareRequest(UUID projectId, UUID profileId, Request request, User actor) {
        var profile = launchProfiles.prepareProductOwnerRun(projectId, profileId,
                request.expectedResourceVersion(), actor);
        return new RunCreateRequest(projectId, profile.flowCanonicalName(),
                request.featureRequest(), "isolated_attempt_sessions", profile.publishMode(),
                profile.gateMode(), null, Map.of(), List.of(), false,
                List.of(profile.repositoryAlias()), Map.of(), profile.flowRepositoryAlias(), Map.of(),
                null, false, List.of(), List.of(), profile.externalGateBindings());
    }
}
