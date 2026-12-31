package ru.hgd.sdlc.adapters.rest.external;

import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.domain.auth.ApiKeyPrincipal;

@RestController
@RequestMapping("/api/external/v1")
public class ExternalGateReadController {
    private final ExternalApiAccess access;
    private final ExternalGateQueryService queries;

    public ExternalGateReadController(ExternalApiAccess access, ExternalGateQueryService queries) {
        this.access = access;
        this.queries = queries;
    }

    @GetMapping("/gates/inbox")
    public ExternalPage<ExternalGateQueryService.Summary> inbox(@AuthenticationPrincipal ApiKeyPrincipal principal,
            @RequestParam(name = "project_id", required = false) UUID projectId,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String cursor) {
        return queries.inbox(access.actor(principal), projectId, limit, cursor);
    }

    @GetMapping("/gates/{gateId}")
    public ExternalGateQueryService.Card read(@AuthenticationPrincipal ApiKeyPrincipal principal,
                                             @PathVariable UUID gateId) {
        return queries.read(access.actor(principal), gateId);
    }
}
