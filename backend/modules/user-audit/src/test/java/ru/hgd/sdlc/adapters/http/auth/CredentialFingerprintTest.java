package ru.hgd.sdlc.adapters.http.auth;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.JournalFingerprint;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CredentialFingerprintTest {

    @Test
    void fingerprintsAreShortHexDigestsThatRecognizeTheSameValueAgain() {
        assertThat(CredentialFingerprint.token("value")).hasSize(16).matches("[0-9a-f]{16}");
        assertThat(CredentialFingerprint.key("value")).hasSize(12).matches("[0-9a-f]{12}");
        assertThat(CredentialFingerprint.token("value")).isEqualTo(CredentialFingerprint.token("value"));
        assertThat(CredentialFingerprint.token("value")).isNotEqualTo(CredentialFingerprint.token("value2"));
        // от значения не остаётся ничего узнаваемого
        assertThat(CredentialFingerprint.token("hunter2-hunter2-hunter2")).doesNotContain("hunter");
    }

    @Test
    void agentDigestIsStableAndEmptyForNoAgent() {
        assertThat(CredentialFingerprint.agent("ci/1.0")).isEqualTo(CredentialFingerprint.agent("ci/1.0")).hasSize(12);
        assertThat(CredentialFingerprint.agent(null)).isEqualTo("-");
        assertThat(CredentialFingerprint.agent("  ")).isEqualTo("-");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "/api/external/v1/runs/11111111-1111-1111-1111-111111111111/cancel|/api/external/v1/runs/{id}/cancel",
            "/api/external/v1/runs/launch|/api/external/v1/runs/launch",
            "/api/runs/42/log|/api/runs/{id}/log",
            "/api/projects|/api/projects",
            "/api/v2/items|/api/v2/items",
            "/|/",
            "null|/"
    })
    void routeShapeReplacesIdentifiersAndKeepsTheSections(String path, String shape) {
        assertThat(CredentialFingerprint.routeShape("null".equals(path) ? null : path)).isEqualTo(shape);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Jwt expired at 2026-12-22T00:00:00Z|token_expired",
            "Jwt used before 2026-12-22T00:00:00Z|token_expired",
            "The iss claim is not valid|issuer_mismatch",
            "The iss claim is not present|issuer_mismatch",
            "The aud claim is missing or does not contain 'platform'|audience_mismatch",
            "Token lifetime exceeds the configured maximum|lifetime_exceeded",
            "Signed JWT rejected: Another algorithm expected, or no matching key(s) found|invalid_signature",
            "Invalid JWT serialization: Missing dot delimiter(s)|malformed_token",
            "something unexpected|"
    })
    void decoderTextIsClassifiedByStableCodes(String description, String code) {
        JwtRejection rejection = JwtRejection.byDescription(description);

        if (code == null) {
            // незнакомый текст причины кода не называет: общий отказ ставит вызывающий
            assertThat(rejection).isNull();
            return;
        }
        assertThat(rejection.code()).isEqualTo(code);
        // текст отказа постоянный: знаки самого токена в журнал не попадают
        assertThat(rejection.message()).startsWith("Provider token rejected").doesNotContain("2026-12-22").doesNotContain("platform");
    }

    @Test
    void claimPresenceReportsFactsOfAnUnverifiedPayloadOnly() {
        String token = "header." + base64("{\"iss\":\"https://idp\",\"sub\":\"u1\"}") + ".signature";

        assertThat(JwtRejection.claimPresence(token)).containsEntry("has_issuer", true).containsEntry("has_subject", true);
        assertThat(JwtRejection.claimPresence("header." + base64("{\"iss\":\"https://idp\"}") + ".signature"))
                .containsEntry("has_issuer", true).containsEntry("has_subject", false);
        assertThat(JwtRejection.claimPresence("header." + base64("{\"sub\":null}") + ".signature"))
                .containsEntry("has_subject", false);
    }

    @Test
    void unreadableOrHugePayloadsGiveNoFacts() {
        assertThat(JwtRejection.claimPresence("a.b.c")).isEmpty();
        assertThat(JwtRejection.claimPresence("header.%%%.signature")).isEmpty();
        assertThat(JwtRejection.claimPresence("header." + base64("[1,2,3]") + ".signature")).isEmpty();
        assertThat(JwtRejection.claimPresence("no-dots")).isEmpty();
        assertThat(JwtRejection.claimPresence("x." + "a".repeat(20_000) + ".y")).isEmpty();
        assertThat(JwtRejection.claimPresence(null)).isEmpty();
        // значение claims в факты не попадает — только их наличие
        assertThat(JwtRejection.claimPresence("header." + base64("{\"iss\":\"canary-value\"}") + ".signature").toString())
                .doesNotContain("canary-value");
    }

    private static String base64(String json) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    /** Отпечаток — с ключом процесса: один и тот же для одного значения, другой у другого значения и другого назначения. */
    @Test
    void fingerprintsAreKeyedWithTheProcessKey() throws Exception {
        JournalFingerprint fingerprints = JournalFingerprint.processLocal();
        String first = fingerprints.hex("purpose", "presented-secret", 12);

        assertThat(first).isEqualTo(fingerprints.hex("purpose", "presented-secret", 12)).matches("[0-9a-f]{12}")
                .isNotEqualTo(fingerprints.hex("purpose", "another-secret", 12));
        // назначение отличает отпечатки одного значения у разных видов
        assertThat(first).isNotEqualTo(fingerprints.hex("other", "presented-secret", 12));
        // перебор по записи ничего не подтверждает: отпечаток — не дайджест значения, какой всякий пересчитает
        String presented = "hunter2-hunter2-hunter2-hunter2";
        String sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(presented.getBytes(StandardCharsets.UTF_8)));
        assertThat(fingerprints.hex("purpose", presented, 16)).isNotEqualTo(sha256.substring(0, 16));
    }

    /** Отпечаток субъекта — той же длины, что отпечаток токена, но другим назначением: одно значение даёт разные отпечатки. */
    @Test
    void subjectFingerprintIsSeparateFromTheTokenFingerprint() {
        assertThat(CredentialFingerprint.subject("subject-1")).hasSize(16).matches("[0-9a-f]{16}")
                .isEqualTo(CredentialFingerprint.subject("subject-1"))
                .isNotEqualTo(CredentialFingerprint.token("subject-1"));
    }
}
