package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.execution.port.in.RunOwnerDataQueryUseCase;
import ru.hgd.sdlc.application.execution.result.ArtifactContentResult;
import ru.hgd.sdlc.application.execution.result.NodeLogResult;
import ru.hgd.sdlc.application.execution.result.NodeLogSource;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

@RestController
@RequestMapping("/api")
public class RunOwnerDataController {
    private final RunOwnerDataQueryUseCase queries;

    public RunOwnerDataController(RunOwnerDataQueryUseCase queries) {
        this.queries = queries;
    }

    @GetMapping("/runs/{runId}/artifacts/{artifactVersionId}/content")
    public ArtifactContentResponse getArtifactContent(
            @PathVariable UUID runId,
            @PathVariable UUID artifactVersionId,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user
    ) {
        ArtifactContentResult result = queries.findArtifactContent(runId, artifactVersionId, user, authorization);
        var artifact = result.artifact();
        return new ArtifactContentResponse(artifact.getId(), artifact.getRunId(), artifact.getArtifactKey(),
                artifact.getPath(), result.content());
    }

    @GetMapping("/runs/{runId}/nodes/{nodeExecutionId}/log")
    public NodeLogResponse getNodeLog(
            @PathVariable UUID runId,
            @PathVariable UUID nodeExecutionId,
            @AuthenticationPrincipal User user,
            @RequestParam(defaultValue = "0") long offset,
            @RequestParam(name = "source", defaultValue = "stdout") String source,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization
    ) {
        NodeLogSource logSource = "stderr".equalsIgnoreCase(source) ? NodeLogSource.STDERR : NodeLogSource.STDOUT;
        NodeLogResult result = queries.findNodeLog(runId, nodeExecutionId, offset, logSource, user, authorization);
        return new NodeLogResponse(result.content(), result.offset(), result.running());
    }

    public record ArtifactContentResponse(
            @JsonProperty("artifact_version_id") UUID artifactVersionId,
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("artifact_key") String artifactKey,
            @JsonProperty("path") String path,
            @JsonProperty("content") String content
    ) {}

    public record NodeLogResponse(
            @JsonProperty("content") String content,
            @JsonProperty("offset") long offset,
            @JsonProperty("running") boolean running
    ) {}
}
