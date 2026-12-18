package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

record ClaudeRunProfile(ObjectMapper objectMapper, Path root) {
    private static final List<String> AUTH = List.of("ANTHROPIC_API_KEY", "ANTHROPIC_AUTH_TOKEN",
            "CLAUDE_CODE_OAUTH_TOKEN", "CLAUDE_CODE_USE_BEDROCK", "CLAUDE_CODE_USE_VERTEX", "CLAUDE_CODE_USE_FOUNDRY");

    Supplier<Map<String, Object>> configure(Map<String, String> worker, Map<String, String> env, Path profile)
            throws IOException {
        String original = worker.getOrDefault("CLAUDE_CONFIG_DIR", "");
        String secure = worker.getOrDefault("CLAUDE_SECURESTORAGE_CONFIG_DIR", original);
        Path home = Path.of(worker.getOrDefault("HOME", System.getProperty("user.home")));
        Path source = original.isBlank() ? home.resolve(".claude") : root.resolve(original).normalize();
        Path settings = source.resolve("settings.json");
        ObjectNode user = externalFile(settings) ? readClaudeSettings(settings, "user") : objectMapper.createObjectNode();
        env.put("CLAUDE_SECURESTORAGE_CONFIG_DIR", secure);
        env.put("CLAUDE_CONFIG_DIR", profile.toString());

        // The bridge selects the initial permission mode before it applies ACP session metadata.
        Path target = profile.resolve("settings.json");
        Files.deleteIfExists(target);
        String mode = user.at("/permissions/defaultMode").textValue();
        if (mode != null) {
            var projection = Map.of("permissions", Map.of("defaultMode", mode));
            Files.writeString(target, objectMapper.writeValueAsString(projection), StandardOpenOption.CREATE_NEW);
        }

        // /login can store an API key in the global config, outside secure storage.
        Path global = source.resolve(".claude.json");
        if (original.isBlank() && Files.notExists(global)) global = home.resolve(".claude.json");
        Path storage = secure.isBlank() ? home.resolve(".claude") : root.resolve(secure);
        if (AUTH.stream().noneMatch(key -> worker.containsKey(key) || env.containsKey(key))
                && !hasAuth(user) && externalFile(global)) {
            String key = readClaudeSettings(global, "global").path("primaryApiKey").textValue();
            if (key != null && !key.isBlank() && !hasClaudeLogin(storage)
                    && projectSettings().stream().noneMatch(this::hasAuth)) {
                env.put("ANTHROPIC_API_KEY", key);
            }
        }
        return () -> externalFile(settings) ? claudeSessionMeta(readClaudeSettings(settings, "user")) : null;
    }

    private boolean hasClaudeLogin(Path storage) {
        // The same file can contain only MCP credentials, unrelated to the Claude login.
        Path file = storage.resolve(".credentials.json");
        if (Files.notExists(file)) return false;
        return !externalFile(file) || readClaudeSettings(file, "secure storage").hasNonNull("claudeAiOauth");
    }

    private List<ObjectNode> projectSettings() {
        Path directory = root.resolve(".claude");
        return List.of("settings.json", "settings.local.json").stream()
                .map(directory::resolve).filter(Files::isRegularFile)
                .map(file -> readClaudeSettings(file, "project")).toList();
    }

    private boolean hasAuth(ObjectNode settings) {
        return settings.hasNonNull("apiKeyHelper") || AUTH.stream().anyMatch(settings.path("env")::hasNonNull);
    }

    private boolean externalFile(Path file) {
        try {
            return Files.isRegularFile(file) && !file.toRealPath().startsWith(root.toRealPath());
        } catch (IOException ex) {
            throw new AcpRuntimeException("ACP_SETTINGS_READ_FAILED", "Cannot resolve Claude user configuration");
        }
    }

    private Map<String, Object> claudeSessionMeta(ObjectNode user) {
        if (user.get("env") instanceof ObjectNode env) {
            env.remove(List.of("CLAUDE_CONFIG_DIR", "CLAUDE_SECURESTORAGE_CONFIG_DIR", "CLAUDE_CODE_PROJECT_DIR_NAME"));
        }
        // ACP settings outrank the project files. Leave their values to Claude, including local overrides.
        for (ObjectNode settings : projectSettings()) {
            if (user.get("env") instanceof ObjectNode env) {
                settings.path("env").fieldNames().forEachRemaining(env::remove);
            }
            for (String key : List.of("model", "apiKeyHelper")) {
                if (settings.has(key)) user.remove(key);
            }
        }
        return Map.of("claudeCode", Map.of("options", Map.of("settings", user)));
    }

    private ObjectNode readClaudeSettings(Path path, String scope) {
        try (var input = Files.newInputStream(path);
             var parser = objectMapper.getFactory().createParser(input)) {
            if (parser.nextToken() == null) {
                return objectMapper.createObjectNode();
            }
            ObjectNode settings = objectMapper.readerFor(ObjectNode.class)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readValue(parser);
            if (settings != null && (!settings.has("env") || settings.get("env").isObject())) {
                return settings;
            }
        } catch (IOException ex) {
            // Jackson diagnostics can include credentials from the input.
        }
        throw new AcpRuntimeException("ACP_SETTINGS_READ_FAILED", "Cannot read Claude " + scope + " " + path.getFileName());
    }
}
