package ru.hgd.sdlc.application.useractivity.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ActivityDetailsSanitizerTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ActivityDetailsSanitizer sanitizer = new ActivityDetailsSanitizer(objectMapper);

    @Test
    void secretKeysAreRedactedByKeyNameWhateverTheValue() throws Exception {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("api_token", "glpat-9f3e-secret");
        details.put("password", "hunter2");
        details.put("client_secret", "s3cr3t");
        details.put("changed_keys", List.of("ai_timeout_seconds", "git.token"));

        JsonNode json = objectMapper.readTree(sanitizer.toJson(details));

        assertThat(json.get("api_token").asText()).isEqualTo("[redacted]");
        assertThat(json.get("password").asText()).isEqualTo("[redacted]");
        assertThat(json.get("client_secret").asText()).isEqualTo("[redacted]");
        // Список имён ключей — не секрет: по нему видно, что именно меняли
        assertThat(json.get("changed_keys")).hasSize(2);
    }

    @Test
    void secretLookingValuesAreRedactedInsideOrdinaryKeys() {
        String json = sanitizer.toJson(Map.of("value", "-----BEGIN PRIVATE KEY-----\nMIIEow\n-----END PRIVATE KEY-----"));

        assertThat(json).doesNotContain("MIIEow").contains("REDACTED");
    }

    @Test
    void secretKeyIsRedactedInsideNestedMapsAndLists() throws Exception {
        Map<String, Object> details = Map.of("outer", List.of(Map.of("nested", Map.of("authorization", "Bearer abc"))));

        JsonNode json = objectMapper.readTree(sanitizer.toJson(details));

        assertThat(json.toString()).doesNotContain("Bearer abc").contains("[redacted]");
    }

    @Test
    void longStringsAreCutAndNumbersKept() throws Exception {
        Map<String, Object> details = Map.of("long", "x".repeat(2000), "count", 42, "flag", true);

        JsonNode json = objectMapper.readTree(sanitizer.toJson(details));

        assertThat(json.get("long").asText()).hasSize(ActivityDetailsSanitizer.MAX_STRING_LENGTH);
        assertThat(json.get("count").asInt()).isEqualTo(42);
        assertThat(json.get("flag").asBoolean()).isTrue();
    }

    @Test
    void tokenCountersAndPresenceFlagsAreNotSecrets() throws Exception {
        Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("input_tokens", 120L);
        details.put("total_tokens", 345);
        details.put("usage", Map.of("cache_read_input_tokens", 10, "output_tokens", 5));
        details.put("token_set", true);
        details.put("token", "glpat-secret-value");
        details.put("api_key", "secret-value");
        details.put("has_token", Boolean.TRUE);
        details.put("token_value", "secret-value");
        details.put("token_count_label", "secret-value");

        JsonNode json = objectMapper.readTree(sanitizer.toJson(details));

        assertThat(json.toString()).doesNotContain("secret-value");
        assertThat(json.get("input_tokens").asLong()).isEqualTo(120L);
        assertThat(json.get("total_tokens").asInt()).isEqualTo(345);
        assertThat(json.get("usage").get("cache_read_input_tokens").asInt()).isEqualTo(10);
        assertThat(json.get("token_set").asBoolean()).isTrue();
        assertThat(json.get("has_token").asBoolean()).isTrue();
        assertThat(json.get("token").asText()).isEqualTo("[redacted]");
        assertThat(json.get("api_key").asText()).isEqualTo("[redacted]");
        assertThat(json.get("token_value").asText()).isEqualTo("[redacted]");
        assertThat(json.get("token_count_label").asText()).isEqualTo("[redacted]");
        // под видом счётчика может прийти только число или флаг
        assertThat(sanitizer.isSecretKey("input_tokens")).isTrue();
    }

    @Test
    void emptyDetailsGiveNoJson() {
        assertThat(sanitizer.toJson(null)).isNull();
        assertThat(sanitizer.toJson(Map.of())).isNull();
    }

    @Test
    void secretKeyDetectionCoversCredentialLikeNames() {
        assertThat(sanitizer.isSecretKey("git.token")).isTrue();
        assertThat(sanitizer.isSecretKey("PASSWORD_HASH")).isTrue();
        assertThat(sanitizer.isSecretKey("api_key")).isTrue();
        assertThat(sanitizer.isSecretKey("context_key")).isFalse();
        assertThat(sanitizer.isSecretKey("changed_keys")).isFalse();
        assertThat(sanitizer.isSecretKey("monkey")).isFalse();
    }

    @Test
    void freeTextMasksSecretsTheGeneralRedactorMisses() {
        // текст ошибки и причины отказа — тоже место, куда может попасть секрет
        assertThat(sanitizer.sanitizeValue("login failed, token=abc123 for user bob"))
                .isEqualTo("login failed, [redacted] for user bob");
        assertThat(sanitizer.sanitizeValue("clone https://git:hunter2@example.org/repo.git failed"))
                .isEqualTo("clone https://git:[redacted]@example.org/repo.git failed");
        // то, что ловит общий редактор ассистента, остаётся за его sentinel-ами
        assertThat(sanitizer.sanitizeValue("secret: s3cr3t; password=hunter2"))
                .doesNotContain("s3cr3t").doesNotContain("hunter2");
    }

    @Test
    void freeTextWithoutSecretsIsKeptAsIs() {
        String message = "Flow 'review' failed at node build: exit code 1, reason=timeout, error_code=node_failed";

        assertThat(sanitizer.sanitizeValue(message)).isEqualTo(message);
        Map<String, Object> details = Map.of("error_message", "token limit reached");
        assertThat(sanitizer.toJson(details)).contains("token limit reached");
    }

    @Test
    void secretKeyNameIsRecognisedWhateverTheSeparator() throws Exception {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("x-api-key", "hgd_live_123");
        details.put("private-key", "PEM");
        details.put("X-Auth.Token", "abc");
        details.put("x-request-id", "kept");

        JsonNode json = objectMapper.readTree(sanitizer.toJson(details));

        assertThat(json.get("x-api-key").asText()).isEqualTo("[redacted]");
        assertThat(json.get("private-key").asText()).isEqualTo("[redacted]");
        assertThat(json.get("X-Auth.Token").asText()).isEqualTo("[redacted]");
        assertThat(json.get("x-request-id").asText()).isEqualTo("kept");
    }

    @Test
    void jsonPassedAsAStringIsMaskedByKeyLikeAnObject() {
        String settings = "{\"tls\":{\"passphrase\":\"hunter2\",\"key_hash\":\"9f2c\"},"
                + "\"url\":\"https://host/\"}";

        String masked = sanitizer.sanitizeValue(settings);

        assertThat(masked).doesNotContain("hunter2").doesNotContain("9f2c").contains("https://host/")
                .contains("\"passphrase\":\"[redacted]\"").contains("\"key_hash\":\"[redacted]\"");
    }

    @Test
    void configurationOfServerStaysReadableInsideListsAndNestedObjects() throws Exception {
        Map<String, Object> header = Map.of("name", "X-Trace", "value", Map.of("kind", "PLAIN", "value", "on"));
        Map<String, Object> config = Map.of("connection", Map.of("auth", Map.of("type", "BEARER")),
                "headers", List.of(header, Map.of("name", "X-Other", "value", Map.of("kind", "PLAIN", "value", "off"))));

        JsonNode created = objectMapper.readTree(sanitizer.toJson(Map.of("created", Map.of("config", config))));
        JsonNode changes = objectMapper.readTree(sanitizer.toJson(Map.of("changes", Map.of("config", config))));

        assertThat(created.toString()).doesNotContain("[truncated]");
        assertThat(created.at("/created/config/connection/auth/type").asText()).isEqualTo("BEARER");
        assertThat(created.at("/created/config/headers/0/value/value").asText()).isEqualTo("on");
        // разница полей на уровень глубже состояния — тоже читается
        assertThat(changes.toString()).doesNotContain("[truncated]");
        assertThat(changes.at("/changes/config/headers/0/value/value").asText()).isEqualTo("on");
    }
}
