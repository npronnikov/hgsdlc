package ru.hgd.sdlc.application.useractivity.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;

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

    // отпечаток и срок — сведения о токене, а не его значение: строка под таким именем остаётся читаемой
    @Test
    void tokenFactsAreNotRedactedThoughTheirNamesContainTheWordToken() throws Exception {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("token_fingerprint", "0123456789abcdef");
        details.put("key_fingerprint", "0123456789ab");
        details.put("token_expires_at", "2026-12-22T00:00:00Z");
        details.put("subject_fingerprint", "0123456789abcdef");
        details.put("has_token", true);
        // само значение под именем токена маскируется по-прежнему
        details.put("access_token", "eyJhbGciOiJSUzI1NiJ9.payload.signature");
        details.put("fingerprint", "plain-name-value-is-kept");

        JsonNode json = objectMapper.readTree(sanitizer.toJson(details));

        assertThat(json.get("token_fingerprint").asText()).isEqualTo("0123456789abcdef");
        assertThat(json.get("key_fingerprint").asText()).isEqualTo("0123456789ab");
        assertThat(json.get("token_expires_at").asText()).isEqualTo("2026-12-22T00:00:00Z");
        assertThat(json.get("subject_fingerprint").asText()).isEqualTo("0123456789abcdef");
        assertThat(json.get("access_token").asText()).isEqualTo("[redacted]");
        assertThat(sanitizer.isSecretKey("token_fingerprint")).isFalse();
        assertThat(sanitizer.isSecretKey("token_expires_at")).isFalse();
        assertThat(sanitizer.isSecretKey("access_token")).isTrue();
        assertThat(sanitizer.isSecretKey("token")).isTrue();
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

        assertThat(json.get("long").asText()).hasSize(AuditJournalDefaults.Sanitizer.MAX_STRING_LENGTH);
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
        String text = "{}".repeat(AuditJournalDefaults.Sanitizer.MAX_JSON_ATTEMPTS + 5) + " \"token\": \"canary-token-value\"";

        String masked = sanitizer.sanitizeValue(text);

        // разбор ограничен, а ключи JSON в остальном тексте маскируются шаблоном
        assertThat(masked).startsWith("{}".repeat(AuditJournalDefaults.Sanitizer.MAX_JSON_ATTEMPTS))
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
        for (int i = 1; i <= AuditJournalDefaults.Sanitizer.MAX_SHOWN_IDS; i++) {
            ids.add("row-" + i);
        }

        String shown = sanitizer.toJson(java.util.Map.of("shown_ids", ids));
        String other = sanitizer.toJson(java.util.Map.of("other", ids));

        assertThat(shown).doesNotContain("[truncated]").contains("row-" + AuditJournalDefaults.Sanitizer.MAX_SHOWN_IDS + "\"");
        String named = sanitizer.toJson(java.util.Map.of("shown_lists", java.util.Map.of("workers", ids)));
        assertThat(named).doesNotContain("[truncated]").contains("row-" + AuditJournalDefaults.Sanitizer.MAX_SHOWN_IDS + "\"");
        assertThat(other).contains("[truncated]").doesNotContain("row-" + (AuditJournalDefaults.Details.MAX_ITEMS + 1) + "\"");
    }

    // ключ доступа, имя которого — просто слово key: маскировка по суффиксу, кроме ключей-идентификаторов и публичного
    @Test
    void namesEndingInKeyAreSecretsUnlessTheyIdentify() throws Exception {
        for (String name : List.of("DEPLOY_KEY", "GPG_KEY", "MASTER_KEY", "gpg-key", "deploy.key", "deployKey",
                "headers.X-Client-Key", "config.environment.API_KEY")) {
            assertThat(sanitizer.isSecretKey(name)).as(name).isTrue();
        }
        for (String name : List.of("context_key", "sort_key", "idempotency_key", "changed_keys",
                "catalog.git.ssh_public_key", "monkey", "turkey", "key_replaced", "key_set", "auth_method")) {
            assertThat(sanitizer.isSecretKey(name)).as(name).isFalse();
        }
        // имя, под которым журнал скрыл бы значение по известному слову, остаётся секретом и с суффиксом
        assertThat(sanitizer.isSecretKey("secret_context_key")).isTrue();

        JsonNode json = objectMapper.readTree(sanitizer.toJson(Map.of("config.environment", Map.of(
                "DEPLOY_KEY", Map.of("kind", "PLAIN", "chars", 21),
                "REGION", Map.of("kind", "PLAIN", "chars", 2),
                "ssh_public_key", "ssh-rsa CANARY-public"))));

        assertThat(json.at("/config.environment/DEPLOY_KEY").asText()).isEqualTo("[redacted]");
        assertThat(json.at("/config.environment/REGION/chars").asInt()).isEqualTo(2);
        assertThat(json.at("/config.environment/ssh_public_key").asText()).isEqualTo("ssh-rsa CANARY-public");
    }

    // схема учётных данных без знака присваивания и ключ с сокращённым именем — в строке агента и заголовках
    @Test
    void credentialSchemesAndShortKeyAssignmentsInFreeTextAreMasked() throws Exception {
        assertThat(sanitizer.sanitizeValue("probe-agent pat=ABCDEFGHIJKLMNOPQRSTUVWXYZ123456"
                + " Token dummytokenvalue123456 Basic dXNlcjpwYXNz ghp_shortabc"))
                .isEqualTo("probe-agent [redacted] Token [redacted] Basic [redacted] ghp_shortabc");
        assertThat(sanitizer.sanitizeValue("see pat=\"abc def\" here")).isEqualTo("see [redacted] here");
        assertThat(objectMapper.readTree(sanitizer.toJson(Map.of("user_agent",
                "probe pat=CANARY-pat-value Token CANARY-token-value Basic CANARY-basic-value"))).get("user_agent").asText())
                .isEqualTo("probe [redacted] Token [redacted] Basic [redacted]");

        // слова речи схема не трогает: короткое слово или слово из одних строчных букв — не значение
        assertThat(sanitizer.sanitizeValue("token limit reached; Token authentication failed;"
                + " basic authentication required; Token 4096; pattern=xy; Path=/x"))
                .isEqualTo("token limit reached; Token authentication failed;"
                        + " basic authentication required; Token 4096; pattern=xy; Path=/x");
    }

    // секрет по слову-маркеру без знака присваивания: комментарий, причина отказа и текст ошибки приходят так,
    // как их написал человек, и журнал хранит их намеренно
    @Test
    void credentialAfterAMarkerWordWithoutASeparatorIsMasked() {
        assertThat(sanitizer.sanitizeValue("use PAT abcdef1234567890abcdef0123456789abcdef for the checkout"))
                .isEqualTo("use PAT [redacted] for the checkout");
        assertThat(sanitizer.sanitizeValue("private key 3082010a0282010100c19b is embedded"))
                .isEqualTo("private key [redacted] is embedded");
        assertThat(sanitizer.sanitizeValue("private_key 3082010a0282010100c19b is embedded"))
                .isEqualTo("private_key [redacted] is embedded");
        assertThat(sanitizer.sanitizeValue("password Tr0ub4dor&3 did not work; client_secret 8Q~abcDEF0123456789abcdefghi-JKLMN rejected"))
                .isEqualTo("password [redacted] did not work; client_secret [redacted] rejected");
        assertThat(sanitizer.sanitizeValue("api-key AKIAIOSFODNN7EXAMPLE is disabled; access token eyJhbGciOi.payload.sig expired"))
                .isEqualTo("api-key [redacted] is disabled; access token [redacted] expired");

        // слова речи после слова-маркера остаются: короткое слово, слово из одних строчных букв и подчёркиваний
        assertThat(sanitizer.sanitizeValue("the access token was rotated; api key is missing; secret validation_failed;"
                + " password_hash is stored; PAT pending since Tuesday"))
                .isEqualTo("the access token was rotated; api key is missing; secret validation_failed;"
                        + " password_hash is stored; PAT pending since Tuesday");
    }

    @Test
    void privateKeyBlockWithoutItsEndLineIsMaskedToTheEndOfTheText() {
        String cut = "-----BEGIN PRIVATE KEY-----\nMIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcwggSjAgEAAoIBAQC7\n";

        assertThat(sanitizer.sanitizeValue("value " + cut + "and the rest of the message")).isEqualTo("value [redacted]");
        assertThat(sanitizer.sanitizeValue("before " + cut)).isEqualTo("before [redacted]");
    }

    @Test
    void eventThatDoesNotFitFirstShortensStringsAndKeepsEveryKey() throws Exception {
        Map<String, Object> values = new LinkedHashMap<>();
        for (int i = 0; i < AuditJournalDefaults.Sanitizer.MAX_KEYS; i++) {
            values.put("NEUTRAL_" + i, Map.of("kind", "PLAIN", "value", "v".repeat(480)));
        }
        Map<String, Object> details = Map.of("created", Map.of("config", Map.of("environment", values)));

        JsonNode json = objectMapper.readTree(sanitizer.toJson(details));

        // целиком событие в предел не укладывается; с короче значениями — укладывается, не теряя ни одного ключа
        assertThat(values.size()).isEqualTo(AuditJournalDefaults.Sanitizer.MAX_KEYS);
        JsonNode environment = json.at("/created/config/environment");
        assertThat(environment.size()).isEqualTo(AuditJournalDefaults.Sanitizer.MAX_KEYS);
        assertThat(environment.path("NEUTRAL_0").path("value").asText())
                .hasSize(AuditJournalDefaults.Sanitizer.COMPACT_STRING_LENGTH);
        assertThat(json.path("_truncated").asBoolean()).isTrue();
        assertThat(json.path("_dropped_keys").asInt()).isZero();
        assertThat(sanitizer.toJson(details).length()).isLessThanOrEqualTo(AuditJournalDefaults.Sanitizer.MAX_JSON_LENGTH);
    }

    @Test
    void eventThatDoesNotFitEvenWithShortStringsYieldsRoutineKeysFirst() throws Exception {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("description", "d".repeat(480));
        details.put("key_replaced", true);
        Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("config.connection.host", oldNew("ci.example", "evil.example"));
        changes.put("config.connection.scheme", oldNew("https", "http"));
        changes.put("enabled", oldNew(true, false));
        changes.put("status", oldNew("ACTIVE", "DISABLED"));
        changes.put("name", oldNew("CI", "CI 2"));
        changes.put("description", oldNew("d".repeat(480), "e".repeat(480)));
        changes.put("repository_url.main", oldNew("https://a.example/x.git", "https://b.example/y.git"));
        changes.put("config.environment", bulk("NEUTRAL_", 480));
        changes.put("config.headers", bulk("X-", 480));
        changes.put("config.variables", bulk("V_", 480));
        details.put("changes", changes);
        details.put("before", Map.of("canonical_name", "srv", "description", "f".repeat(480),
                "config", Map.of("connection", Map.of("scheme", "https", "host", "ci.example"),
                        "environment", bulk("B_", 480), "headers", bulk("H-", 480), "variables", bulk("W_", 480))));

        String json = sanitizer.toJson(details);
        JsonNode reduced = objectMapper.readTree(json);

        assertThat(json.length()).isLessThanOrEqualTo(AuditJournalDefaults.Sanitizer.MAX_JSON_LENGTH);
        assertThat(reduced.path("_truncated").asBoolean()).isTrue();
        assertThat(reduced.path("_dropped_keys").asInt()).isGreaterThan(100);
        // описание уступает первым, рядом — масса конфигурации в снимке состояния; в разнице рядовые
        // перечни уступают с конца, и адрес остаётся, даже когда часть перечня уже ушла
        assertThat(reduced.path("changes").has("description")).isFalse();
        assertThat(reduced.path("before").has("description")).isFalse();
        assertThat(reduced.path("before").path("config").has("headers")).isFalse();
        assertThat(reduced.path("before").path("config").has("environment")).isFalse();
        assertThat(reduced.path("before").path("config").has("variables")).isFalse();
        assertThat(reduced.at("/before/config/connection/host").asText()).isEqualTo("ci.example");
        // перечни в разнице уступают с конца: последний по порядку — первым, и в нём же — последние значения
        JsonNode changed = reduced.path("changes");
        assertThat(changed.path("config.environment").size()).isEqualTo(AuditJournalDefaults.Sanitizer.MAX_KEYS);
        assertThat(changed.path("config.headers").size()).isEqualTo(AuditJournalDefaults.Sanitizer.MAX_KEYS);
        assertThat(changed.path("config.variables").size()).isLessThan(AuditJournalDefaults.Sanitizer.MAX_KEYS);
        assertThat(changed.path("config.variables").has("V_39")).isFalse();
        assertThat(changed.path("config.variables").has("V_0")).isTrue();
        // адрес, режим, статус, название, репозиторий и факт замены ключа остаются — при любой массе рядовых полей
        assertThat(reduced.at("/changes/config.connection.host/new").asText()).isEqualTo("evil.example");
        assertThat(reduced.at("/changes/config.connection.scheme/new").asText()).isEqualTo("http");
        assertThat(reduced.at("/changes/enabled/new").asBoolean()).isFalse();
        assertThat(reduced.at("/changes/status/new").asText()).isEqualTo("DISABLED");
        assertThat(reduced.at("/changes/name/new").asText()).isEqualTo("CI 2");
        assertThat(reduced.at("/changes/repository_url.main/new").asText()).isEqualTo("https://b.example/y.git");
        assertThat(reduced.path("key_replaced").asBoolean()).isTrue();
        assertThat(reduced.path("before").path("canonical_name").asText()).isEqualTo("srv");
        assertThat(reduced.path("_truncated").asBoolean()).isTrue();
    }

    @Test
    void deletionOfALargeEntityKeepsItsNameAndDestination() throws Exception {
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("canonical_name", "big-server");
        before.put("enabled", true);
        before.put("transport", "HTTP");
        before.put("description", "d".repeat(480));
        before.put("config", Map.of("connection", Map.of("scheme", "https", "host", "mcp.example",
                        "path_chars", 4, "has_query", false),
                "headers", bulk("X-", 480), "environment", bulk("E_", 480), "variables", bulk("V_", 480)));
        String json = sanitizer.toJson(Map.of("deleted", true, "before", before));

        JsonNode reduced = objectMapper.readTree(json);

        // прежде такое событие терялось целиком: удалённый сервер оставался безымянным идентификатором
        assertThat(json.length()).isLessThanOrEqualTo(AuditJournalDefaults.Sanitizer.MAX_JSON_LENGTH);
        assertThat(reduced.path("deleted").asBoolean()).isTrue();
        assertThat(reduced.at("/before/canonical_name").asText()).isEqualTo("big-server");
        assertThat(reduced.at("/before/enabled").asBoolean()).isTrue();
        assertThat(reduced.at("/before/transport").asText()).isEqualTo("HTTP");
        assertThat(reduced.at("/before/config/connection/host").asText()).isEqualTo("mcp.example");
        assertThat(reduced.at("/before/config/connection/scheme").asText()).isEqualTo("https");
        assertThat(reduced.path("_dropped_keys").asInt()).isPositive();
        assertThat(reduced.path("before").has("description")).isFalse();
    }

    @Test
    void eventThatFitsIsWrittenWholeWithoutMarks() throws Exception {
        JsonNode json = objectMapper.readTree(sanitizer.toJson(Map.of("changes",
                Map.of("host", oldNew("a.example", "b.example")), "key_replaced", true)));

        assertThat(json.path("changes").path("host").path("new").asText()).isEqualTo("b.example");
        assertThat(json.has("_truncated")).isFalse();
        assertThat(json.has("_dropped_keys")).isFalse();
    }

    private static Map<String, Object> bulk(String prefix, int chars) {
        Map<String, Object> bulk = new LinkedHashMap<>();
        for (int i = 0; i < AuditJournalDefaults.Sanitizer.MAX_KEYS; i++) {
            bulk.put(prefix + i, Map.of("kind", "PLAIN", "value", "x".repeat(chars)));
        }
        return bulk;
    }

    private static Map<String, Object> oldNew(Object old, Object value) {
        return Map.of("old", old, "new", value);
    }
}
