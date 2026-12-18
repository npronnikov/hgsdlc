package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

final class RunCodePathVisibility {

    private static final Set<String> HIDDEN_HGSDLC_DIRECTORIES = Set.of(".runtime", "acp", "ask", "context", "logs", "user_ctx");

    private RunCodePathVisibility() {
    }

    static boolean isHiddenWorkspacePath(String path) {
        if (path == null) {
            return false;
        }
        String relative = path.replace('\\', '/');
        return isWithin(relative, ".claude-profile") || isWithin(relative, ".codex-home")
                || isWithin(relative, ".qwen/runtime") || isWithin(relative, ".gigacode/runtime")
                || isWithin(relative, ".opencode-run") || relative.startsWith(".opencode-shared-")
                || isHidden(path);
    }

    static boolean isHiddenTarget(WorkspacePort workspace, Path root, Path target) {
        return hiddenTargets(workspace, root).test(target);
    }

    static Predicate<Path> hiddenTargets(WorkspacePort workspace, Path root) {
        try {
            Path realRoot = workspace.realPathIfExists(root);
            return target -> {
                if (target.equals(root)) return false;
                try {
                    Path realTarget = workspace.realPathIfExists(target);
                    if (realTarget == null) return false; // Deleted paths can still have a Git diff.
                    return realRoot == null || !realTarget.startsWith(realRoot)
                            || isHiddenWorkspacePath(realRoot.relativize(realTarget).toString());
                } catch (IOException ex) {
                    return true;
                }
            };
        } catch (IOException ex) {
            return target -> true;
        }
    }

    private static boolean isWithin(String relative, String directory) {
        return relative.equals(directory) || relative.startsWith(directory + "/");
    }

    static boolean isHidden(String path) {
        if (path == null || path.isBlank()) {
            return false;
        }
        List<String> segments = Arrays.stream(path.replace('\\', '/').split("/"))
                .filter(segment -> !segment.isBlank() && !".".equals(segment))
                .toList();
        int hgsdlcIndex = segments.indexOf(".hgsdlc");
        if (hgsdlcIndex < 0 || hgsdlcIndex + 1 >= segments.size()) {
            return false;
        }
        String hgsdlcChild = segments.get(hgsdlcIndex + 1);
        if (HIDDEN_HGSDLC_DIRECTORIES.contains(hgsdlcChild)) {
            return true;
        }
        if (!"nodes".equals(hgsdlcChild)) {
            return false;
        }
        for (int i = hgsdlcIndex + 2; i < segments.size(); i++) {
            String segment = segments.get(i);
            if (segment.startsWith("checkpoint-") || segment.endsWith(".log")) {
                return true;
            }
        }
        return false;
    }
}
