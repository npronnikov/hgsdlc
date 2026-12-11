package ru.hgd.sdlc.adapters.internal.worker;

import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.publication.PublicationService;
import ru.hgd.sdlc.domain.auth.User;

@RestController
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
public class WorkerCatalogPublicationController {
    private final AuthorizationService authorization;
    private final PublicationService publication;

    WorkerCatalogPublicationController(AuthorizationService authorization, PublicationService publication) {
        this.authorization = authorization;
        this.publication = publication;
    }

    @PostMapping(value = WorkerCatalogPublicationRequest.PATH, consumes = MediaType.APPLICATION_JSON_VALUE)
    Object execute(@RequestBody @Valid WorkerCatalogPublicationRequest request, @AuthenticationPrincipal User actor) {
        authorization.requirePublicationAccess(actor);
        return publication.executeOnOwner(request.command(), request.identity(), actor);
    }
}
