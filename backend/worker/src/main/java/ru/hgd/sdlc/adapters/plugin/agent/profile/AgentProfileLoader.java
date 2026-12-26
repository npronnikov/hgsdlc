package ru.hgd.sdlc.adapters.plugin.agent.profile;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import ru.hgd.sdlc.application.settings.CodexRuntimeSettings;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public final class AgentProfileLoader {
    private static final ObjectMapper YAML = new ObjectMapper(YAMLFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Map<String, String> SOURCES = Map.of(
            "qwen", "settingsFile", "gigacode", "settingsFile", "claude", "apiKeyFile", "codex", "apiKeyFile");
    private static final Pattern RESTRICTED = Pattern.compile(
            "auth|credential|secret|password|token|key|provider|endpoint|apibase|url|proxy|env|profile|home|"
                    + "host|address|server|runtimedir|configdir|configpath|security|login|account|headers|hooks|plugin|command|"
                    + "mcpserver|extension|includeconfig|backend|gateway|region|bedrock|vertex|foundry");

    private AgentProfileLoader() {}

    public static AgentProfile load(String file, String mode, boolean worker) {
        if (!"local".equals(mode) && !"profile".equals(mode)) {
            throw new IllegalArgumentException("Invalid HGSDLC_AGENT_AUTH_MODE");
        }
        boolean profile = "profile".equals(mode);
        if (worker && !profile) throw new IllegalArgumentException("Worker requires profile mode");
        if (file == null && !profile) return new AgentProfile(null, false, Map.of());
        if (file == null || file.isBlank()) {
            throw new IllegalArgumentException(worker ? "HGSDLC_AGENT_PROFILE_FILE is required for worker"
                    : "HGSDLC_AGENT_PROFILE_FILE is required");
        }
        try {
            var path = Path.of(file).toAbsolutePath();
            if (path.getParent() == null) throw invalid();
            var directory = path.getParent().toRealPath();
            if (!Files.isRegularFile(path) || !path.toRealPath().startsWith(directory)) throw invalid();
            JsonNode root = YAML.readTree(Files.readString(path));
            if (!root.isObject() || root.isEmpty()) throw invalid();
            var agents = new HashMap<String, AgentProfile.Section>();
            for (var entry : root.properties()) {
                String agent = entry.getKey();
                if (!SOURCES.containsKey(agent)) throw invalid();
                agents.put(agent, parse(agent, entry.getValue(), profile));
            }
            return new AgentProfile(directory, profile, agents);
        } catch (IOException | InvalidPathException | SecurityException e) {
            throw invalid();
        }
    }

    private static AgentProfile.Section parse(String agent, JsonNode section, boolean profile) {
        if (!section.isObject()) throw invalid(agent);
        for (var entry : section.properties()) {
            if (!Set.of("settings", "auth").contains(entry.getKey())) throw invalid(agent);
        }
        ObjectNode settings = null;
        if (section.has("settings")) {
            if (!(section.get("settings") instanceof ObjectNode object)) throw invalid(agent);
            validateSettings(agent, object);
            if ("codex".equals(agent)) {
                try {
                    CodexRuntimeSettings.normalize(object.toString());
                } catch (ru.hgd.sdlc.domain.shared.ValidationException ignored) {
                    throw invalid(agent);
                }
            }
            settings = object;
        }
        if (!section.has("auth")) return new AgentProfile.Section(settings, null);
        var auth = section.get("auth");
        if (!profile || !auth.isObject() || auth.size() != 2
                || !SOURCES.get(agent).equals(auth.path("type").textValue())) throw invalid(agent);
        var name = auth.path("file").textValue();
        if (name == null || name.isBlank()) throw invalid(agent);
        var relative = Path.of(name);
        if (relative.isAbsolute() || relative.normalize().startsWith("..")) throw invalid(agent);
        return new AgentProfile.Section(settings, relative);
    }

    private static void validateSettings(String agent, JsonNode node) {
        if (node.isArray()) {
            node.forEach(child -> validateSettings(agent, child));
        } else if (node.isObject()) {
            for (var entry : node.properties()) {
                var field = entry.getKey().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
                if (field.isEmpty() || RESTRICTED.matcher(field).find()) throw invalid(agent);
                validateSettings(agent, entry.getValue());
            }
        }
    }

    private static IllegalArgumentException invalid(String agent) {
        return new IllegalArgumentException("AGENT_PROFILE_INVALID: " + agent);
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("AGENT_PROFILE_INVALID");
    }
}
