package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.adapters.rest.runtime.RunWorkspaceReadController.GitChangeResponse;
import ru.hgd.sdlc.adapters.rest.runtime.RunWorkspaceReadController.RepositoryChangesResponse;
import ru.hgd.sdlc.application.execution.port.in.RunOwnerDataQueryUseCase;
import ru.hgd.sdlc.application.execution.result.ArtifactContentResult;
import ru.hgd.sdlc.application.execution.result.GateChangesResult;
import ru.hgd.sdlc.application.execution.result.GateDiffResult;
import ru.hgd.sdlc.application.execution.result.GitChangeEntry;
import ru.hgd.sdlc.application.execution.result.NodeLogResult;
import ru.hgd.sdlc.application.execution.result.NodeLogSource;
import ru.hgd.sdlc.application.execution.result.RunPrStateView;
import ru.hgd.sdlc.domain.auth.User;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api")
public class RunOwnerDataController {
    private final RunOwnerDataQueryUseCase queries;

    public RunOwnerDataController(RunOwnerDataQueryUseCase queries) {
        this.queries = queries;
    }

    @GetMapping("/gates/{gateId}/artifacts/{artifactVersionId}/download")
    public void download(@PathVariable UUID gateId, @PathVariable UUID artifactVersionId,
                         @RequestParam("expected_gate_version") long expectedGateVersion,
                         @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                         @AuthenticationPrincipal User user, HttpServletResponse response) throws IOException {
        var runId = queries.requireDownloadRun(gateId, user);
        var file = queries.openArtifactDownload(runId, gateId, artifactVersionId, expectedGateVersion, user, authorization);
        ArtifactDownloadResponse.write(artifactVersionId, file, response);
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
        return new ArtifactContentResponse(artifact.id(), artifact.runId(), artifact.artifactKey(),
                artifact.path(), result.content());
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

    @GetMapping(value = "/runs/{runId}/nodes/{nodeExecutionId}/log", params = "stream=true",
            produces = "application/x-ndjson")
    public void streamNodeLog(
            @PathVariable UUID runId,
            @PathVariable UUID nodeExecutionId,
            @AuthenticationPrincipal User user,
            @RequestParam(defaultValue = "0") long offset,
            @RequestParam(name = "source", defaultValue = "stdout") String source,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            HttpServletResponse response
    ) throws IOException {
        NodeLogSource logSource = "stderr".equalsIgnoreCase(source) ? NodeLogSource.STDERR : NodeLogSource.STDOUT;
        if (!queries.tryStreamNodeLog(runId, nodeExecutionId, offset, logSource, user, authorization, new NodeLogHttpOutput(response))) {
            response.setStatus(HttpServletResponse.SC_NOT_IMPLEMENTED);
        }
    }

    /** Последнее наблюдаемое состояние PR-группы для вкладки «Публикация». */
    @GetMapping("/runs/{runId}/pr-states")
    public List<PrStateResponse> listPrStates(@PathVariable UUID runId, @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        return queries.findRunPrStates(runId, user, authorization).stream()
                .map(PrStateResponse::from)
                .toList();
    }

    @GetMapping("/gates/{gateId}/changes")
    public GateChangesResponse gateChanges(
            @PathVariable UUID gateId,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user
    ) {
        GateChangesResult result = queries.findGateChanges(gateId, user, authorization);
        return toGateChangesResponse(result);
    }

    @GetMapping("/gates/{gateId}/diff")
    public GateDiffResponse gateDiff(
            @PathVariable UUID gateId,
            @RequestParam("path") String path,
            @RequestParam(name = "review_head_sha", required = false) String reviewHeadSha,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user
    ) {
        GateDiffResult result = queries.findGateDiff(gateId, path, reviewHeadSha, user, authorization);
        return toGateDiffResponse(result);
    }

    public static GateChangesResponse toGateChangesResponse(GateChangesResult result) {
        return new GateChangesResponse(
                result.gateId(),
                result.runId(),
                result.gateKind(),
                result.gateStatus(),
                result.statusLabel(),
                result.gitChanges().stream()
                        .map(RunOwnerDataController::toGitChangeResponse)
                        .toList(),
                result.repositories().stream()
                        .map(repository -> new RepositoryChangesResponse(
                                repository.alias(),
                                repository.changes().stream().map(RunOwnerDataController::toGitChangeResponse).toList(),
                                repository.filesChanged(),
                                repository.addedLines(),
                                repository.removedLines()
                        ))
                        .toList(),
                result.runScopeChanges().stream()
                        .map((item) -> new RunScopeChangeResponse(
                                item.path(),
                                item.status(),
                                item.sizeBytes(),
                                item.checksum()
                        ))
                        .toList(),
                new GitSummaryResponse(
                        result.filesChanged(),
                        result.addedLines(),
                        result.removedLines(),
                        result.statusLabel()
                ),
                result.focusFilePath(),
                result.reviewBaseHeadSha(),
                result.reviewHeadSha()
        );
    }

    private static GitChangeResponse toGitChangeResponse(GitChangeEntry item) {
        return new GitChangeResponse(
                item.repoAlias(),
                item.path(),
                item.workspacePath(),
                item.status(),
                item.added(),
                item.removed(),
                item.binary(),
                item.produced()
        );
    }

    public static GateDiffResponse toGateDiffResponse(GateDiffResult result) {
        return new GateDiffResponse(
                result.gateId(),
                result.runId(),
                result.path(),
                result.patch(),
                result.originalContent(),
                result.modifiedContent(),
                result.binary(),
                result.tooLarge(),
                result.deleted(),
                result.repositoryAlias(),
                result.filePath(),
                result.baseSha(),
                result.headSha(),
                result.workingTree(), result.artifactContext() == null ? null : new ArtifactContextResponse(
                        result.artifactContext().workspacePath(), result.artifactContext().contentSha256(),
                        result.artifactContext().producerNodeId(), result.artifactContext().producerNodeExecutionId(),
                        result.artifactContext().producerAttemptNo())
        );
    }

    public record PrStateResponse(
            @JsonProperty("alias") String alias,
            @JsonProperty("pr_url") String prUrl,
            @JsonProperty("pr_number") Integer prNumber,
            @JsonProperty("merged") Boolean merged,
            @JsonProperty("closed") Boolean closed,
            @JsonProperty("merge_commit_sha") String mergeCommitSha,
            @JsonProperty("unavailable") boolean unavailable
    ) {
        static PrStateResponse from(RunPrStateView view) {
            return new PrStateResponse(
                    view.alias(),
                    view.prUrl(),
                    view.prNumber(),
                    view.merged(),
                    view.closed(),
                    view.mergeCommitSha(),
                    view.unavailable()
            );
        }
    }

    public record GitSummaryResponse(
            @JsonProperty("files_changed") int filesChanged,
            @JsonProperty("added_lines") int addedLines,
            @JsonProperty("removed_lines") int removedLines,
            @JsonProperty("status_label") String statusLabel
    ) {}

    public record RunScopeChangeResponse(
            @JsonProperty("path") String path,
            @JsonProperty("status") String status,
            @JsonProperty("size_bytes") long sizeBytes,
            @JsonProperty("checksum") String checksum
    ) {}

    public record GateChangesResponse(
            @JsonProperty("gate_id") UUID gateId,
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("gate_kind") String gateKind,
            @JsonProperty("gate_status") String gateStatus,
            @JsonProperty("status_label") String statusLabel,
            @JsonProperty("git_changes") List<GitChangeResponse> gitChanges,
            @JsonProperty("repositories") List<RepositoryChangesResponse> repositories,
            @JsonProperty("run_scope_changes") List<RunScopeChangeResponse> runScopeChanges,
            @JsonProperty("git_summary") GitSummaryResponse gitSummary,
            @JsonProperty("focus_file_path") String focusFilePath,
            @JsonProperty("review_base_head_sha") String reviewBaseHeadSha,
            @JsonProperty("review_head_sha") String reviewHeadSha
    ) {}

    public record ArtifactContextResponse(@JsonProperty("workspace_path") String workspacePath,
            @JsonProperty("content_sha256") String contentSha256,
            @JsonProperty("producer_node_id") String producerNodeId,
            @JsonProperty("producer_node_execution_id") UUID producerNodeExecutionId,
            @JsonProperty("producer_attempt_no") Integer producerAttemptNo) {}

    public record GateDiffResponse(
            @JsonProperty("gate_id") UUID gateId,
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("path") String path,
            @JsonProperty("patch") String patch,
            @JsonProperty("original_content") String originalContent,
            @JsonProperty("modified_content") String modifiedContent,
            @JsonProperty("is_binary") boolean binary,
            @JsonProperty("too_large") boolean tooLarge,
            @JsonProperty("is_deleted") boolean deleted,
            @JsonProperty("repository_alias") String repositoryAlias,
            @JsonProperty("file_path") String filePath,
            @JsonProperty("base_sha") String baseSha,
            @JsonProperty("head_sha") String headSha,
            @JsonProperty("is_working_tree") boolean workingTree,
            @JsonProperty("artifact_context") ArtifactContextResponse artifactContext
    ) {}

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
