package ru.hgd.sdlc.domain.execution;

public enum RunPublishMode {
    BRANCH,
    DIRECT_PUSH,
    // Legacy value for older runs created before mode rename.
    LOCAL,
    PR
}
