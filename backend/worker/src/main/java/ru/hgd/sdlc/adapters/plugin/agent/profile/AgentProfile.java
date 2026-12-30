package ru.hgd.sdlc.adapters.plugin.agent.profile;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.file.Path;
import java.util.Map;

/** Parsed once per worker. Only the selected credential is resolved again for each process. */
public final class AgentProfile {
    record Section(ObjectNode settings, AgentConnection connection) {}

    public AgentConnection connection(String agent) {
        var section = agents.get(agent);
        return section == null ? null : section.connection();
    }

    private final boolean profile;
    private final Map<String, Section> agents;

    AgentProfile(boolean profile, Map<String, Section> agents) {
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
        return requiredConnection(agent).apiKey();
    }

    public Path authFile(String agent) {
        return profile ? requiredConnection(agent).keyPath() : null;
    }

    public AgentConnection requiredConnection(String agent) {
        var connection = connection(agent);
        if (connection == null) throw new IllegalArgumentException("AGENT_AUTH_REQUIRED: " + agent);
        return connection;
    }
}
