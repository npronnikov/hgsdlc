package ru.hgd.sdlc.adapters.plugin.agent.acp;

import ru.hgd.sdlc.adapters.plugin.agent.profile.AgentProfile;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

record ClaudeRunProfile(ObjectMapper objectMapper, Path root, AgentProfile agents) {
    ClaudeRunProfile(ObjectMapper objectMapper, Path root) {
        this(objectMapper, root, null);
    }

    private static final List<String> CREDENTIALS = List.of(
            "ANTHROPIC_API_KEY", "ANTHROPIC_AUTH_TOKEN", "CLAUDE_CODE_OAUTH_TOKEN");
    private static final List<String> PROVIDERS = List.of(
            "CLAUDE_CODE_USE_BEDROCK", "CLAUDE_CODE_USE_VERTEX", "CLAUDE_CODE_USE_FOUNDRY");

    Supplier<Map<String, Object>> configure(Map<String, String> worker, Map<String, String> env, Path profile)
            throws IOException {
        if (agents != null && agents.usesProfile()) {
            String key = agents.apiKey("claude");
            clearOverrides(profile);
            for (String file : List.of(".claude.json", ".credentials.json")) {
                Files.deleteIfExists(profile.resolve(file));
            }
            env.put("CLAUDE_CONFIG_DIR", profile.toString());
            env.put("CLAUDE_SECURESTORAGE_CONFIG_DIR", profile.toString());
            env.put("ANTHROPIC_AUTH_TOKEN", "");
            env.put("CLAUDE_CODE_OAUTH_TOKEN", "");
            env.put("ANTHROPIC_API_KEY", key);
            return () -> Map.of("claudeCode", Map.of("options", Map.of("settingSources", List.of("project"))));
        }
        String original = worker.getOrDefault("CLAUDE_CONFIG_DIR", "");
        String secure = worker.getOrDefault("CLAUDE_SECURESTORAGE_CONFIG_DIR", original);
        Path home = Path.of(worker.getOrDefault("HOME", System.getProperty("user.home")));
        Path source = original.isBlank() ? home.resolve(".claude") : root.resolve(original).normalize();
        env.put("CLAUDE_SECURESTORAGE_CONFIG_DIR", secure);
        env.put("CLAUDE_CONFIG_DIR", profile.toString());
        inheritContext(source, profile);

        clearOverrides(profile);
        Path settings = root.resolve(".claude/settings.json");
        if (Files.isSymbolicLink(settings)) throw new IOException("Unexpected Claude settings link");
        ObjectNode runtime = Files.isRegularFile(settings) ? readClaudeSettings(settings, "runtime") : objectMapper.createObjectNode();

        // /login can store an API key in the global config, outside secure storage.
        Path global = source.resolve(".claude.json");
        if (original.isBlank() && Files.notExists(global)) global = home.resolve(".claude.json");
        Path storage = secure.isBlank() ? home.resolve(".claude") : root.resolve(secure);
        if (!hasAuth(runtime, key -> env.getOrDefault(key, worker.get(key))) && externalFile(global)) {
            String key = readClaudeSettings(global, "global").path("primaryApiKey").textValue();
            if (key != null && !key.isBlank() && !hasClaudeLogin(storage)) {
                env.put("ANTHROPIC_API_KEY", key);
            }
        }
        return () -> {
            try {
                clearOverrides(profile);
            } catch (IOException ex) {
                throw new AcpRuntimeException("ACP_SETTINGS_READ_FAILED", "Cannot prepare Claude Run settings");
            }
            return Map.of("claudeCode", Map.of("options", Map.of("settingSources", List.of("user", "project"))));
        };
    }

    // The bridge reads these before applying SDK options. Only touch the two Run-owned directories.
    private void clearOverrides(Path profile) throws IOException {
        Path directory = root.resolve(".claude");
        if (Files.isSymbolicLink(directory) || Files.isSymbolicLink(profile)) {
            throw new IOException("Unexpected Claude profile link");
        }
        Files.deleteIfExists(profile.resolve("settings.json"));
        Files.deleteIfExists(directory.resolve("settings.local.json"));
    }

    private void inheritContext(Path source, Path profile) throws IOException {
        Path run = root.toRealPath();
        if (!Files.isDirectory(source) || source.toRealPath().startsWith(run)) return;
        for (String name : List.of("CLAUDE.md", "rules", "skills", "agents", "commands")) {
            Path from = source.resolve(name).toAbsolutePath();
            Path target = profile.resolve(name);
            if (Files.isSymbolicLink(target) && !Files.readSymbolicLink(target).equals(from)) {
                throw new IOException("Unexpected Claude context link");
            }
            if ("CLAUDE.md".equals(name) ? !Files.isRegularFile(from) : !Files.isDirectory(from)) continue;
            Path resolved = from.toRealPath();
            if (resolved.startsWith(run) || run.startsWith(resolved)) throw new IOException("Nested Claude profile");
            if (Files.notExists(target, LinkOption.NOFOLLOW_LINKS)) Files.createSymbolicLink(target, from);
        }
    }

    private boolean hasClaudeLogin(Path storage) {
        // The same file can contain only MCP credentials, unrelated to the Claude login.
        Path file = storage.resolve(".credentials.json");
        if (Files.notExists(file)) return false;
        return !externalFile(file) || readClaudeSettings(file, "secure storage").hasNonNull("claudeAiOauth");
    }

    private boolean hasAuth(ObjectNode settings, Function<String, String> environment) {
        if (!settings.path("apiKeyHelper").asText("").isBlank()) return true;
        Function<String, String> value = key -> settings.path("env").path(key).asText(environment.apply(key));
        return CREDENTIALS.stream().anyMatch(key -> TextUtil.trimToNull(value.apply(key)) != null)
                || PROVIDERS.stream().anyMatch(key -> switch (TextUtil.normalize(value.apply(key))) {
                    case "1", "true", "yes", "on" -> true;
                    default -> false;
                });
    }

    private boolean externalFile(Path file) {
        try {
            return Files.isRegularFile(file) && !file.toRealPath().startsWith(root.toRealPath());
        } catch (IOException ex) {
            throw new AcpRuntimeException("ACP_SETTINGS_READ_FAILED", "Cannot resolve Claude user configuration");
        }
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
