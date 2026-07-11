package ru.hgd.sdlc.application.execution.result;

public record GitChangeEntry(
        String repoAlias,
        String path,
        String workspacePath,
        String status,
        int added,
        int removed,
        boolean binary,
        boolean produced
) {
    public GitChangeEntry(String path, String workspacePath, String status, int added, int removed, boolean binary, boolean produced) {
        this("main", path, workspacePath, status, added, removed, binary, produced);
    }

    public GitChangeEntry(String path, String status, int added, int removed, boolean binary, boolean produced) {
        this("main", path, "main/" + path, status, added, removed, binary, produced);
    }
}
