package ru.hgd.sdlc.adapters.plugin.agent.profile;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.util.FileSystemUtils;

import ru.hgd.sdlc.adapters.plugin.shared.LinuxSubreaperProcessLauncher;


import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Owns the CLI home for one process. Credentials never become workspace artifacts. */
public final class AgentLaunchProfile implements AutoCloseable {
    private static final Pattern ENV_ASSIGNMENT = Pattern.compile(
            "(?:^|[\\s;&|])['\"]?([A-Za-z_][A-Za-z0-9_]*)['\"]?=");
    private static final Set<String> UNSAFE = Set.of("BASH_ENV", "ENV", "NODE_OPTIONS", "NODE_PATH",
            "XDG_CONFIG_HOME", "XDG_DATA_HOME", "XDG_CACHE_HOME", "GOOGLE_APPLICATION_CREDENTIALS",
            "DEFAULT_AUTH_REQUEST", "MODEL_PROVIDER", "AZURE_OPENAI_ENDPOINT", "AWS_PROFILE");
    private final AgentProfile profile;
    private final String agent;
    private final Path root;
    private final ObjectMapper mapper;
    private final AgentModelCatalog catalog;
    private Path home;

    public AgentLaunchProfile(AgentProfile profile, String agent, Path root, ObjectMapper mapper,
            AgentModelCatalog catalog) {
        this.catalog = catalog;
        this.profile = profile;
        this.agent = agent;
        this.root = root;
        this.mapper = mapper;
    }

    public void prepare(ProcessBuilder builder, String command, boolean diagnostic) throws IOException {
        prepare(builder, command, diagnostic, false);
    }

    public Path home() {
        return home;
    }

    public void prepare(ProcessBuilder builder, String command, boolean diagnostic, boolean landlock) throws IOException {
        prepare(builder, command, diagnostic, landlock, null);
    }

    public void prepare(ProcessBuilder builder, String command, boolean diagnostic, boolean landlock,
            String requestedModel) throws IOException {
        var env = builder.environment();
        if ("qwen".equals(agent) || "gigacode".equals(agent)) {
            String other = "qwen".equals(agent) ? "GIGACODE_" : "QWEN_";
            env.keySet().removeIf(key -> key.startsWith(other));
        }
        if (landlock && !profile.usesProfile()) throw invalid();
        if (!profile.usesProfile()) {
            if (diagnostic) {
                if ("claude".equals(agent)) {
                    var secure = env.get("CLAUDE_SECURESTORAGE_CONFIG_DIR");
                    if (secure != null) {
                        var personal = Path.of(env.getOrDefault("HOME", System.getProperty("user.home")), ".claude");
                        var stored = personal.resolve(".credentials.json");
                        if (Files.isRegularFile(stored)) {
                            home = Files.createTempDirectory("agent-diagnostic-");
                            Files.copy(stored, home.resolve(".credentials.json"));
                            env.put("CLAUDE_SECURESTORAGE_CONFIG_DIR", home.toString());
                        }
                    }
                }
                diagnosticSettings(env);
            }
            return;
        }
        // Runtime commands are administrator-controlled shell input. Catch direct
        // profile overrides here, without restricting CLI arguments or command syntax.
        var assignments = ENV_ASSIGNMENT.matcher(command);
        while (assignments.find()) {
            if (alternative(assignments.group(1))) throw invalid();
        }
        var source = profile.authFile(agent);
        if (source.startsWith(root.toRealPath())) throw invalid();
        var connection = profile.connection(agent);
        if (catalog == null || connection == null) throw invalid();
        Path caFile = connection.caFile();
        if (caFile != null && caFile.startsWith(root.toRealPath())) throw invalid();
        home = Files.createTempDirectory("agent-home-");
        if (home.toRealPath().startsWith(root.toRealPath())) throw invalid();

        // Explicit diagnostic and transient overrides can also select a different login.
        env.keySet().removeIf(this::alternative);
        env.put("HOME", home.toString());
        env.put("USERPROFILE", home.toString());
        env.put("XDG_CONFIG_HOME", home.toString());
        env.put("XDG_DATA_HOME", home.toString());
        env.put("XDG_CACHE_HOME", home.resolve("cache").toString());
        if (landlock) {
            var tmp = Files.createDirectory(home.resolve("tmp")).toString();
            env.put("TMPDIR", tmp);
            env.put("TMP", tmp);
            env.put("TEMP", tmp);
            env.put("npm_config_cache", home.resolve("npm").toString());
        }
        checkProject();
        if (caFile != null) {
            var ca = Files.copy(caFile, home.resolve("ca.pem"));
            env.put("codex".equals(agent) ? "CODEX_CA_CERTIFICATE" : "NODE_EXTRA_CA_CERTS", ca.toString());
        }
        String key = profile.apiKey(agent);
        switch (agent) {
            case "codex" -> {
                env.put("CODEX_HOME", home.toString());
                env.put("CODEX_API_KEY", key);
                env.put("DEFAULT_AUTH_REQUEST", "{\"methodId\":\"api-key\"}");
                CodexModelCatalogWriter.write(home, connection.baseUrl(), catalog.ids(), catalog.initialModel());
            }
            case "claude" -> {
                env.put("CLAUDE_CONFIG_DIR", home.toString());
                env.put("CLAUDE_SECURESTORAGE_CONFIG_DIR", home.toString());
                env.put("ANTHROPIC_API_KEY", key);
                env.put("ANTHROPIC_BASE_URL", connection.baseUrl());
                String selected = requestedModel == null ? null : catalog.providerId(agent, requestedModel);
                env.put("ANTHROPIC_MODEL", selected == null ? catalog.initialModel() : selected);
                var settings = diagnostic ? profile.settings(agent) : null;
                if (settings == null) settings = mapper.createObjectNode();
                var available = settings.putArray("availableModels");
                catalog.ids().forEach(available::add);
                Files.writeString(home.resolve("settings.json"), settings.toString());
            }
            case "qwen", "gigacode" -> {
                env.put("gigacode".equals(agent) ? "GIGACODE_HOME" : "QWEN_HOME", home.toString());
                env.put("OPENAI_API_KEY", key);
                var settings = mapper.createObjectNode();
                QwenProviderSettings.configure(settings, connection.baseUrl(), catalog);
                var file = Files.writeString(home.resolve("settings.json"), settings.toString());
                Files.setPosixFilePermissions(file, java.nio.file.attribute.PosixFilePermissions.fromString("r--------"));
            }
            default -> throw invalid();
        }
        if (diagnostic) {
            if (!"claude".equals(agent)) diagnosticSettings(env);
        } else if ("codex".equals(agent)) {
            linkHistory(root.resolve(".codex-home"), "sessions");
            linkHistory(root.resolve(".codex-home"), "archived_sessions");
        } else if ("claude".equals(agent)) {
            linkHistory(root.resolve(".claude-profile"), "projects");
        }
        // Keep login-shell semantics but prevent a startup file from replacing the selected identity.
        builder.command(List.of(builder.command().getFirst(), "--noprofile", "--norc", "-lc",
                builder.command().getLast()));
    }

    private void linkHistory(Path storage, String name) throws IOException {
        var path = storage.resolve(name);
        if (Files.isSymbolicLink(storage) || Files.isSymbolicLink(path)) throw invalid();
        if (Files.notExists(path)) Files.createDirectory(path);
        if (!Files.isDirectory(path)) throw invalid();
        if (!path.toRealPath().startsWith(root.toRealPath())) throw invalid();
        Files.createSymbolicLink(home.resolve(name), path.toAbsolutePath());
    }

    private void diagnosticSettings(Map<String, String> env) throws IOException {
        var settings = profile.settings(agent);
        if ("codex".equals(agent)) {
            env.put("CODEX_CONFIG", settings == null ? "{}" : settings.toString());
            return;
        }
        if (settings == null) return;
        switch (agent) {
            case "claude" -> Files.writeString(Path.of(env.get("CLAUDE_CONFIG_DIR")).resolve("settings.json"),
                    settings.toString());
            case "qwen", "gigacode" -> {
                if (home == null) {
                    var prefix = "gigacode".equals(agent) ? "GIGACODE_HOME" : "QWEN_HOME";
                    var original = Path.of(env.getOrDefault(prefix, Path.of(env.getOrDefault("HOME", System.getProperty("user.home")), "." + agent).toString()));
                    home = Files.createTempDirectory("agent-diagnostic-");
                    for (String file : List.of("settings.json", "oauth_creds.json")) {
                        var source = original.resolve(file);
                        if (Files.isRegularFile(source)) Files.copy(source, home.resolve(file));
                    }
                    env.put(prefix, home.toString());
                }
                var file = home.resolve("settings.json");
                var provider = Files.exists(file) ? mapper.readTree(file.toFile()) : mapper.createObjectNode();
                if (!(provider instanceof ObjectNode user)) throw invalid();
                settings.remove(List.of("mcp", "mcpServers"));
                if (profile.usesProfile()) settings.remove("model");
                user.setAll(settings);
                Files.deleteIfExists(file);
                Files.writeString(file, user.toString());
            }
            default -> throw invalid();
        }
    }

    private boolean alternative(String name) {
        return Set.of("HOME", "USERPROFILE", "NODE_EXTRA_CA_CERTS").contains(name)
                || UNSAFE.contains(name) || name.startsWith("ANTHROPIC_") || name.startsWith("CLAUDE_")
                || name.startsWith("OPENAI_") || name.startsWith("CODEX_") && !name.equals("CODEX_CONFIG")
                || name.startsWith("QWEN_") && !name.equals("QWEN_RUNTIME_DIR")
                || name.startsWith("GIGACODE_") && !name.equals("GIGACODE_RUNTIME_DIR")
                || name.endsWith("_API_KEY") || name.endsWith("_AUTH_TOKEN");
    }

    private void checkProject() throws IOException {
        Path directory = root.resolve("." + agent);
        Path settings = directory.resolve("settings.json");
        if (Files.isSymbolicLink(directory) || Files.isSymbolicLink(settings)
                || Files.exists(root.resolve(".env")) || Files.exists(directory.resolve(".env"))) throw invalid();
        if (Files.exists(settings)) {
            var expected = profile.settings(agent);
            var actual = mapper.readTree(settings.toFile());
            if (actual instanceof ObjectNode project) {
                project.remove(List.of("mcpServers", "mcp"));
                if (expected != null) expected.remove(List.of("mcpServers", "mcp"));
                if (expected == null ? project.isEmpty() : expected.equals(project)) return;
            }
            throw invalid();
        }
    }

    private IllegalArgumentException invalid() {
        return new IllegalArgumentException("AGENT_PROFILE_CONFLICT: " + agent);
    }

    public void cleanupOnExit(Process process) {
        if (home != null) {
            process.onExit().thenAccept(exited -> {
                if (!LinuxSubreaperProcessLauncher.confirmedExit(exited)) return;
                // Qwen can finish a usage write just after the unmanaged CLI exits.
                if (profile.usesProfile() && ("qwen".equals(agent) || "gigacode".equals(agent))) {
                    java.util.concurrent.CompletableFuture.delayedExecutor(1, java.util.concurrent.TimeUnit.SECONDS)
                            .execute(this::close);
                } else {
                    close();
                }
            });
        }
    }

    @Override
    public void close() {
        if (home == null) return;
        try {
            FileSystemUtils.deleteRecursively(home);
        } catch (IOException ignored) {
            // Path and credentials are private to the launch.
        }
    }
}
