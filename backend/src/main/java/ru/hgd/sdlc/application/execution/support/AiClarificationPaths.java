package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.regex.Pattern;

@Component
public class AiClarificationPaths {
    public static final String DIRECTORY = "clarification";
    public static final String FORM_PATH = DIRECTORY + "/questions.form.json";

    private static final Pattern SERVICE_PATH = Pattern.compile(
            "^nodes/[^/]+/attempt-[0-9]+/" + DIRECTORY + "(?:/.*)?$", Pattern.DOTALL);
    private static final long MAX_JSON_BYTES = 1024 * 1024;

    private final RunWorkspacePaths runWorkspacePaths;
    private final WorkspacePort workspacePort;
    private final ObjectMapper objectMapper;

    public AiClarificationPaths(RunWorkspacePaths runWorkspacePaths, WorkspacePort workspacePort, ObjectMapper objectMapper) {
        this.runWorkspacePaths = runWorkspacePaths;
        this.workspacePort = workspacePort;
        this.objectMapper = objectMapper;
    }

    public static boolean isServicePath(String runScopeRelativePath) {
        return SERVICE_PATH.matcher(runScopeRelativePath.replace('\\', '/')).matches();
    }

    public static boolean isServicePath(Path runScopeRoot, Path path) {
        Path normalized = path.toAbsolutePath().normalize();
        return normalized.startsWith(runScopeRoot) && isServicePath(runScopeRoot.relativize(normalized).toString());
    }

    public static boolean resolvesToServicePath(Path runScopeRoot, Path path) {
        if (isServicePath(runScopeRoot, path)) {
            return true;
        }
        try {
            return isServicePath(runScopeRoot.toRealPath(), path.toRealPath());
        } catch (IOException ex) {
            return false;
        }
    }

    public static boolean isAttemptServicePath(String relativePath) {
        String normalized = Path.of(relativePath).normalize().toString().replace('\\', '/');
        return normalized.equals(DIRECTORY) || normalized.startsWith(DIRECTORY + "/");
    }

    public long logSize(Path path) {
        try {
            return workspacePort.exists(path) ? workspacePort.size(path) : 0;
        } catch (IOException ex) {
            return 0;
        }
    }

    public boolean workspaceAvailable(RunEntity run, NodeExecutionEntity execution) {
        if (run.getClearedAt() != null) {
            return false;
        }
        Path root = runWorkspacePaths.resolveRunWorkspaceRoot(run);
        try {
            Path dir = attemptRoot(run, execution).resolve(DIRECTORY);
            verifyDirectories(root, dir);
            return Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException | ValidationException ex) {
            return false;
        }
    }

    public void prepareTurn(RunEntity run, NodeExecutionEntity execution) {
        Path root = runWorkspacePaths.resolveRunWorkspaceRoot(run);
        Path attempt = attemptRoot(run, execution);
        Path directory = attempt.resolve(DIRECTORY);
        try {
            verifyDirectories(root, directory);
            workspacePort.createDirectories(directory);
            verifyDirectories(root, directory);
            workspacePort.deleteIfExists(attempt.resolve(FORM_PATH));
            workspacePort.deleteIfExists(attempt.resolve("step-summary.json"));
        } catch (IOException ex) {
            throw new ValidationException("AI clarification working paths are unavailable: " + ex.getMessage());
        }
    }

    public JsonNode readForm(RunEntity run, NodeExecutionEntity execution) {
        JsonNode form = readJson(run, execution, FORM_PATH);
        AiClarificationForm.validate(form);
        return form;
    }

    public JsonNode readSummaryIfPresent(RunEntity run, NodeExecutionEntity execution) {
        String summaryPath = "step-summary.json";
        if (!Files.exists(attemptRoot(run, execution).resolve(summaryPath),
                LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        JsonNode summary = readJson(run, execution, summaryPath);
        if (summary == null || !summary.isObject()) {
            throw new ValidationException("AI clarification step summary must be a JSON object");
        }
        return summary;
    }

    private JsonNode readJson(RunEntity run, NodeExecutionEntity execution, String relativePath) {
        Path root = runWorkspacePaths.resolveRunWorkspaceRoot(run);
        Path file = attemptRoot(run, execution).resolve(relativePath);
        try {
            WorkspacePort.SecureReadResult content = workspacePort.readFileSecurely(root, file, MAX_JSON_BYTES);
            if (content.size() > MAX_JSON_BYTES) {
                throw new ValidationException("AI clarification file is too large: " + relativePath);
            }
            return objectMapper.reader()
                    .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(content.content());
        } catch (IOException ex) {
            throw new ValidationException("Cannot read AI clarification file: " + relativePath);
        }
    }

    private Path attemptRoot(RunEntity run, NodeExecutionEntity execution) {
        String nodeId = execution.getNodeId();
        if (nodeId == null || nodeId.contains("/") || nodeId.contains("\\")
                || ".".equals(nodeId) || "..".equals(nodeId)) {
            throw new ValidationException("AI clarification requires a single path segment as the node ID");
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
