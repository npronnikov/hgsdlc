package ru.hgd.sdlc.adapters.rest.external;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import ru.hgd.sdlc.application.execution.result.GateDiffResult;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import ru.hgd.sdlc.adapters.http.ApiError;
import ru.hgd.sdlc.adapters.rest.runtime.RunOwnerDataController;
import ru.hgd.sdlc.application.execution.port.in.RunOwnerDataQueryUseCase;
import ru.hgd.sdlc.application.execution.result.GitChangeEntry;
import ru.hgd.sdlc.application.execution.result.RunScopeChangeEntry;
import ru.hgd.sdlc.application.execution.result.RuntimeViews;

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

    private final RunOwnerDataQueryUseCase owner;
    private final ObjectMapper mapper;

    public ExternalGateReadController(ExternalApiAccess access, ExternalGateQueryService queries,
                                      RunOwnerDataQueryUseCase owner, ObjectMapper mapper) {
        this.owner = owner;
        this.mapper = mapper;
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

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Changes(UUID gateId, UUID runId, long gateVersion, String reviewHeadSha, String reviewBaseHeadSha,
                          List<Repository> repositories, List<RunFile> runScopeChanges, String nextCursor) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Repository(String alias, String reviewHeadSha, String reviewBaseHeadSha, boolean workingTree,
                             List<Change> changes) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Change(String path, String filePath, String status, boolean binary, int added, int removed) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record RunFile(String path, String status, long sizeBytes, String checksum) {}

    private record Row(String path, GitChangeEntry git, RunScopeChangeEntry run) {}

    @GetMapping("/gates/{gateId}/changes")
    public Changes changes(@AuthenticationPrincipal ApiKeyPrincipal principal, @PathVariable UUID gateId,
                           @RequestParam(defaultValue = "25") int limit,
                           @RequestParam(required = false) String cursor) {
        var actor = access.actor(principal);
        var gate = queries.requireCodeView(actor, gateId);
        var result = owner.findGateChanges(gateId, actor.requireUser(), null);
        ensureCurrent(actor, gate);
        var rows = new ArrayList<Row>();
        for (var entry : result.gitChanges()) {
            rows.add(new Row(entry.workspacePath(), entry, null));
        }
        for (var entry : result.runScopeChanges()) {
            rows.add(new Row(GateDiffResult.runScopePath(entry.path()), null, entry));
        }
        rows.sort(Comparator.comparing(Row::path));
        var page = ExternalPage.of(mapper, actor, "changes/" + gateId,
                Long.toString(gate.resourceVersion()), limit, cursor, rows, Row::path);
        var repositories = new ArrayList<Repository>();
        for (var repository : result.repositories()) {
            var changes = page.items().stream().map(Row::git)
                    .filter(item -> item != null && repository.alias().equals(item.repoAlias()))
                    .map(item -> new Change(item.workspacePath(), item.path(), item.status(), item.binary(),
                            item.added(), item.removed()))
                    .toList();
            if (!changes.isEmpty()) {
                repositories.add(new Repository(repository.alias(), repository.reviewHeadSha(),
                        repository.reviewBaseHeadSha(), repository.workingTree(), changes));
            }
        }
        var runScope = page.items().stream().filter(row -> row.run() != null)
                .map(row -> new RunFile(row.path(), row.run().status(), row.run().sizeBytes(), row.run().checksum()))
                .toList();
        var primary = result.repositories().isEmpty() ? null : result.repositories().getFirst();
        return new Changes(gateId, gate.runId(), gate.resourceVersion(),
                result.reviewHeadSha() != null || primary == null ? result.reviewHeadSha() : primary.reviewHeadSha(),
                result.reviewBaseHeadSha() != null || primary == null ? result.reviewBaseHeadSha() : primary.reviewBaseHeadSha(),
                repositories, runScope, page.nextCursor());
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Diff(UUID gateId, UUID runId, long gateVersion, String path, String repositoryAlias, String filePath,
                       String baseSha, String headSha, String patch, boolean binary, boolean deleted, boolean truncated,
                       boolean workingTree, String contentSha256, String baseContentSha256,
                       RunOwnerDataController.ArtifactContextResponse artifactContext) {}

    @GetMapping("/gates/{gateId}/diff")
    public Diff diff(@AuthenticationPrincipal ApiKeyPrincipal principal, @PathVariable UUID gateId,
                     @RequestParam String path, @RequestParam("review_head_sha") String reviewHeadSha,
                     @RequestParam(name = "expected_gate_version", required = false) Long expectedVersion) {
        var actor = access.actor(principal);
        var gate = queries.requireCodeView(actor, gateId);
        var result = owner.findReviewDiff(gateId, path, reviewHeadSha, expectedVersion, actor.requireUser());
        ensureCurrent(actor, gate);
        var patch = result.boundedPatch(result.binary());
        var ui = RunOwnerDataController.toGateDiffResponse(result);
        return new Diff(gateId, gate.runId(), gate.resourceVersion(), path, ui.repositoryAlias(), ui.filePath(),
                ui.baseSha(), ui.headSha(), patch.text(), ui.binary(), ui.deleted(), patch.truncated(), ui.workingTree(),
                result.contentSha256(), result.baseContentSha256(), ui.artifactContext());
    }

    private void ensureCurrent(ExternalActor actor, RuntimeViews.GateView original) {
        var current = queries.requireCodeView(actor, original.id());
        if (current.resourceVersion() != original.resourceVersion() || !original.runId().equals(current.runId())) {
            throw new GateDiffResult.ReviewHeadChanged();
        }
    }

    @ExceptionHandler(GateDiffResult.ReviewHeadChanged.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public ApiError reviewChanged() {
        return ApiError.of("REVIEW_HEAD_CHANGED", "Refresh gate changes before requesting this diff");
    }
}
