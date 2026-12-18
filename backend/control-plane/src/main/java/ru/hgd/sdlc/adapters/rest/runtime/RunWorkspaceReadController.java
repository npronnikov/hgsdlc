package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.execution.port.in.RunWorkspaceQueryUseCase;
import ru.hgd.sdlc.application.execution.result.RunCodeChangesResult;
import ru.hgd.sdlc.application.execution.result.RunCodeTreeResult;
import ru.hgd.sdlc.application.execution.result.RunFileContentResult;
import ru.hgd.sdlc.application.execution.result.RunFileDiffResult;
import ru.hgd.sdlc.application.execution.result.RunRawFileResult;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api")
public class RunWorkspaceReadController {
    private final RunWorkspaceQueryUseCase queries;

    public RunWorkspaceReadController(RunWorkspaceQueryUseCase queries) {
        this.queries = queries;
    }

    @GetMapping("/runs/{runId}/tree")
    public RunTreeResponse runCodeTree(
            @PathVariable UUID runId,
            @RequestParam(name = "path", required = false) String path,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user
    ) {
        RunCodeTreeResult result = queries.findRunCodeTree(runId, path, user, authorization);
        return new RunTreeResponse(
                result.workspaceReady(),
                result.path(),
                result.nodes().stream()
                        .map((node) -> new RunTreeNodeResponse(
                                node.name(), node.path(), node.kind(), node.expandable(),
                                node.sizeBytes(), node.binary(), node.changeStatus(), node.produced()
                        ))
                        .toList()
        );
    }

    @GetMapping("/runs/{runId}/changes")
    public RunChangesResponse runCodeChanges(
            @PathVariable UUID runId,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user
    ) {
        RunCodeChangesResult result = queries.findRunCodeChanges(runId, user, authorization);
        return new RunChangesResponse(
                result.runId(),
                result.diffBase(),
                result.workspaceReady(),
                result.changes().stream()
                        .map((c) -> new GitChangeResponse(
                                c.repoAlias(), c.path(), c.workspacePath(), c.status(), c.added(), c.removed(), c.binary(), c.produced()))
                        .toList(),
                result.repositories().stream()
                        .map(repository -> new RepositoryChangesResponse(
                                repository.alias(),
                                repository.changes().stream()
                                        .map((c) -> new GitChangeResponse(
                                                c.repoAlias(), c.path(), c.workspacePath(), c.status(),
                                                c.added(), c.removed(), c.binary(), c.produced()))
                                        .toList(),
                                repository.filesChanged(),
                                repository.addedLines(),
                                repository.removedLines()
                        ))
                        .toList(),
                result.filesChanged(),
                result.added(),
                result.removed(),
                result.truncated()
        );
    }

    @GetMapping("/runs/{runId}/diff")
    public RunFileDiffResponse runCodeDiff(
            @PathVariable UUID runId,
            @RequestParam("path") String path,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user
    ) {
        RunFileDiffResult result = queries.findRunFileDiff(runId, path, user, authorization);
        return new RunFileDiffResponse(
                result.runId(), result.path(), result.diffBase(), result.patch(),
                result.originalContent(), result.modifiedContent(), result.binary(), result.tooLarge()
        );
    }

    @GetMapping("/runs/{runId}/file")
    public RunFileContentResponse runCodeFile(
            @PathVariable UUID runId,
            @RequestParam("path") String path,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user
    ) {
        RunFileContentResult result = queries.findRunFileContent(runId, path, user, authorization);
        return new RunFileContentResponse(
                result.runId(), result.path(), result.content(), result.sizeBytes(),
                result.binary(), result.tooLarge(), result.language(), result.contentHash()
        );
    }

    @GetMapping("/runs/{runId}/file/raw")
    public ResponseEntity<byte[]> runCodeFileRaw(
            @PathVariable UUID runId,
            @RequestParam("path") String path,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user
    ) {
        RunRawFileResult result = queries.findRunRawFile(runId, path, user, authorization);
        if (result.tooLarge()) {
            throw new ValidationException("File is too large for raw preview: " + result.path());
        }
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(result.contentType()))
                .body(result.content());
    }

    public record GitChangeResponse(
            @JsonProperty("repo_alias") String repoAlias,
            @JsonProperty("path") String path,
            @JsonProperty("workspace_path") String workspacePath,
            @JsonProperty("status") String status,
            @JsonProperty("added") int added,
            @JsonProperty("removed") int removed,
            @JsonProperty("is_binary") boolean binary,
            @JsonProperty("produced") boolean produced
    ) {}

    public record RepositoryChangesResponse(
            @JsonProperty("alias") String alias,
            @JsonProperty("changes") List<GitChangeResponse> changes,
            @JsonProperty("files_changed") int filesChanged,
            @JsonProperty("added_lines") int addedLines,
            @JsonProperty("removed_lines") int removedLines
    ) {}

    public record RunTreeResponse(
            @JsonProperty("workspace_ready") boolean workspaceReady,
            @JsonProperty("path") String path,
            @JsonProperty("nodes") List<RunTreeNodeResponse> nodes
    ) {}

    public record RunTreeNodeResponse(
            @JsonProperty("name") String name,
            @JsonProperty("path") String path,
            @JsonProperty("kind") String kind,
            @JsonProperty("expandable") boolean expandable,
            @JsonProperty("size_bytes") Long sizeBytes,
            @JsonProperty("is_binary") Boolean binary,
            @JsonProperty("change_status") String changeStatus,
            @JsonProperty("produced") boolean produced
    ) {}

    public record RunChangesResponse(
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("diff_base") String diffBase,
            @JsonProperty("workspace_ready") boolean workspaceReady,
            @JsonProperty("changes") List<GitChangeResponse> changes,
            @JsonProperty("repositories") List<RepositoryChangesResponse> repositories,
            @JsonProperty("files_changed") int filesChanged,
            @JsonProperty("added") int added,
            @JsonProperty("removed") int removed,
            @JsonProperty("truncated") boolean truncated
    ) {}

    public record RunFileDiffResponse(
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("path") String path,
            @JsonProperty("diff_base") String diffBase,
            @JsonProperty("patch") String patch,
            @JsonProperty("original_content") String originalContent,
            @JsonProperty("modified_content") String modifiedContent,
            @JsonProperty("is_binary") boolean binary,
            @JsonProperty("too_large") boolean tooLarge
    ) {}

    public record RunFileContentResponse(
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("path") String path,
            @JsonProperty("content") String content,
            @JsonProperty("size_bytes") long sizeBytes,
            @JsonProperty("is_binary") boolean binary,
            @JsonProperty("too_large") boolean tooLarge,
            @JsonProperty("language") String language,
            @JsonProperty("hash") String hash
    ) {}
}
