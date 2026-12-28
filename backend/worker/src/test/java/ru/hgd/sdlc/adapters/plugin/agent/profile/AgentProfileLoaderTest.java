package ru.hgd.sdlc.adapters.plugin.agent.profile;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AgentProfileLoaderTest {
    @TempDir Path root;

    private static final String QWEN = """
            qwen:
              auth: {type: apiKeyFile, file: key}
              settings:
                security: {auth: {selectedType: anthropic}}
                model: {name: first, baseUrl: https://example.org}
                modelProviders:
                  anthropic:
                    - {id: first, baseUrl: https://example.org, envKey: OPENAI_API_KEY}
            """;

    @Test
    void qwenSeparatesConnectionAndResolvesKeyForEveryLaunch() throws IOException {
        var profile = load(QWEN, "profile");
        assertThat(profile.settings("qwen").toString()).isEqualTo("{\"model\":{\"name\":\"first\"}}");
        var key = Files.writeString(root.resolve("key"), " ");
        assertThatThrownBy(() -> profile.apiKey("qwen")).hasMessageContaining("UNAVAILABLE");
        Files.writeString(key, "one");
        assertThat(profile.apiKey("qwen")).isEqualTo("one");
        Files.writeString(key, "two");
        assertThat(profile.apiKey("qwen")).isEqualTo("two");
        Files.delete(key);
        assertThatThrownBy(() -> profile.apiKey("qwen")).hasMessageContaining("UNAVAILABLE");
        var outside = Files.createTempFile("external-test", ".txt");
        try {
            Files.createSymbolicLink(key, Files.writeString(outside, "outside"));
            assertThatThrownBy(() -> profile.apiKey("qwen")).hasMessageContaining("UNAVAILABLE");
        } finally {
            Files.delete(outside);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"settings:", "selectedType: anthropic", "name: first", "id: first",
            "baseUrl: https://example.org, envKey: OPENAI_API_KEY", "envKey: OPENAI_API_KEY", "apiKeyFile"})
    void rejectsIncompleteQwen(String field) {
        String yaml = field.equals("settings:") ? QWEN.substring(0, QWEN.indexOf(field))
                : QWEN.replace(field, "unknown");
        assertThatThrownBy(() -> load(yaml, "profile")).hasMessageContaining("qwen");
    }

    @Test
    void rejectsQwenConnectionOverrides() {
        for (String yaml : java.util.List.of(QWEN.replace("anthropic}", "anthropic, apiKey: marker}"),
                QWEN.replace("settings:", "settings:\n    env: {NODE_TLS_REJECT_UNAUTHORIZED: '0'}"),
                QWEN.replace("name: first, baseUrl: https://example.org",
                        "name: first, baseUrl: https://other.example.org"),
                QWEN.replace("OPENAI_API_KEY", "OTHER"), QWEN.replace("apiKeyFile", "settingsFile"),
                QWEN.replace("qwen:", "gigacode:"))) {
            assertThatThrownBy(() -> load(yaml, "profile")).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageNotContaining("marker");
        }
    }

    private AgentProfile load(String yaml, String mode) throws IOException {
        return AgentProfileLoader.load(Files.writeString(root.resolve("profile.yaml"), yaml).toString(), mode, false);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "[]", "other: {}", "qwen: []", "qwen: {}\nqwen: {}", "qwen: {}\n---\ncodex: {}",
            "qwen: {settings: []}", "qwen: {settings: {}, settings: {}}", "claude: {unknown: true}",
            "codex: {auth: {type: settingsFile, file: key}}", "qwen: {auth: {type: settingsFile, file: ../key}}",
            "claude: {auth: {type: apiKeyFile, file: /tmp/key}}", "codex: {auth: {type: apiKeyFile, file: key, key: x}}"})
    void rejectsMalformedProfiles(String yaml) {
        assertThatThrownBy(() -> load(yaml, "profile")).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"auth", "api_key", "apiKeyHelper", "env", "envKey", "modelProviders", "baseURL",
            "host", "address", "apiBase", "customApiServer", "endpoint", "token", "security", "CODEX_HOME", "model_provider", "profile", "oauthToken", "credentials"})
    void rejectsNestedOverridesWithoutLeakingInput(String field) {
        String marker = UUID.randomUUID().toString();
        assertThatThrownBy(() -> load("claude: {settings: {nested: [{" + field + ": " + marker + "}]}}", "local"))
                .hasMessageContaining("claude").hasMessageNotContaining(marker).hasNoCause();
    }

    @ParameterizedTest
    @ValueSource(strings = {"env: {OPENAI_API_KEY: marker}", "approval: {}", "context: {}",
            "mcp_servers: {}", "mcp_servers.example: {}", "model_providers: {custom: {base_url: marker}}"})
    void rejectsLegacyCodexOverridesInTheOperatorProfile(String settings) {
        assertThatThrownBy(() -> load("codex: {settings: {" + settings + "}}", "local"))
                .hasMessage("AGENT_PROFILE_INVALID: codex").hasNoCause();
    }

    @Test
    void reportsOnlyAgentAndCodeForInvalidNativeConfig() {
        assertThatThrownBy(() -> load("codex: {settings: {approval: never}}", "local"))
                .hasMessage("AGENT_PROFILE_INVALID: codex").hasNoCause();
        assertThatThrownBy(() -> AgentProfileLoader.load("/", "profile", true))
                .hasMessage("AGENT_PROFILE_INVALID").hasNoCause();
    }

    @Test
    void localUsesOptionalSettingsAndRejectsAuth() throws IOException {
        var local = load("claude: {settings: {includeGitInstructions: true}}", "local");
        assertThat(local.settings("qwen")).isNull();
        local.settings("claude").removeAll();
        assertThat(local.settings("claude").path("includeGitInstructions").asBoolean()).isTrue();
        assertThatThrownBy(() -> load("claude: {auth: {type: apiKeyFile, file: key}}", "local"))
                .hasMessageContaining("claude");
    }

    @Test
    void readsOnlyTheSelectedProjectedFileOnEachLaunch() throws IOException {
        var version = Files.createDirectory(root.resolve("..v1"));
        Files.createSymbolicLink(root.resolve("..data"), version.getFileName());
        Files.createSymbolicLink(root.resolve("settings.json"), Path.of("..data/settings.json"));
        var source = version.resolve("settings.json");
        var profile = load("qwen: {auth: {type: settingsFile, file: settings.json}}\nclaude: {}", "profile");
        assertThatThrownBy(() -> profile.authFile("qwen")).hasMessageContaining("qwen");
        Files.writeString(source, "  ");
        assertThatThrownBy(() -> profile.authFile("qwen")).hasMessageContaining("qwen");
        Files.writeString(source, "{\"security\":{\"auth\":{\"apiKey\":\"" + UUID.randomUUID() + "\"}}}");
        assertThat(profile.authFile("qwen")).isEqualTo(source.toRealPath());
        assertThatThrownBy(() -> profile.authFile("claude")).hasMessageContaining("claude");
        assertThatThrownBy(() -> profile.authFile("codex")).hasMessageContaining("codex");
        Files.delete(source);
        assertThatThrownBy(() -> profile.authFile("qwen")).hasMessageContaining("qwen");
    }

    @Test
    void rejectsEscapesAndSanitizesParserFailures() throws IOException {
        var file = Files.createTempFile(root.getParent(), "outside-", ".txt");
        try {
            Files.createSymbolicLink(root.resolve("link"), file);
            var profile = load("codex: {auth: {type: apiKeyFile, file: link}}", "profile");
            Files.writeString(file, UUID.randomUUID().toString());
            assertThatThrownBy(() -> profile.authFile("codex")).hasMessageContaining("codex").hasNoCause();
            String marker = UUID.randomUUID().toString();
            assertThatThrownBy(() -> load("qwen: [" + marker, "local")).hasMessageNotContaining(marker).hasNoCause();
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
