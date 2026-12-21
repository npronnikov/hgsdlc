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
    private final ActivityDetailsSanitizer sanitizer = new DefaultActivityDetailsSanitizer(objectMapper);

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

        assertThat(json.get("long").asText()).hasSize(DefaultActivityDetailsSanitizer.MAX_STRING_LENGTH);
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
    void jsonAsStringMasksOnlySecretKeysAndKeepsTheOtherOnesReadable() throws Exception {
        String settings = "{\"token\": \"glpat-secret-value\", \"password\": \"hunter2\", \"model\": \"qwen\","
                + "\"url\": \"https://host/\", \"max_tokens\": 4096, \"note\": \"keep me readable\"}";

        JsonNode masked = objectMapper.readTree(sanitizer.sanitizeValue(settings));

        assertThat(masked.get("token").asText()).isEqualTo("[redacted]");
        assertThat(masked.get("password").asText()).isEqualTo("[redacted]");
        // несекретные соседи не пропадают за секретом: событие остаётся читаемым
        assertThat(masked.get("model").asText()).isEqualTo("qwen");
        assertThat(masked.get("url").asText()).isEqualTo("https://host/");
        assertThat(masked.get("max_tokens").asInt()).isEqualTo(4096);
        assertThat(masked.get("note").asText()).isEqualTo("keep me readable");
    }

    @Test
    void jsonInsideFreeTextIsMaskedByKeyLikeAnObject() {
        String description = "v2 project. json={\"api_token\": \"V2Cjson\", \"token\": \"V2Cjsontok\"}"
                + " sep={\"x-api-key\": \"V2Cxapikey\", \"private-key\": \"V2Cprivkey\"}"
                + " str={\"token\": \"V2Cstrtok\", \"password\": \"V2Cstrpw\"} done";

        String masked = sanitizer.sanitizeValue(description);

        // секретные ключи маскируются поимённо, текст между фрагментами JSON остаётся буква в букву
        assertThat(masked).isEqualTo("v2 project. json={\"api_token\":\"[redacted]\",\"token\":\"[redacted]\"}"
                + " sep={\"x-api-key\":\"[redacted]\",\"private-key\":\"[redacted]\"}"
                + " str={\"token\":\"[redacted]\",\"password\":\"[redacted]\"} done");
    }

    @Test
    void quotedSecretKeysAreMaskedEvenWithoutAnObjectAround() {
        String fragments = "\"x-api-key\": \"V2Cm21\", \"token\": \"V2Cm23\", \"passphrase\": \"V2Cm25\","
                + "\"credential\": \"V2Cm29\", \"authorization\": \"V2Cm30\", \"cookie\": \"V2Cm31\","
                + "\"certificate_key\": \"V2Cm34\", \"github_token\": \"V2Cm37\", \"model\": \"gpt-4\"";

        String masked = sanitizer.sanitizeValue(fragments);

        assertThat(masked).doesNotContain("V2Cm")
                .contains("\"token\": [redacted]").contains("\"passphrase\": [redacted]")
                .contains("\"cookie\": [redacted]").contains("\"certificate_key\": [redacted]")
                // не секретный ключ не трогается
                .contains("\"model\": \"gpt-4\"");
    }

    @Test
    void credentialShapedPlainValuesAreMaskedWhilePlainOnesStayReadable() throws Exception {
        Map<String, Object> shaped = Map.of("name", "X-Note", "value", Map.of("kind", "PLAIN", "value", "pw=hunter2 phrase"));
        Map<String, Object> quoted = Map.of("name", "X-Quoted", "value", Map.of("kind", "PLAIN", "value", "pw=\"hunter2 phrase\""));
        Map<String, Object> token = Map.of("name", "ENV", "value", Map.of("kind", "PLAIN", "value", "tok=opaque-token-value"));
        Map<String, Object> plain = Map.of("name", "X-Trace", "value", Map.of("kind", "PLAIN", "value", "on"));
        Map<String, Object> config = Map.of("headers", List.of(shaped, quoted, plain), "environment", List.of(token));

        JsonNode created = objectMapper.readTree(sanitizer.toJson(Map.of("created", Map.of("config", config))));
        JsonNode changes = objectMapper.readTree(sanitizer.toJson(Map.of("changes", Map.of("config", config))));

        // вид значения важнее заявленного уровня доступа: назначение по имени секрета маскируется и у PLAIN
        assertThat(created.at("/created/config/headers/0/value/value").asText()).isEqualTo("[redacted] phrase");
        assertThat(created.at("/created/config/headers/1/value/value").asText()).isEqualTo("[redacted]");
        assertThat(created.at("/created/config/environment/0/value/value").asText()).isEqualTo("[redacted]");
        assertThat(created.toString()).doesNotContain("hunter2").doesNotContain("opaque-token-value");
        // действительно открытые значения читаются
        assertThat(created.at("/created/config/headers/2/value/value").asText()).isEqualTo("on");
        assertThat(changes.at("/changes/config/headers/2/value/value").asText()).isEqualTo("on");
    }

    @Test
    void numericSettingsUnderCounterLikeNamesKeepTheirDiff() throws Exception {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("runtime.assistant_staleness_margin_tokens", Map.of("old", "130000", "new", "130001"));
        details.put("runtime.assistant_chars_per_token", Map.of("old", "3", "new", "4"));
        details.put("runtime.max_tokens", 4096);
        details.put("token_set", Map.of("old", true, "new", false));

        JsonNode json = objectMapper.readTree(sanitizer.toJson(details));

        assertThat(json.at("/runtime.assistant_staleness_margin_tokens/old").asText()).isEqualTo("130000");
        assertThat(json.at("/runtime.assistant_staleness_margin_tokens/new").asText()).isEqualTo("130001");
        assertThat(json.at("/runtime.assistant_chars_per_token/new").asText()).isEqualTo("4");
        assertThat(json.at("/runtime.max_tokens").asInt()).isEqualTo(4096);
        assertThat(json.at("/token_set/old").asBoolean()).isTrue();
        assertThat(json.at("/token_set/new").asBoolean()).isFalse();
    }

    @Test
    void settingsNamedAfterTokensAreSecretOnlyWhenTheirValueIsNotANumberOrFlag() {
        assertThat(sanitizer.isSecretValue("runtime.assistant_staleness_margin_tokens", "130000", "130001")).isFalse();
        assertThat(sanitizer.isSecretValue("runtime.assistant_chars_per_token", "3", "4")).isFalse();
        assertThat(sanitizer.isSecretValue("runtime.max_tokens", null, "4096")).isFalse();
        // строка, похожая на секрет, под тем же именем маскируется
        assertThat(sanitizer.isSecretValue("runtime.assistant_staleness_margin_tokens", "glpat-secret", "130001")).isTrue();
        assertThat(sanitizer.isSecretValue("runtime.git.token", "old-secret", "new-secret")).isTrue();
        assertThat(sanitizer.isSecretValue("runtime.model", "a", "b")).isFalse();
    }

    @Test
    void textWithTooManyJsonFragmentsIsMaskedByValuePatternsOnlyPastTheLimit() {
        String text = "{}".repeat(DefaultActivityDetailsSanitizer.MAX_JSON_ATTEMPTS + 5) + " \"token\": \"canary-token-value\"";

        String masked = sanitizer.sanitizeValue(text);

        // разбор ограничен, а ключи JSON в остальном тексте маскируются шаблоном
        assertThat(masked).startsWith("{}".repeat(DefaultActivityDetailsSanitizer.MAX_JSON_ATTEMPTS))
                .doesNotContain("canary-token-value");
    }

    @Test
    void secretAssignedUnderAPrefixedOrShortNameIsMasked() {
        // собственные имена платформы: токен колбэка адаптера, токен обновления, токен регистрации
        for (String name : List.of("callback_token", "refresh_token", "registration_token", "id_token", "session_token",
                "client_token", "runner_token", "upload_token", "github_token")) {
            assertThat(sanitizer.sanitizeValue("see " + name + "=CANARY-value and more")).as(name).isEqualTo("see [redacted] and more");
        }
        // общий редактор забирает присвоение вместе с именем — остаётся его sentinel
        assertThat(sanitizer.sanitizeValue("see x_api_key=CANARY-value and more")).isEqualTo("see x_[REDACTED:password] and more");
        // сокращённые записи и подпись общего доступа в адресе
        assertThat(sanitizer.sanitizeValue("key pk=CANARY-keytok_1 pw=CANARY-pw tok=CANARY-tok sig=CANARY-sig"))
                .isEqualTo("key [redacted] [redacted] [redacted] [redacted]");
        // подпись общего доступа в адресе — как всякое присвоение секрета, до конца значения
        assertThat(sanitizer.sanitizeValue("url=https://hooks.example/x?t=abc&sig=SIG-canary&se=2030-01-01&sv=2021"))
                .isEqualTo("url=https://hooks.example/x?t=abc&[redacted]");
        // счётчики и текст без разделителя — на месте
        assertThat(sanitizer.sanitizeValue("max_tokens=4096 input_tokens=12 token limit reached"))
                .isEqualTo("max_tokens=4096 input_tokens=12 token limit reached");
    }

    @Test
    void encodedSeparatorIsMaskedLikeAPlainOne() throws Exception {
        // как и у присвоения с обычным разделителем: общий редактор забирает имя вместе со значением
        assertThat(sanitizer.sanitizeValue("password%3DCANARY-pct")).isEqualTo("[REDACTED:password]");
        assertThat(sanitizer.sanitizeValue("refresh_token%3dCANARY-pct2 and more")).isEqualTo("[redacted] and more");
        assertThat(sanitizer.sanitizeValue("password&#61;CANARY-html")).isEqualTo("[REDACTED:password]");
        assertThat(sanitizer.sanitizeValue("clone https://user%3ACANARY-pwenc@github.example/o/r.git failed"))
                .isEqualTo("clone https://user:[redacted]@github.example/o/r.git failed");
        // закодированный @ внутри пароля не кончит пароль, в его конце — кончит
        assertThat(sanitizer.sanitizeValue("https://user:p%40ss@host.example/x")).isEqualTo("https://user:[redacted]@host.example/x");
        assertThat(sanitizer.sanitizeValue("https://user:pw%40host.example/x")).isEqualTo("https://user:[redacted]@host.example/x");
        // закодированный знак без секрета текст не меняет
        assertThat(sanitizer.sanitizeValue("Illegal character in query at index 9: https://h.example/a%3Db?x=1%20y"))
                .isEqualTo("Illegal character in query at index 9: https://h.example/a%3Db?x=1%20y");
    }

    @Test
    void keyAndAuthAreSecretNamesOnlyAsAWholeFieldName() throws Exception {
        Map<String, Object> keys = new LinkedHashMap<>();
        for (String name : List.of("license_key", "signing_key", "encryption_key", "ssh_key", "access_key", "key",
                "bearer", "auth", "x-auth", "private.key", "headers.key", "licenseKey")) {
            keys.put(name, "CANARY-" + name);
        }
        for (String name : List.of("context_key", "changed_keys", "monkey", "key_replaced", "auth_method", "author",
                "kind")) {
            keys.put(name, "kept-" + name);
        }

        JsonNode json = objectMapper.readTree(sanitizer.toJson(keys));

        for (String name : List.of("license_key", "signing_key", "encryption_key", "ssh_key", "access_key", "key",
                "bearer", "auth", "x-auth", "private.key", "headers.key", "licenseKey")) {
            assertThat(json.path(name).asText()).as(name).isEqualTo("[redacted]");
        }
        // идентификатор, список имён и вид значения — не секрет
        for (String name : List.of("context_key", "changed_keys", "monkey", "key_replaced", "auth_method", "author",
                "kind")) {
            assertThat(json.path(name).asText()).as(name).isEqualTo("kept-" + name);
        }
        assertThat(json.toString()).doesNotContain("CANARY-");
    }

    @Test
    void authSectionIsReadByItsFieldsWhileAScalarUnderTheSameNameIsSecret() throws Exception {
        Map<String, Object> section = new LinkedHashMap<>();
        section.put("type", "BEARER");
        section.put("token", Map.of("kind", "PLAIN", "value", "CANARY-token"));

        // раздел входа {тип, токен} — контейнер: его поля судятся по своим именам
        assertThat(sanitizer.toJson(Map.of("auth", section)))
                .isEqualTo("{\"auth\":{\"type\":\"BEARER\",\"token\":\"[redacted]\"}}");
        assertThat(objectMapper.readTree(sanitizer.toJson(
                Map.of("config.connection.auth", Map.of("old", Map.of("type", "NONE"), "new", section)))))
                .isEqualTo(objectMapper.readTree("{\"config.connection.auth\":{\"old\":{\"type\":\"NONE\"},"
                        + "\"new\":{\"type\":\"BEARER\",\"token\":\"[redacted]\"}}}"));
        // скаляр под именем auth и разница скаляра — секрет
        assertThat(sanitizer.toJson(Map.of("auth", "Bearer CANARY-bearer"))).isEqualTo("{\"auth\":\"[redacted]\"}");
        assertThat(sanitizer.toJson(Map.of("headers.Authorization", "Bearer CANARY-bearer"))).isEqualTo("{\"headers.Authorization\":\"[redacted]\"}");
        assertThat(sanitizer.toJson(Map.of("auth", Map.of("old", "Basic CANARY-old", "new", "Bearer CANARY-new"))))
                .isEqualTo("{\"auth\":\"[redacted]\"}");
        assertThat(sanitizer.toJson(Map.of("key", Map.of("kind", "PLAIN", "value", "CANARY-key"))))
                .isEqualTo("{\"key\":\"[redacted]\"}");
    }

    @Test
    void keyAndAuthAreMaskedAsAssignmentsInFreeText() {
        assertThat(sanitizer.sanitizeValue("key=KEY-canary signing_key=SK-canary auth=AUTH-canary bearer=BEARER-canary"))
                .isEqualTo("[redacted] [redacted] [redacted] [redacted]");
        assertThat(sanitizer.sanitizeValue("bare \"key\": \"CANARY-key\" \"x-auth\": \"CANARY-xauth\" \"auth\": \"CANARY-auth\""
                + " \"licenseKey\": \"CANARY-license\" \"model\": \"gpt-4\" \"monkey\": \"CANARY-monkey\""))
                .isEqualTo("bare \"key\": [redacted] \"x-auth\": [redacted] \"auth\": [redacted]"
                        + " \"licenseKey\": [redacted] \"model\": \"gpt-4\" \"monkey\": \"CANARY-monkey\"");
    }

    @Test
    void certificateAndKeyBlocksAreJournaledAsAChangeFact() {
        String certificate = "-----BEGIN CERTIFICATE-----\nMIICanary\n-----END CERTIFICATE-----";
        // клиентский сертификат и публичный ключ — не секреты, а содержимое: журнал хранит факт замены
        assertThat(sanitizer.isSecretValue("catalog.git.certificate", "", certificate)).isTrue();
        assertThat(sanitizer.isSecretValue("catalog.git.ssh_public_key", "ssh-rsa CANARY public", "")).isFalse();
        assertThat(sanitizer.isSecretValue("catalog.git.ssh_public_key",
                "-----BEGIN OPENSSH PUBLIC KEY-----\nb3BlbnNzaCANARY\n-----END OPENSSH PRIVATE KEY-----", "")).isTrue();
        // обычный параметр — по-прежнему «было — стало»
        assertThat(sanitizer.isSecretValue("runtime.model", "a", "b")).isFalse();
    }

    @Test
    void largeJsonStoredAsAValueIsStillMaskedAsOneDocument() {
        String settings = "{\"token\": \"canary-token-value\", \"note\": \"" + "x".repeat(20_000)
                + "\", \"password\": \"canary-password-value\"}";

        String masked = sanitizer.sanitizeValue(settings);

        assertThat(masked).startsWith("{\"token\":\"[redacted]\",\"note\":\"xxxx");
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

    // идентификаторы показанных записей — до предела события просмотра целиком; прочие списки — как прежде
    @Test
    void shownIdsAreKeptWholeUpToTheirOwnLimit() {
        java.util.List<String> ids = new java.util.ArrayList<>();
        for (int i = 1; i <= DefaultActivityDetailsSanitizer.MAX_SHOWN_IDS; i++) {
            ids.add("row-" + i);
        }

        String shown = sanitizer.toJson(java.util.Map.of("shown_ids", ids));
        String other = sanitizer.toJson(java.util.Map.of("other", ids));

        assertThat(shown).doesNotContain("[truncated]").contains("row-" + DefaultActivityDetailsSanitizer.MAX_SHOWN_IDS + "\"");
        String named = sanitizer.toJson(java.util.Map.of("shown_lists", java.util.Map.of("workers", ids)));
        assertThat(named).doesNotContain("[truncated]").contains("row-" + DefaultActivityDetailsSanitizer.MAX_SHOWN_IDS + "\"");
        assertThat(other).contains("[truncated]").doesNotContain("row-" + (DefaultActivityDetailsSanitizer.MAX_LIST_ITEMS + 1) + "\"");
    }
}
