package ru.hgd.sdlc.domain.shared.util;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SecretTextTest {
    @Test
    void masksEscapedQuotesAndPreservesLineBreaksAndTextAfterAValue() {
        var text = "password=\"test \\\"quoted\\\"\r\nsecond part\" done\r\nAuthorization: Token fake\n";
        assertThat(SecretText.redactOutput(text))
                .isEqualTo("[REDACTED:password]\r\n[REDACTED:password] done\r\n[REDACTED:password]\n");
        assertThat(SecretText.redact(text)).doesNotContain("test", "quoted", "second", "part", "fake").contains("done");
    }

    @Test
    void masksDoubledApostrophesInSingleQuotedYaml() {
        var text = "password: 'fake''tail' done";
        assertThat(SecretText.redact(text)).isEqualTo("[REDACTED:password] done");
        assertThat(SecretText.redactOutput(text)).isEqualTo("[REDACTED:password] done");
    }

    @Test
    void masksPlainYamlAndUrlUserInfoWithoutDroppingTheHost() {
        var mask = new SecretText.OutputMask();
        mask.text("password:\n");
        assertThat(mask.copy().text("  fake phrase tail\ndone")).isEqualTo("[REDACTED:password]\ndone");
        var text = "password: fake phrase tail\r\n  continued\nclone https://demo:fake@example.invalid/path";
        assertThat(SecretText.redactOutput(text))
                .isEqualTo("[REDACTED:password]\r\n[REDACTED:password]\nclone https://[REDACTED]@example.invalid/path");
    }

    @Test
    void masksLiteralAndFoldedYamlToTheNextUnindentedLine() {
        var text = "password: |-\n  test string\n  second line\napi_token: >\r\n  quoted\r\ndone";
        assertThat(SecretText.redactOutput(text)).doesNotContain("test", "second", "quoted").endsWith("\r\ndone");
    }

    @Test
    void masksAllCookiePairsAndFoldedHeadersIncludingPartialValues() {
        assertThat(SecretText.redactOutput("Cookie: a=b; x=\"foo\nEXAMPLE\"\nnext"))
                .doesNotContain("EXAMPLE").endsWith("next");
        assertThat(SecretText.redactOutput("Authorization:\n  -----BEGIN PRIVATE KEY-----\nEXAMPLE"))
                .doesNotContain("EXAMPLE");
        assertThat(SecretText.redactOutput("{\"nested\":\"{\\\"Cookie\\\":\\\"a=b; id=EXAMPLE\\\"}\"}\nnext"))
                .doesNotContain("EXAMPLE").endsWith("next");
        assertThat(SecretText.redactOutput("Cookie:\n\t-----BEGIN PRIVATE KEY-----\nEXAMPLE\n-----END PRIVATE KEY-----\nnext"))
                .doesNotContain("EXAMPLE").endsWith("next");
        var mask = new SecretText.OutputMask();
        assertThat(mask.text("Cookie: pref=en; JSESSIONID=EXAMPLE\n  more=EXAMPLE\r\nAuthorization:\r\n"))
                .isEqualTo("[REDACTED:password]\n" + "[REDACTED:password]\r\n".repeat(2));
        assertThat(mask.copy().text("  Bearer EXAMPLE")).isEqualTo("[REDACTED:password]");
        assertThat(mask.text("  Bearer EXAMPLE\nnext")).isEqualTo("[REDACTED:password]\nnext");
        assertThat(SecretText.redactOutput("{\"Cookie\": \"x=y; id=EXAMPLE\"}")).doesNotContain("EXAMPLE");
    }

    @Test
    void masksNestedHeadersAndSeparateSchemeAndCredentialAcrossChunks() {
        for (String prefix : new String[]{"Authorization: Bearer", "Authorization:\n  Basic",
                "header: Authorization: Bearer", "Cookie: a=b;", "header: Cookie:"}) {
            var mask = new SecretText.OutputMask();
            mask.text(prefix + "\n");
            assertThat(mask.copy().text("EXAMPLE")).doesNotContain("EXAMPLE");
            assertThat(mask.text("EXAMPLE\nOk")).doesNotContain("EXAMPLE").endsWith("Ok");
        }
        for (String value : new String[]{"header: Authorization: Basic EXAMPLE", "header: Cookie: a=A; b=EXAMPLE",
                "{\\\"token\\\":\\\"EXAMPLE\\\"}", "{\\\"password\\\":\\\"EXAMPLE"}) {
            assertThat(SecretText.redactOutput(value + "\nOk")).doesNotContain("EXAMPLE").endsWith("Ok");
        }
    }

    @Test
    void doesNotAddLinesToAnUnfinishedPrivateKeyBlock() {
        var text = "-----BEGIN PRIVATE KEY-----\r\nfake\r\n";
        assertThat(SecretText.redactOutput(text)).isEqualTo("[REDACTED:private_key]\r\n".repeat(2));
    }
}
