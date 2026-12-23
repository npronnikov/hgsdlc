package ru.hgd.sdlc.externalgate;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateRedactor;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ExternalGateRedactorTest {

    @Test
    void capKeepsOriginalSizeAndSha256Metadata() {
        String value = "x".repeat(10_000);
        String capped = ExternalGateRedactor.cap(value, 100);
        assertThat(capped).contains("…[truncated original_bytes=10000 sha256=");
        assertThat(capped).contains(ExternalGateRedactor.sha256Hex(value));
        assertThat(capped.getBytes(java.nio.charset.StandardCharsets.UTF_8).length).isLessThan(300);
        // без усечения — строка не тронута
        assertThat(ExternalGateRedactor.cap("short", 100)).isEqualTo("short");
    }

    @Test
    void redactsAuthorizationAndCallbackTokenHeaders() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Basic c3ZjOnNlY3JldA==");
        headers.put("X-HGSDLC-Callback-Token", "one-time-token");
        headers.put("location", "https://user:pass@example.com/queue/item/2/?token=private#fragment");
        headers.put("Content-Type", "application/x-www-form-urlencoded");

        Map<String, String> redacted = ExternalGateRedactor.redactHeaders(headers);

        assertThat(redacted.get("Authorization")).isEqualTo("<redacted>");
        assertThat(redacted.get("X-HGSDLC-Callback-Token")).isEqualTo("<redacted>");
        assertThat(redacted.get("location")).isEqualTo("https://example.com/queue/item/2/?<redacted>");
        assertThat(redacted.get("Content-Type")).isEqualTo("application/x-www-form-urlencoded");
    }

    @Test
    void redactsCallbackTokenInFormAndJsonBodies() {
        String form = "ENVIRONMENT=preview&HGSDLC_CALLBACK_TOKEN=abc123&HGSDLC_GATE_ID=g1";
        assertThat(ExternalGateRedactor.redactBody(form))
                .doesNotContain("abc123")
                .contains("HGSDLC_CALLBACK_TOKEN=<redacted>");

        String json = "{\"token\": \"super-secret-value-123\", \"result\": \"FAILURE\"}";
        assertThat(ExternalGateRedactor.redactBody(json)).doesNotContain("super-secret-value-123");
    }

    @Test
    void capsLongBodiesWithTruncationMarker() {
        String big = "x".repeat(10_000);
        String capped = ExternalGateRedactor.cap(big, 100);
        assertThat(capped.length()).isLessThan(200);
        assertThat(capped).endsWith("]");
        assertThat(capped).contains("…[truncated original_bytes=10000 sha256=");
    }

    @Test
    void redactsCredentialKeysInJsonAndHeadersQuotedInBodies() {
        // JSON-ключи (адверсариал-раунд 6: secret_value ранее утекал)
        assertThat(ExternalGateRedactor.redactBody("{\"secret_value\": \"xyzsecret123\"}"))
                .doesNotContain("xyzsecret123");
        assertThat(ExternalGateRedactor.redactBody("{\"api_token\": \"xyzsecret123\"}"))
                .doesNotContain("xyzsecret123");
        assertThat(ExternalGateRedactor.redactBody("{\"password\": \"hunter2secret\"}"))
                .doesNotContain("hunter2secret");
        assertThat(ExternalGateRedactor.redactBody("{\"access_token\": \"eyJverylongtoken\"}"))
                .doesNotContain("eyJverylongtoken");
        // Короткие значения (<=4 символов) не трогаем — это не секреты, а флаги
        assertThat(ExternalGateRedactor.redactBody("{\"token\": \"abc\"}"))
                .contains("\"abc\"");
        // Заголовки, процитированные в теле (Jenkins-лог дублирует их)
        assertThat(ExternalGateRedactor.redactBody("Authorization: Bearer eyJabc123\nnext line"))
                .contains("Authorization: <redacted>")
                .doesNotContain("eyJabc123");
        assertThat(ExternalGateRedactor.redactBody("Jenkins-Crumb: crumb123"))
                .doesNotContain("crumb123");
        // Обычный текст без секретоподобных ключей не калечится
        assertThat(ExternalGateRedactor.redactBody("tests: 3 of 128 failed, class CheckoutContractTest"))
                .contains("CheckoutContractTest");
    }

    @Test
    void sha256HexAndTokenAreDeterministicAndRandom() {
        assertThat(ExternalGateRedactor.sha256Hex("value")).hasSize(64);
        assertThat(ExternalGateRedactor.randomToken())
                .isNotEqualTo(ExternalGateRedactor.randomToken());
    }
}
