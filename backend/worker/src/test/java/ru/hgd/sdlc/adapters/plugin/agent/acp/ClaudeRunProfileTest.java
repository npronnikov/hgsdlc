package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.adapters.plugin.agent.profile.AgentLaunchProfile;
import ru.hgd.sdlc.adapters.plugin.agent.profile.AgentModelCatalog;
import ru.hgd.sdlc.adapters.plugin.agent.profile.AgentProfileLoader;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

class ClaudeRunProfileTest {
    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, String> worker = new HashMap<>();
    private final Map<String, String> overrides = new HashMap<>();
    @TempDir Path home;
    @TempDir Path run;
    private Path user;
    private Path project;
    private Path profile;

    @BeforeEach
    void prepare() throws IOException {
        worker.put("HOME", home.toString());
        user = Files.createDirectory(home.resolve(".claude"));
        project = Files.createDirectory(run.resolve(".claude"));
        profile = Files.createDirectory(run.resolve(".claude-profile"));
    }

    private Supplier<Map<String, Object>> configure() throws IOException {
        var local = AgentProfileLoader.load(null, "local", false);
        return new ClaudeRunProfile(json, run, local).configure(worker, overrides, profile);
    }

    @Test
    void missingClaudeSectionFailsDespiteActiveLocalLogin() throws IOException {
        Files.writeString(home.resolve(".claude.json"), "{\"primaryApiKey\":\"personal\"}");
        Files.writeString(user.resolve(".credentials.json"), "{\"claudeAiOauth\":{}}");
        var yaml = Files.writeString(home.resolve("agents.yaml"), "codex: {}");
        var selected = AgentProfileLoader.load(yaml.toString(), "profile", false);
        var config = new ClaudeRunProfile(json, run, selected);
        var failure = assertThrows(IllegalArgumentException.class, () -> config.configure(worker, overrides, profile));
        assertEquals("AGENT_AUTH_REQUIRED: claude", failure.getMessage());
        assertFalse(overrides.containsKey("ANTHROPIC_API_KEY"));
    }

    @Test
    void profileClearsPersonalLoginAndSuppliesSelectedGatewayModelAtLaunch() throws IOException {
        Files.writeString(user.resolve(".claude.json"), "{\"primaryApiKey\":\"personal\"}");
        Files.writeString(user.resolve(".credentials.json"), "{\"claudeAiOauth\":{}}");
        worker.put("CLAUDE_CONFIG_DIR", user.toString());
        worker.put("CLAUDE_SECURESTORAGE_CONFIG_DIR", user.toString());
        worker.put("ANTHROPIC_API_KEY", "worker-key");
        worker.put("ANTHROPIC_AUTH_TOKEN", "worker-auth");
        worker.put("CLAUDE_CODE_OAUTH_TOKEN", "worker-oauth");
        Path key = Files.writeString(home.resolve("chosen"), "fixture-chosen\n");
        var yaml = Files.writeString(home.resolve("agents.yaml"), """
                claude:
                  connection: {baseUrl: https://gateway.invalid/anthropic, apiKeyFile: chosen, defaultModel: first}
                  settings: {includeGitInstructions: true}
                """);
        var selected = AgentProfileLoader.load(yaml.toString(), "profile", false);
        var config = new ClaudeRunProfile(json, run, selected);
        var meta = config.configure(worker, overrides, profile);
        var effective = new HashMap<>(worker);
        effective.putAll(overrides);
        assertFalse(overrides.containsKey("ANTHROPIC_API_KEY"));
        assertTrue(effective.getOrDefault("ANTHROPIC_AUTH_TOKEN", "").isBlank());
        assertTrue(effective.getOrDefault("CLAUDE_CODE_OAUTH_TOKEN", "").isBlank());
        assertNotEquals(user.toString(), effective.get("CLAUDE_SECURESTORAGE_CONFIG_DIR"));
        assertFalse(meta.get().toString().contains("fixture-chosen"));
        assertFalse(Files.exists(profile.resolve(".credentials.json")));
        assertFalse(Files.exists(profile.resolve(".claude.json")));
        var models = new AgentModelCatalog(List.of("first", "chosen"), "first");
        for (boolean diagnostic : new boolean[]{true, false}) {
            var builder = new ProcessBuilder("bash", "-lc", "claude-agent-acp");
            var env = builder.environment();
            env.clear();
            env.putAll(effective);
            try (var launch = new AgentLaunchProfile(selected, "claude", run, json, models)) {
                launch.prepare(builder, "claude-agent-acp", diagnostic, false, diagnostic ? null : "chosen");
                assertEquals(launch.home().toString(), env.get("HOME"));
                assertEquals(launch.home().toString(), env.get("CLAUDE_CONFIG_DIR"));
                assertEquals("fixture-chosen", env.get("ANTHROPIC_API_KEY"));
                assertEquals("https://gateway.invalid/anthropic", env.get("ANTHROPIC_BASE_URL"));
                assertEquals(diagnostic ? "first" : "chosen", env.get("ANTHROPIC_MODEL"));
                var settings = json.readTree(launch.home().resolve("settings.json").toFile());
                assertEquals(json.valueToTree(models.ids()), settings.get("availableModels"));
                assertEquals(diagnostic, settings.path("includeGitInstructions").asBoolean());
                assertFalse(settings.toString().contains("fixture-chosen"));
                assertFalse(builder.command().toString().contains("fixture-chosen"));
                assertTrue(env.getOrDefault("ANTHROPIC_AUTH_TOKEN", "").isBlank());
                assertTrue(env.getOrDefault("CLAUDE_CODE_OAUTH_TOKEN", "").isBlank());
            }
        }
        Files.delete(key);
        assertThrows(IllegalArgumentException.class, () -> config.configure(worker, new HashMap<>(), profile));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "explicit-storage"})
    void ignoresHomeAndLocalSettingsOnEverySession(String secureStorage) throws IOException {
        worker.put("CLAUDE_SECURESTORAGE_CONFIG_DIR", secureStorage);
        Path homeSettings = Files.writeString(user.resolve("settings.json"), "{bad home data");
        Path runtime = Files.writeString(project.resolve("settings.json"), "{\"language\":\"German\"}");
        Path local = project.resolve("settings.local.json");
        Path stale = Files.writeString(profile.resolve("settings.json"), "{\"permissions\":{\"defaultMode\":\"plan\"}}");
        var meta = configure();
        assertEquals(secureStorage, overrides.get("CLAUDE_SECURESTORAGE_CONFIG_DIR"));
        assertFalse(Files.exists(stale));
        for (String value : new String[]{"French", "Italian"}) {
            Files.writeString(local, "{\"language\":\"" + value + "\"}");
            assertFalse(json.valueToTree(meta.get()).at("/claudeCode/options").has("settings"));
            assertFalse(Files.exists(local));
        }
        assertEquals("{bad home data", Files.readString(homeSettings));
        assertEquals("German", json.readTree(runtime.toFile()).path("language").asText());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"env\":invalidSecretValue}", "{\"env\":\"invalidSecretValue\"}", "{} invalidSecretValue"})
    void invalidSettingsDoNotExposeValues(String input) throws IOException {
        Files.writeString(project.resolve("settings.json"), input);
        var failure = assertThrows(AcpRuntimeException.class, this::configure);
        assertEquals("ACP_SETTINGS_READ_FAILED", failure.getErrorCode());
        assertFalse(failure.getMessage().contains("invalidSecretValue"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void loginKeyStaysInProcessAndHomeModeIsIgnored(boolean mcpLogin) throws IOException {
        if (mcpLogin) Files.writeString(user.resolve(".credentials.json"), "{\"mcpOAuth\":{}}");
        Files.writeString(home.resolve(".claude.json"), "{\"primaryApiKey\":\"fixture-managed\"}");
        Path settings = Files.writeString(user.resolve("settings.json"), """
                {"permissions":{"defaultMode":"plan","deny":["Read"]},"env":{"TEAM":"private"}}
                """);
        var meta = configure();
        assertEquals("fixture-managed", overrides.get("ANTHROPIC_API_KEY"));
        assertFalse(meta.get().toString().contains("fixture-managed"));
        assertFalse(Files.exists(profile.resolve("settings.json")));
        assertFalse(Files.exists(profile.resolve(".claude.json")));
        Files.delete(settings);
        overrides.clear();
        overrides.put("ANTHROPIC_AUTH_TOKEN", "explicit");
        configure();
        assertFalse(Files.exists(profile.resolve("settings.json")));
        assertFalse(overrides.containsKey("ANTHROPIC_API_KEY"));
    }

    @ParameterizedTest
    @CsvSource({
            "ANTHROPIC_API_KEY, '', true", "ANTHROPIC_AUTH_TOKEN, '  ', true", "CLAUDE_CODE_OAUTH_TOKEN, '', true",
            "CLAUDE_CODE_USE_BEDROCK, 0, true", "CLAUDE_CODE_USE_VERTEX, false, true", "CLAUDE_CODE_USE_FOUNDRY, '', true",
            "CLAUDE_CODE_USE_BEDROCK, 1, false", "CLAUDE_CODE_USE_VERTEX, TRUE, false", "CLAUDE_CODE_USE_FOUNDRY, yes, false",
            "CLAUDE_CODE_USE_FOUNDRY, on, false", "ANTHROPIC_API_KEY, explicit, false", "CLAUDE_CODE_OAUTH_TOKEN, active, false"
    })
    void restoresLoginOnlyWithoutActiveAuthorization(String variable, String value, boolean restore) throws IOException {
        Files.writeString(home.resolve(".claude.json"), "{\"primaryApiKey\":\"fixture-managed\"}");
        worker.put(variable, value);
        configure();
        assertEquals(restore, overrides.containsKey("ANTHROPIC_API_KEY"));
    }

    @Test
    void inactiveOverridesAndBlankSettingsAllowLogin() throws IOException {
        worker.put("CLAUDE_CONFIG_DIR", user.toString());
        worker.put("CLAUDE_CODE_USE_BEDROCK", "1");
        worker.put("CLAUDE_CODE_USE_VERTEX", "1");
        overrides.put("CLAUDE_CODE_USE_VERTEX", "0");
        Files.writeString(user.resolve(".claude.json"), "{\"primaryApiKey\":\"fixture-managed\"}");
        Files.writeString(user.resolve("settings.json"), """
                {"apiKeyHelper":"ignored","env":{"CLAUDE_CODE_USE_BEDROCK":"1","ANTHROPIC_API_KEY":"ignored"}}
                """);
        Files.writeString(project.resolve("settings.json"), """
                {"apiKeyHelper":"","env":{"ANTHROPIC_AUTH_TOKEN":"","CLAUDE_CODE_USE_BEDROCK":"0"}}
                """);
        var meta = configure();
        assertEquals("fixture-managed", overrides.get("ANTHROPIC_API_KEY"));
        assertFalse(meta.get().toString().contains("ANTHROPIC_API_KEY"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"oauth", "helper", "project"})
    void configuredAuthorizationWinsOverLogin(String auth) throws IOException {
        Files.writeString(user.resolve(".claude.json"), "{\"primaryApiKey\":\"fixture-managed\"}");
        switch (auth) {
            case "oauth" -> Files.writeString(user.resolve(".credentials.json"), "{\"claudeAiOauth\":{}}");
            case "helper" -> Files.writeString(project.resolve("settings.json"), "{\"apiKeyHelper\":\"helper\"}");
            case "project" -> Files.writeString(project.resolve("settings.json"),
                    "{\"env\":{\"ANTHROPIC_AUTH_TOKEN\":\"explicit\"}}");
        }
        configure();
        assertFalse(overrides.containsKey("ANTHROPIC_API_KEY"));
    }
}
