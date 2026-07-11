package ru.hgd.sdlc.application.execution.result;

public record GitChangeEntry(
        String path,
        String workspacePath,
        String status,
        int added,
        int removed,
        boolean binary,
        boolean produced
) {
    public GitChangeEntry(String path, String status, int added, int removed, boolean binary, boolean produced) {
        this(path, "main/" + path, status, added, removed, binary, produced);
    }
}
