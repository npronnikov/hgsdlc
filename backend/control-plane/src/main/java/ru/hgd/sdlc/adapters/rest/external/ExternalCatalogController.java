package ru.hgd.sdlc.adapters.rest.external;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.domain.auth.ApiKeyPrincipal;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.Map;

@RestController
@RequestMapping("/api/external/v1")
public class ExternalCatalogController {
    private final ExternalApiAccess access;
    private final ExternalCatalogQuery catalog;

    public ExternalCatalogController(ExternalApiAccess access, ExternalCatalogQuery catalog) {
        this.access = access;
        this.catalog = catalog;
    }

    @GetMapping("/flows")
    public ExternalPage<ExternalCatalogQuery.Flow> flows(@AuthenticationPrincipal ApiKeyPrincipal principal,
            @RequestParam(required = false) String search, @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String cursor, @RequestParam Map<String, String> parameters) {
        return catalog.flows(authorized(principal, parameters), search, limit, cursor);
    }

    @GetMapping("/skills")
    public ExternalPage<ExternalCatalogQuery.Component> skills(@AuthenticationPrincipal ApiKeyPrincipal principal,
            @RequestParam(required = false) String search, @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String cursor, @RequestParam Map<String, String> parameters) {
        return catalog.skills(authorized(principal, parameters), search, limit, cursor);
    }

    @GetMapping("/subagents")
    public ExternalPage<ExternalCatalogQuery.Component> subagents(@AuthenticationPrincipal ApiKeyPrincipal principal,
            @RequestParam(required = false) String search, @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String cursor, @RequestParam Map<String, String> parameters) {
        return catalog.subagents(authorized(principal, parameters), search, limit, cursor);
    }

    @GetMapping("/rules")
    public ExternalPage<ExternalCatalogQuery.Rule> rules(@AuthenticationPrincipal ApiKeyPrincipal principal,
            @RequestParam(required = false) String search, @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String cursor, @RequestParam Map<String, String> parameters) {
        return catalog.rules(authorized(principal, parameters), search, limit, cursor);
    }

    private ExternalActor authorized(ApiKeyPrincipal principal, Map<String, String> parameters) {
        var actor = access.actor(principal);
        catalog.requireCatalogAccess(actor);
        if (parameters.containsKey("project_id")) {
            throw new ValidationException("The catalog is global");
        }
        return actor;
    }
}
