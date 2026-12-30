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
              connection:
                baseUrl: https://gateway.example.org/anthropic/
                apiKeyFile: gateway.key
                defaultModel: GLM-5.2
            """;

    @ParameterizedTest
    @ValueSource(strings = {"qwen", "gigacode", "claude", "codex"})
    void loadsConnectionWithoutPublishingCredentials(String agent) throws IOException {
        var key = Files.writeString(root.resolve("gateway.key"), "test-only-a\n");
        var profile = load(QWEN.replace("qwen", agent) + "  settings: {model: probe}", "profile");
        assertThat(profile.apiKey(agent)).isEqualTo("test-only-a");
        assertThat(profile.settings(agent).toString()).isEqualTo("{\"model\":\"probe\"}");
        Files.writeString(key, "test-only-b");
        assertThat(profile.apiKey(agent)).isEqualTo("test-only-b");
        Files.delete(key);
        assertThatThrownBy(() -> profile.apiKey(agent)).hasMessageContaining("UNAVAILABLE");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "relative", "https://user:marker@example.org", "https://example.org/?key=marker",
            "http://example.org", "https://example.org#marker", "https://example.org:99999/v1"})
    void rejectsInvalidGatewayWithoutLoggingCredentials(String address) {
        assertThatThrownBy(() -> load(QWEN.replace("https://gateway.example.org/anthropic/", address), "profile"))
                .hasMessageContaining("AGENT_PROFILE_INVALID").hasMessageNotContaining("marker").hasNoCause();
    }

    @ParameterizedTest
    @ValueSource(strings = {"baseUrl", "defaultModel", "apiKeyFile"})
    void rejectsMissingFieldsAndSecretOverrides(String field) {
        assertThatThrownBy(() -> load(QWEN.replaceAll("(?m)^    " + field + ":.*$", ""), "profile"))
                .hasMessageContaining("qwen");
        assertThatThrownBy(() -> load(QWEN + "    apiKey: marker", "profile"))
                .hasMessageContaining("qwen").hasMessageNotContaining("marker");
    }

    @Test
    void rejectsLocalConnectionsAndInvalidFiles() throws IOException {
        assertThatThrownBy(() -> load(QWEN, "local")).hasMessageContaining("qwen");
        assertThatThrownBy(() -> load(QWEN.replace("gateway.key", "../key"), "profile")).hasMessageContaining("qwen");
        var key = Files.writeString(root.resolve("gateway.key"), " ");
        var profile = load(QWEN, "profile");
        assertThatThrownBy(() -> profile.apiKey("qwen")).hasMessageContaining("UNAVAILABLE");
        Files.writeString(key, "one\ntwo");
        assertThatThrownBy(() -> profile.apiKey("qwen")).hasMessageContaining("UNAVAILABLE");
        Files.writeString(root.resolve("bad.pem"), "marker");
        assertThatThrownBy(() -> load(QWEN + "    caFile: bad.pem", "profile"))
                .hasMessageContaining("qwen").hasMessageNotContaining("marker").hasNoCause();
    }

    private AgentProfile load(String yaml, String mode) throws IOException {
        return AgentProfileLoader.load(Files.writeString(root.resolve("profile.yaml"), yaml).toString(), mode, false);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "[]", "other: {}", "qwen: []", "qwen: {}\nqwen: {}", "qwen: {}\n---\ncodex: {}",
            "qwen: {settings: []}", "qwen: {settings: {}, settings: {}}", "claude: {unknown: true}",
            "codex: {auth: {type: apiKeyFile, file: key}}", "qwen: {auth: {type: settingsFile, file: key}}", "qwen: {auth: {type: settingsFile, file: ../key}}",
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
        var profile = load(QWEN.replace("gateway.key", "settings.json") + "claude: {}", "profile");
        assertThatThrownBy(() -> profile.apiKey("qwen")).hasMessageContaining("qwen");
        Files.writeString(source, "  ");
        assertThatThrownBy(() -> profile.apiKey("qwen")).hasMessageContaining("qwen");
        Files.writeString(source, "{\"security\":{\"auth\":{\"apiKey\":\"" + UUID.randomUUID() + "\"}}}");
        assertThat(profile.authFile("qwen")).isEqualTo(source.toRealPath());
        assertThatThrownBy(() -> profile.authFile("claude")).hasMessageContaining("claude");
        assertThatThrownBy(() -> profile.authFile("codex")).hasMessageContaining("codex");
        Files.delete(source);
        assertThatThrownBy(() -> profile.apiKey("qwen")).hasMessageContaining("qwen");
    }

    @Test
    void rejectsEscapesAndSanitizesParserFailures() throws IOException {
        var file = Files.createTempFile(root.getParent(), "outside-", ".txt");
        try {
            Files.createSymbolicLink(root.resolve("link"), file);
            var profile = load(QWEN.replace("gateway.key", "link").replace("qwen", "codex"), "profile");
            Files.writeString(file, UUID.randomUUID().toString());
            assertThatThrownBy(() -> profile.authFile("codex")).hasMessageContaining("codex").hasNoCause();
            String marker = UUID.randomUUID().toString();
            assertThatThrownBy(() -> load("qwen: [" + marker, "local")).hasMessageNotContaining(marker).hasNoCause();
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
