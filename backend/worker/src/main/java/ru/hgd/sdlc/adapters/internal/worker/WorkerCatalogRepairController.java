package ru.hgd.sdlc.adapters.internal.worker;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.settings.CatalogRepairResult;
import ru.hgd.sdlc.application.settings.CatalogService;
import ru.hgd.sdlc.domain.auth.User;

@RestController
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
public class WorkerCatalogRepairController {
    private final AuthorizationService authorization;
    private final CatalogService catalog;

    WorkerCatalogRepairController(AuthorizationService authorization, CatalogService catalog) {
        this.authorization = authorization;
        this.catalog = catalog;
    }

    @PostMapping(value = WorkerCatalogRepairRequest.PATH, consumes = MediaType.APPLICATION_JSON_VALUE)
    CatalogRepairResult repair(@RequestBody WorkerCatalogRepairRequest request, @AuthenticationPrincipal User actor) {
        authorization.requireSettingsEdit(actor);
        return catalog.repairCatalogOnOwner(actor.getUsername(), request.mode(), request.identity());
    }
}
