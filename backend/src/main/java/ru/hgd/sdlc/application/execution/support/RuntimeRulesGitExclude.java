package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Manages the runtime-rules entry in {@code .git/info/exclude} as a marked block.
 *
 * The runtime rules file (e.g. {@code QWEN.md}, {@code AGENTS.md}) materialized for an AI node
 * must not be picked up by {@code git add} while the agent is running. The exclusion is written
 * as a marked block so it can be removed wholesale when the workspace returns to project view —
 * a permanent entry would silently hide a later legitimate project-owned rules file at the same
 * path from {@code git status} and publish commits.
 */
public final class RuntimeRulesGitExclude {

    static final String BLOCK_BEGIN = "# >>> hgsdlc runtime rules (auto-managed, removed on project-view restore) >>>";
    static final String BLOCK_END = "# <<< hgsdlc runtime rules <<<";

    private RuntimeRulesGitExclude() {
    }

    /**
     * Ensures the managed block exists and contains exactly {@code entry}. No-op outside a git
     * repository. Rewrites the block in place, so repeated calls (and agent switches) never
     * accumulate stale entries.
     */
    public static void ensureExcluded(WorkspacePort workspacePort, Path projectRoot, String entry) throws IOException {
        if (projectRoot == null || entry == null || entry.isBlank()) {
            return;
        }
        if (!workspacePort.exists(projectRoot.resolve(".git"))) {
            return;
        }
        Path excludePath = excludePath(projectRoot);
        String content = workspacePort.exists(excludePath)
                ? workspacePort.readString(excludePath, StandardCharsets.UTF_8)
                : "";
        List<String> lines = withoutManagedBlock(content);
        while (!lines.isEmpty() && lines.get(lines.size() - 1).isBlank()) {
            lines.remove(lines.size() - 1);
        }
        lines.add(BLOCK_BEGIN);
        lines.add(entry);
        lines.add(BLOCK_END);
        String updated = String.join("\n", lines) + "\n";
        if (updated.equals(content)) {
            return;
        }
        if (excludePath.getParent() != null) {
            workspacePort.createDirectories(excludePath.getParent());
        }
        workspacePort.writeString(excludePath, updated, StandardCharsets.UTF_8);
    }

    /**
     * Removes the managed block if present, leaving all other exclude content untouched.
     * No-op outside a git repository or when the block is absent.
     */
    public static void clear(WorkspacePort workspacePort, Path projectRoot) throws IOException {
        if (projectRoot == null) {
            return;
        }
        if (!workspacePort.exists(projectRoot.resolve(".git"))) {
            return;
        }
        Path excludePath = excludePath(projectRoot);
        if (!workspacePort.exists(excludePath)) {
            return;
        }
        String content = workspacePort.readString(excludePath, StandardCharsets.UTF_8);
        List<String> lines = withoutManagedBlock(content);
        String updated = lines.isEmpty() ? "" : String.join("\n", lines) + "\n";
        if (updated.equals(content)) {
            return;
        }
        workspacePort.writeString(excludePath, updated, StandardCharsets.UTF_8);
    }

    private static List<String> withoutManagedBlock(String content) {
        List<String> result = new ArrayList<>();
        if (content == null || content.isEmpty()) {
            return result;
        }
        boolean insideBlock = false;
        for (String line : content.split("\n", -1)) {
            if (BLOCK_BEGIN.equals(line.strip())) {
                insideBlock = true;
                continue;
            }
            if (insideBlock) {
                if (BLOCK_END.equals(line.strip())) {
                    insideBlock = false;
                }
                continue;
            }
            result.add(line);
        }
        // split(-1) keeps the trailing empty segment of a newline-terminated file; drop it so
        // join(...) + "\n" does not grow the file by one blank line per rewrite.
        while (!result.isEmpty() && result.get(result.size() - 1).isEmpty()) {
            result.remove(result.size() - 1);
        }
        return result;
    }

    private static Path excludePath(Path projectRoot) {
        return projectRoot.resolve(".git").resolve("info").resolve("exclude");
    }
}
