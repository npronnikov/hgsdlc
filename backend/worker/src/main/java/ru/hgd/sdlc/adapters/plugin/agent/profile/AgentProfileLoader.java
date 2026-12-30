package ru.hgd.sdlc.adapters.plugin.agent.profile;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import ru.hgd.sdlc.application.settings.CodexRuntimeSettings;

import java.io.IOException;
import java.net.URI;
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
    private static final Set<String> AGENTS = Set.of("qwen", "gigacode", "claude", "codex");
    private static final Set<String> CONNECTION_FIELDS = Set.of("baseUrl", "defaultModel", "apiKeyFile", "caFile");
    private static final Pattern RESTRICTED = Pattern.compile(
            "auth|credential|secret|password|token|key|provider|endpoint|apibase|url|proxy|env|profile|home|"
                    + "host|address|server|runtimedir|configdir|configpath|security|login|account|headers|hooks|plugin|command|"
                    + "mcpserver|extension|includeconfig|backend|gateway|^models$|catalog|region|bedrock|vertex|foundry");

    private AgentProfileLoader() {}

    public static AgentProfile load(String file, String mode, boolean worker) {
        if (!"local".equals(mode) && !"profile".equals(mode)) {
            throw new IllegalArgumentException("Invalid HGSDLC_AGENT_AUTH_MODE");
        }
        boolean profile = "profile".equals(mode);
        if (worker && !profile) throw new IllegalArgumentException("Worker requires profile mode");
        if (file == null && !profile) return new AgentProfile(false, Map.of());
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
                if (!AGENTS.contains(agent)) throw invalid();
                agents.put(agent, parse(agent, entry.getValue(), profile, directory));
            }
            return new AgentProfile(profile, agents);
        } catch (IOException | InvalidPathException | SecurityException e) {
            throw invalid();
        }
    }

    private static AgentProfile.Section parse(String agent, JsonNode section, boolean profile, Path directory) {
        if (!section.isObject()) throw invalid(agent);
        for (var entry : section.properties()) {
            if (!Set.of("settings", "connection").contains(entry.getKey())) throw invalid(agent);
        }
        AgentConnection connection = null;
        if (section.has("connection")) {
            if (!profile) throw invalid(agent);
            var fields = section.get("connection");
            if (!fields.isObject()) throw invalid(agent);
            for (var entry : fields.properties()) {
                if (!CONNECTION_FIELDS.contains(entry.getKey())) throw invalid(agent);
            }
            String url = requiredText(agent, fields, "baseUrl");
            try {
                var uri = URI.create(url);
                if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                        || uri.getQuery() != null || uri.getFragment() != null || uri.getPort() == 0
                        || uri.getPort() > 65535) throw invalid(agent);
                url = uri.toASCIIString().replaceFirst("/+$", "");
            } catch (IllegalArgumentException ignored) {
                throw invalid(agent);
            }
            String model = requiredText(agent, fields, "defaultModel");
            if (!AgentModelCatalog.validId(agent, model)) throw invalid(agent);
            connection = new AgentConnection(agent, directory, url, file(agent, fields, "apiKeyFile"),
                    model, fields.has("caFile") ? file(agent, fields, "caFile") : null);
            if (connection.caFile() != null) connection.certificates();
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
        return new AgentProfile.Section(settings, connection);
    }

    private static String requiredText(String agent, JsonNode fields, String name) {
        String value = fields.path(name).textValue();
        if (value == null || value.isBlank() || !value.equals(value.strip())
                || value.chars().anyMatch(Character::isISOControl)) throw invalid(agent);
        return value;
    }

    private static String file(String agent, JsonNode fields, String name) {
        String value = requiredText(agent, fields, name);
        if (!value.matches("[a-zA-Z0-9._-]+") || value.equals(".") || value.equals("..")) throw invalid(agent);
        return value;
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
