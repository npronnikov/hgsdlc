package ru.hgd.sdlc.application.execution.support;

import java.util.Set;

public final class CodingAgents {

    public static final Set<String> SUPPORTED = Set.of("claude", "qwen", "gigacode", "codex", "opencode");

    private CodingAgents() {}

    public static boolean isSupported(String agent) {
        return agent != null && SUPPORTED.contains(agent);
    }
}
