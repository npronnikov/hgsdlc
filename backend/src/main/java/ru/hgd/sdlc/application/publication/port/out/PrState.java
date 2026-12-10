package ru.hgd.sdlc.application.publication.port.out;

public record PrState(boolean merged, boolean closed, String mergeCommitSha, String sourceBranch, String targetBranch) {
    public PrState(boolean merged, boolean closed, String mergeCommitSha) {
        this(merged, closed, mergeCommitSha, null, null);
    }
}
