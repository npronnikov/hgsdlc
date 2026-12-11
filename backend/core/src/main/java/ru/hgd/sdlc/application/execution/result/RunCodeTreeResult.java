package ru.hgd.sdlc.application.execution.result;

import java.util.List;

/**
 * One lazily-loaded directory level of the run workspace tree.
 *
 * @param workspaceReady false when the run workspace has not been checked out yet
 * @param path           normalized directory path relative to the project root ("" for root)
 * @param nodes          immediate children (directories first, then files)
 */
public record RunCodeTreeResult(
        boolean workspaceReady,
        String path,
        List<RunCodeTreeNode> nodes
) {
    public record RunCodeTreeNode(
            String name,
            String path,
            String kind,          // "dir" | "file"
            boolean expandable,
            Long sizeBytes,
            Boolean binary,
            String changeStatus,  // added | modified | deleted | renamed | untracked | null
            boolean produced      // true when path is a declared produced_artifacts path of the run's flow
    ) {}
}
