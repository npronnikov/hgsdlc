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
