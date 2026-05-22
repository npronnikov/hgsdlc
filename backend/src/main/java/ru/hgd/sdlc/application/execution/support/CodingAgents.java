package ru.hgd.sdlc.application.execution.support;

import java.nio.file.Path;
import java.util.Set;

// Shared coding-agent facts for BOTH agent paths (run ACP process + assistant session):
// one list of supported agents and one settings-file layout, so the paths cannot drift.
public final class CodingAgents {

    public static final Set<String> SUPPORTED = Set.of("claude", "qwen", "gigacode", "codex", "opencode");

    private CodingAgents() {}

    public static boolean isSupported(String agent) {
        return agent != null && SUPPORTED.contains(agent);
    }

    public static Path agentSettingsPath(Path root, String agent) {
        if ("opencode".equals(agent)) {
            return root.resolve("opencode.json");
        }
        return root.resolve("." + agent).resolve("settings.json");
    }
}
