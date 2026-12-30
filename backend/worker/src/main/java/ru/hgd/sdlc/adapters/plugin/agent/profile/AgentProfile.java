package ru.hgd.sdlc.adapters.plugin.agent.profile;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** Parsed once per worker. Only the selected credential is resolved again for each process. */
public final class AgentProfile {
    record Section(ObjectNode settings, Path file, ObjectNode connection) {
        Section(ObjectNode settings, Path file) {
            this(settings, file, null);
        }
    }

    ObjectNode qwenConnection() {
        var section = agents.get("qwen");
        return section == null || section.connection() == null ? null : section.connection().deepCopy();
    }

    private final Path directory;
    private final boolean profile;
    private final Map<String, Section> agents;

    AgentProfile(Path directory, boolean profile, Map<String, Section> agents) {
        this.directory = directory;
        this.profile = profile;
        this.agents = Map.copyOf(agents);
    }

    public boolean usesProfile() {
        return profile;
    }

    public ObjectNode settings(String agent) {
        var section = agents.get(agent);
        return section == null || section.settings() == null ? null : section.settings().deepCopy();
    }

    public String apiKey(String agent) {
        try {
            var key = Files.readString(authFile(agent)).strip();
            if (!key.isEmpty() && key.chars().allMatch(ch -> ch > 32 && ch < 127)) return key;
        } catch (IOException ignored) {
            // No parser or filesystem details in client responses.
        }
        throw new IllegalArgumentException("AGENT_AUTH_UNAVAILABLE: " + agent);
    }

    public Path authFile(String agent) {
        if (!profile) return null;
        var section = agents.get(agent);
        if (section == null || section.file() == null) {
            throw new IllegalArgumentException("AGENT_AUTH_REQUIRED: " + agent);
        }
        try {
            var path = directory.resolve(section.file()).toRealPath();
            if (path.startsWith(directory) && Files.isRegularFile(path) && Files.isReadable(path)
                    && !Files.readString(path).isBlank()) {
                return path;
            }
        } catch (IOException | SecurityException ignored) {
            // Keep the source path and file contents out of diagnostics.
        }
        throw new IllegalArgumentException("AGENT_AUTH_UNAVAILABLE: " + agent);
    }
}
