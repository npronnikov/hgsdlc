package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.application.execution.result.GateDiffResult;
import ru.hgd.sdlc.application.execution.result.RunArtifactContext;
import ru.hgd.sdlc.application.execution.command.CreateGateReviewCommentCommand.SelectionRange;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;

/** Bounded secure reader. Callers must authorize gate membership before invoking it. */
public final class RunArtifactSourceReader {
    private static final long MAX_BYTES = 512_000L;
    private final WorkspacePort workspace;
    private final RunWorkspacePaths paths;

    public RunArtifactSourceReader(WorkspacePort workspace, RunWorkspacePaths paths) {
        this.workspace = workspace;
        this.paths = paths;
    }

    public GateDiffResult read(UUID gateId, RunEntity run, String relative, boolean deleted,
            String producerNodeId, UUID producerExecutionId, Integer producerAttemptNo) {
        Path trustedRoot = paths.resolveRunWorkspaceRoot(run).toAbsolutePath().normalize();
        Path scopeRoot = paths.resolveRunScopeRoot(trustedRoot).toAbsolutePath().normalize();
        Path resolved = scopeRoot.resolve(relative).normalize();
        String path = ".hgsdlc/" + relative;
        if (!scopeRoot.startsWith(trustedRoot) || !resolved.startsWith(scopeRoot)) {
            throw new ValidationException("path escapes run scope root");
        }
        if (!workspace.exists(resolved) || workspace.isDirectory(resolved)) {
            if (deleted) return new GateDiffResult(gateId, run.getId(), path, "", "", "", false, false, true);
            throw new NotFoundException("File not found: " + path);
        }
        try {
            var file = workspace.readFileSecurely(trustedRoot, resolved, MAX_BYTES);
            if (file.size() > MAX_BYTES) return new GateDiffResult(gateId, run.getId(), path, "", "", "", false, true);
            for (int i = 0; i < Math.min(file.content().length, 8000); i++) {
                if (file.content()[i] == 0) return new GateDiffResult(gateId, run.getId(), path, "", "", "", true, false);
            }
            String text = normalize(new String(file.content(), StandardCharsets.UTF_8));
            var context = new RunArtifactContext(path, ChecksumUtil.sha256(text), producerNodeId, producerExecutionId, producerAttemptNo);
            return new GateDiffResult(gateId, run.getId(), path, "", "", text, false, false, false,
                    null, null, null, null, false, context);
        } catch (WorkspacePort.SecureFileAccessUnavailableException ex) {
            throw new ValidationException("Secure run-scope file access is unavailable");
        } catch (IOException ex) {
            throw new ValidationException("Failed to read run-scope file: " + path);
        }
    }

    public static String normalize(String text) {
        return (text.startsWith("\ufeff") ? text.substring(1) : text).replace("\r\n", "\n").replace('\r', '\n');
    }

    /** Monaco positions are one based UTF-16 code units; the end is exclusive. */
    public static void requireSelection(String text, SelectionRange range, String selected) {
        if (range == null || selected == null || selected.isEmpty()) throw new ValidationException("Invalid selection range or selected_text");
        String[] lines = text.split("\n", -1);
        int start = offset(lines, range.startLine(), range.startColumn());
        int end = offset(lines, range.endLine(), range.endColumn());
        if (end <= start || !text.substring(start, end).equals(selected)) throw new ValidationException("Selection does not match Source");
    }

    private static int offset(String[] lines, Integer line, Integer column) {
        if (line == null || column == null || line < 1 || line > lines.length || column < 1 || column > lines[line - 1].length() + 1) {
            throw new ValidationException("Invalid selection range");
        }
        int offset = column - 1;
        for (int i = 0; i < line - 1; i++) offset += lines[i].length() + 1;
        return offset;
    }
}
