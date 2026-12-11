package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.application.execution.port.out.WorkspaceRootProvider;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.nio.file.Path;
import java.util.UUID;

public final class RunWorkspaceRoot {
    private RunWorkspaceRoot() {
    }

    public static Path resolve(String workspaceRoot, UUID runId) {
        return Path.of(workspaceRoot).resolve(runId.toString()).toAbsolutePath().normalize();
    }

    public static Path resolveRunRoot(String storedWorkspaceRoot, UUID runId, WorkspaceRootProvider workspaceRootProvider) {
        String storedRoot = TextUtil.trimToNull(storedWorkspaceRoot);
        if (storedRoot != null) {
            return Path.of(storedRoot).toAbsolutePath().normalize();
        }
        return resolve(workspaceRootProvider.getWorkspaceRoot(), runId);
    }
}
