package ru.hgd.sdlc.assistant;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.assistant.service.SecretRedactor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecretRedactorTest {

    @Test
    void redactsPemPrivateKeyBlock() {
        String pem = "-----BEGIN PRIVATE KEY-----\n"
                + "MIIEvAIBADANBgkqhkiG9w0BAQEFAASCBKYwggSiAgEAAoIBAQDX...\n"
                + "-----END PRIVATE KEY-----";
        String out = SecretRedactor.redact(pem);
        assertEquals("[REDACTED:private_key]", out);
    }

    @Test
    void redactsAnthropicScalarKey() {
        String out = SecretRedactor.redact("key=sk-ant-api03-abcdefghijklmnopqrstuvwxyz");
        assertTrue(out.contains("[REDACTED:api_key]"), out);
        assertFalse(out.contains("sk-ant"), out);
    }

    @Test
    void redactsAuthorizationAndBearer() {
        String out = SecretRedactor.redact("Authorization: Bearer abc-123-xyz");
        assertEquals("[REDACTED:auth_header]", out);

        String out2 = SecretRedactor.redact("header: Bearer xyz789");
        assertEquals("[REDACTED:auth_header]", out2);
    }

    @Test
    void redactsGithubToken() {
        String token = "ghp_" + "a".repeat(36);
        String out = SecretRedactor.redact("token=" + token);
        assertTrue(out.contains("[REDACTED:github_token]"), out);
        assertFalse(out.contains(token), out);
    }

    @Test
    void redactsAwsAccessKey() {
        String out = SecretRedactor.redact("AKIA" + "A".repeat(16));
        assertEquals("[REDACTED:aws_key]", out);
    }

    @Test
    void redactsPasswordAssignment() {
        assertEquals("[REDACTED:password]", SecretRedactor.redact("password=secret"));
        assertEquals("[REDACTED:password]", SecretRedactor.redact("PWD: hunter2"));
        assertEquals("[REDACTED:password]", SecretRedactor.redact("passwd: p@ss"));
    }

    @Test
    void pemConsumedBeforeScalarPatternsCanNibbleItsBody() {
        // The PEM body deliberately contains a scalar sk- key. Because the PEM
        // pattern runs FIRST (DOTALL non-greedy), the whole block is consumed
        // and the inner sk- never reaches the scalar redactor.
        String pem = "-----BEGIN RSA PRIVATE KEY-----\n"
                + "sk-ant-api03-abcdefghijklmnopqrstuvwxyz\n"
                + "AKIA" + "A".repeat(16) + "\n"
                + "-----END RSA PRIVATE KEY-----";
        String out = SecretRedactor.redact(pem);
        assertEquals("[REDACTED:private_key]", out);
        assertFalse(out.contains("[REDACTED:api_key]"), "inner sk- must not be redacted separately: " + out);
        assertFalse(out.contains("[REDACTED:aws_key]"), "inner AKIA must not be redacted separately: " + out);
    }

    @Test
    void isIdempotentOnSecondPass() {
        String dirty = "Authorization: Bearer abc\n"
                + "key=sk-ant-api03-abcdefghijklmnopqrstuvwxyz\n"
                + "gho_" + "b".repeat(36) + "\n"
                + "AKIA" + "Z".repeat(16) + "\n"
                + "password=hunter2\n"
                + "-----BEGIN PRIVATE KEY-----\nBODY\n-----END PRIVATE KEY-----";
        String once = SecretRedactor.redact(dirty);
        String twice = SecretRedactor.redact(once);
        // First pass actually changed something (otherwise the test is vacuous).
        assertNotEquals(dirty, once);
        // Sentinels contain no trigger bytes -> second pass is a no-op.
        assertEquals(once, twice);
    }
}
