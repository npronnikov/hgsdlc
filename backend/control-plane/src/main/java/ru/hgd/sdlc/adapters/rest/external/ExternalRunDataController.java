package ru.hgd.sdlc.adapters.rest.external;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.UUID;
import java.io.IOException;
import jakarta.servlet.http.HttpServletResponse;
import ru.hgd.sdlc.adapters.rest.runtime.ArtifactDownloadResponse;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.execution.port.in.RunOwnerDataQueryUseCase;
import ru.hgd.sdlc.application.execution.port.in.RuntimeReadViews;
import ru.hgd.sdlc.application.execution.result.NodeLogSource;
import ru.hgd.sdlc.domain.auth.ApiKeyPrincipal;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

@RestController
public class ExternalRunDataController {
    private final ExternalApiAccess access;
    private final RunOwnerDataQueryUseCase queries;
    private final RuntimeReadViews runtime;

    public ExternalRunDataController(ExternalApiAccess access, RunOwnerDataQueryUseCase queries, RuntimeReadViews runtime) {
        this.access = access;
        this.queries = queries;
        this.runtime = runtime;
    }

    @GetMapping("/api/external/v1/gates/{gateId}/artifacts/{artifactVersionId}/download")
    public void download(@AuthenticationPrincipal ApiKeyPrincipal principal, @PathVariable UUID gateId,
                         @PathVariable UUID artifactVersionId, @RequestParam("expected_gate_version") long expectedGateVersion,
                         HttpServletResponse response) throws IOException {
        var actor = access.actor(principal);
        var user = actor.requireUser();
        var runId = queries.requireDownloadRun(gateId, user);
        access.requireRun(actor, runId);
        var file = queries.openArtifactDownload(runId, gateId, artifactVersionId, expectedGateVersion, user, null);
        ArtifactDownloadResponse.write(artifactVersionId, file, response);
    }

    public record Log(String content, @JsonProperty("next_offset") long nextOffset, boolean running) {}

    @GetMapping("/api/external/v1/runs/{runId}/nodes/{nodeExecutionId}/log")
    public Log readLog(@AuthenticationPrincipal ApiKeyPrincipal principal, @PathVariable UUID runId,
                       @PathVariable UUID nodeExecutionId, @RequestParam String source,
                       @RequestParam(defaultValue = "0") long offset) {
        var actor = access.actor(principal);
        access.requireRun(actor, runId);
        if (offset < 0) {
            throw new ValidationException("offset must be non-negative");
        }
        var channel = switch (source) {
            case "stdout" -> NodeLogSource.STDOUT;
            case "stderr" -> NodeLogSource.STDERR;
            default -> throw new ValidationException("source must be stdout or stderr");
        };
        if (runtime.findNodeViews(runId).stream().noneMatch(node ->
                runId.equals(node.runId()) && nodeExecutionId.equals(node.id()))) {
            throw new NotFoundException("Node execution not found");
        }
        var result = queries.findNodeLog(runId, nodeExecutionId, offset, channel, actor.requireUser(), null);
        return new Log(result.content(), result.offset(), result.running());
    }
}
