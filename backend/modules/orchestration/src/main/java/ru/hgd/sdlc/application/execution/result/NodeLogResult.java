package ru.hgd.sdlc.application.execution.result;

public record NodeLogResult(
        String content,
        long offset,
        boolean running,
        Integer lines,
        Long next,
        Long resume,
        int unstable
) {
    public NodeLogResult(String content, long offset, boolean running, Integer lines) {
        this(content, offset, running, lines, null, null, 0);
    }

    public NodeLogResult(String content, long offset, boolean running) {
        this(content, offset, running, null);
    }
}

