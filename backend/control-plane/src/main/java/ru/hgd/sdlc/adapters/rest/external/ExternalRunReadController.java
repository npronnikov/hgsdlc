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
public class ExternalRunReadController {
    private final ExternalApiAccess access;
    private final ExternalRunQueryService queries;

    public ExternalRunReadController(ExternalApiAccess access, ExternalRunQueryService queries) {
        this.access = access;
        this.queries = queries;
    }

    @GetMapping("/projects/{projectId}/runs")
    public ExternalPage<ExternalRunQueryService.Summary> list(
            @AuthenticationPrincipal ApiKeyPrincipal principal,
            @PathVariable UUID projectId,
            @RequestParam(required = false) String status,
            @RequestParam(name = "created_by", required = false) String createdBy,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String cursor) {
        return queries.list(access.actor(principal), projectId, status, createdBy, search, limit, cursor);
    }

    @GetMapping("/runs/{runId}")
    public Object read(@AuthenticationPrincipal ApiKeyPrincipal principal,
            @PathVariable UUID runId,
            @RequestParam(name = "attempts_cursor", required = false) String attemptsCursor,
            @RequestParam(name = "artifacts_cursor", required = false) String artifactsCursor) {
        return queries.read(access.actor(principal), runId, attemptsCursor, artifactsCursor);
    }

    @GetMapping("/runs/{runId}/events")
    public ExternalPage<ExternalRunQueryService.RunEvent> events(@AuthenticationPrincipal ApiKeyPrincipal principal,
            @PathVariable UUID runId, @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String cursor) {
        return queries.events(access.actor(principal), runId, limit, cursor);
    }
}
