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
        var auth = section.path("auth");
        boolean qwenKey = "qwen".equals(agent) && "apiKeyFile".equals(auth.path("type").textValue());
        ObjectNode connection = null;
        ObjectNode settings = null;
        if (qwenKey && !section.has("settings")) throw incompleteQwen();
        if (section.has("settings")) {
            if (!(section.get("settings") instanceof ObjectNode object)) throw invalid(agent);
            if (qwenKey) connection = extractQwenConnection(object);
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
        if (!profile || !auth.isObject() || auth.size() != 2
                || !qwenKey && !SOURCES.get(agent).equals(auth.path("type").textValue())) throw invalid(agent);
        var name = auth.path("file").textValue();
        if (name == null || name.isBlank()) throw invalid(agent);
        var relative = Path.of(name);
        if (relative.isAbsolute() || relative.normalize().startsWith("..")) throw invalid(agent);
        return new AgentProfile.Section(settings, relative, connection);
    }

    // Only the private CLI home receives routing information. Keep the public model name.
    private static ObjectNode extractQwenConnection(ObjectNode settings) {
        var security = settings.path("security");
        var auth = security.path("auth");
        var providers = settings.path("modelProviders");
        var models = providers.path("anthropic");
        var model = settings.path("model");
        if (security.size() != 1 || !"anthropic".equals(auth.path("selectedType").textValue())
                || providers.size() != 1 || !models.isArray() || models.isEmpty()
                || !(model instanceof ObjectNode selection)) throw incompleteQwen();
        var selected = requiredText(model, "name");
        var ids = new java.util.HashSet<String>();
        var address = requiredText(models.get(0), "baseUrl");
        try {
            var uri = java.net.URI.create(address);
            if (uri.getHost() == null || uri.getUserInfo() != null || uri.getRawQuery() != null
                    || uri.getRawFragment() != null || !Set.of("https", "http").contains(uri.getScheme())) {
                throw incompleteQwen();
            }
        } catch (IllegalArgumentException ex) {
            throw incompleteQwen();
        }
        checkAddress(auth, address, Set.of("selectedType", "baseUrl"));
        checkAddress(model, address, Set.of("name", "baseUrl"));
        for (var entry : models) {
            checkAddress(entry, address, Set.of("id", "name", "baseUrl", "envKey"));
            if (!ids.add(requiredText(entry, "id")) || !address.equals(entry.path("baseUrl").textValue())
                    || entry.has("name") && !entry.get("name").isTextual()
                    || !"OPENAI_API_KEY".equals(entry.path("envKey").textValue())) throw incompleteQwen();
        }
        if (!ids.contains(selected)) throw incompleteQwen();
        var connection = settings.objectNode();
        connection.set("security", settings.remove("security"));
        connection.set("modelProviders", settings.remove("modelProviders"));
        connection.set("model", selection.deepCopy());
        selection.remove("baseUrl");
        return connection;
    }

    private static String requiredText(JsonNode node, String field) {
        var value = node.path(field).textValue();
        if (value == null || value.isBlank() || !value.equals(value.strip())) throw incompleteQwen();
        return value;
    }

    private static void checkAddress(JsonNode node, String address, Set<String> allowed) {
        for (var field : node.properties()) {
            if (!allowed.contains(field.getKey())) throw incompleteQwen();
        }
        if (node.has("baseUrl") && !address.equals(node.path("baseUrl").textValue())) throw incompleteQwen();
    }

    private static IllegalArgumentException incompleteQwen() {
        return new IllegalArgumentException("AGENT_PROFILE_INVALID: qwen requires security.auth.selectedType=anthropic, "
                + "model.name and matching modelProviders.anthropic entries with id, baseUrl and envKey=OPENAI_API_KEY");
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
