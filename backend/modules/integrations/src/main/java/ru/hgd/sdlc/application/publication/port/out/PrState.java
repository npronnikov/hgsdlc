package ru.hgd.sdlc.application.publication.port.out;

public record PrState(boolean merged, boolean closed, String mergeCommitSha, String sourceBranch, String targetBranch, String sourceCommitSha) {
    public PrState(boolean merged, boolean closed, String mergeCommitSha) {
        this(merged, closed, mergeCommitSha, null, null, null);
    }

    public PrState(boolean merged, boolean closed, String mergeCommitSha, String sourceBranch, String targetBranch) {
        this(merged, closed, mergeCommitSha, sourceBranch, targetBranch, null);
    }
}
