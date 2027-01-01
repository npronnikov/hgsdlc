package ru.hgd.sdlc.adapters.rest.external;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.domain.auth.ApiKeyPrincipal;

@RestController
public class ExternalProjectController {
    private final ExternalApiAccess access;
    private final ExternalProjectQuery projects;

    public ExternalProjectController(ExternalApiAccess access, ExternalProjectQuery projects) {
        this.access = access;
        this.projects = projects;
    }

    @GetMapping("/api/external/v1/projects")
    public ExternalPage<ExternalProjectQuery.Item> list(@AuthenticationPrincipal ApiKeyPrincipal principal,
            @RequestParam(required = false) String search, @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String cursor,
            @RequestParam(name = "include_repo_urls", defaultValue = "false") boolean includeRepoUrls) {
        return projects.list(access.actor(principal), search, limit, cursor, includeRepoUrls);
    }
}
