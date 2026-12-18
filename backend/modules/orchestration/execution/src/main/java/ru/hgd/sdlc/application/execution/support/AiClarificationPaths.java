package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.catalog.workflow.StepSummaryFile;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

@Component
public class AiClarificationPaths {
    private static final long MAX_SUMMARY_BYTES = 1536 * 1024;
    private static final long MAX_CLARIFICATION_SUMMARY_BYTES = 3 * 1024 * 1024;

    private final RunWorkspacePaths runWorkspacePaths;
    private final WorkspacePort workspacePort;
    private final ObjectMapper objectMapper;

    public AiClarificationPaths(RunWorkspacePaths runWorkspacePaths, WorkspacePort workspacePort, ObjectMapper objectMapper) {
        this.runWorkspacePaths = runWorkspacePaths;
        this.workspacePort = workspacePort;
        this.objectMapper = objectMapper;
    }

    public long logSize(Path path) {
        try {
            return workspacePort.exists(path) ? workspacePort.size(path) : 0;
        } catch (IOException ex) {
            return 0;
        }
    }

    public void prepareTurn(RunEntity run, NodeExecutionEntity execution) {
        Path root = runWorkspacePaths.resolveRunWorkspaceRoot(run);
        Path attempt = attemptRoot(run, execution);
        try {
            verifyDirectories(root, attempt);
            workspacePort.deleteIfExists(attempt.resolve(StepSummaryFile.NAME));
        } catch (IOException ex) {
            throw new ValidationException("Cannot reset AI step summary: " + ex.getMessage());
        }
    }

    public JsonNode readSummaryIfPresent(RunEntity run, NodeExecutionEntity execution) {
        Path root = runWorkspacePaths.resolveRunWorkspaceRoot(run);
        Path attempt = attemptRoot(run, execution);
        Path file = attempt.resolve(StepSummaryFile.NAME);
        try {
            verifyDirectories(root, attempt);
            if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
                return null;
            }
            WorkspacePort.SecureReadResult content = workspacePort.readFileSecurely(root, file, MAX_CLARIFICATION_SUMMARY_BYTES);
            if (content.size() > MAX_CLARIFICATION_SUMMARY_BYTES) {
                throw new ValidationException("AI step summary exceeds the 3 MiB file limit");
            }
            JsonNode summary = objectMapper.reader()
                    .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(content.content());
            if (summary == null || !summary.isObject()) {
                throw new ValidationException("AI step summary must be a JSON object");
            }
            boolean hasClarificationForm = "needs_input".equals(summary.path("status").textValue())
                    && summary.path("clarification").path("form").isObject();
            if (content.size() > MAX_SUMMARY_BYTES && !hasClarificationForm) {
                throw new ValidationException("AI step summary exceeds the 1.5 MiB limit for ordinary summaries");
            }
            return summary;
        } catch (IOException ex) {
            throw new ValidationException("Cannot read AI step summary");
        }
    }

    private Path attemptRoot(RunEntity run, NodeExecutionEntity execution) {
        Path nodePath = Path.of(execution.getNodeId());
        if (nodePath.isAbsolute() || nodePath.startsWith("..") || !nodePath.equals(nodePath.normalize())) {
            throw new ValidationException("Invalid node path for the AI step summary");
        }
        return runWorkspacePaths.nodeExecutionRoot(run, execution);
    }

    private void verifyDirectories(Path root, Path target) throws IOException {
        if (!target.startsWith(root) || Files.isSymbolicLink(root)) {
            throw new IOException("Invalid workspace directory");
        }
        Path current = root;
        for (Path segment : root.relativize(target)) {
            current = current.resolve(segment);
            if (Files.exists(current, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Workspace path contains a non-directory or symlink");
            }
        }
    }
}
