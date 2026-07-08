package ru.hgd.sdlc.application.publication.port.out;

public record PrState(boolean merged, boolean closed, String mergeCommitSha) {
}
