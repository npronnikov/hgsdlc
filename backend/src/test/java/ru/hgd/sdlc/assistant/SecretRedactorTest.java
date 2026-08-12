package ru.hgd.sdlc.assistant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.assistant.service.SecretRedactor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecretRedactorTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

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
    void redactsGithubFineGrainedPat() {
        String pat = "github_pat_" + "b".repeat(82);
        String out = SecretRedactor.redact("env: " + pat);
        assertTrue(out.contains("[REDACTED:github_token]"), out);
        assertFalse(out.contains(pat), out);
    }

    @Test
    void redactsGitlabSlackGoogleStripeJwt() {
        // Real GitLab PATs use a HYPHEN prefix (glpat- + 20 chars); the underscore
        // form is not a real token and must not be what the test relies on.
        String glpat = "glpat-" + "c".repeat(20);
        String slack = "xoxb-" + "d".repeat(20);
        String google = "AIza" + "e".repeat(35);
        String stripe = "sk_live_" + "f".repeat(24);
        String jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ4In0.signaturepart";

        assertTrue(SecretRedactor.redact(glpat).contains("[REDACTED:gitlab_token]"));
        assertTrue(SecretRedactor.redact(slack).contains("[REDACTED:slack_token]"));
        assertTrue(SecretRedactor.redact(google).contains("[REDACTED:google_key]"));
        assertTrue(SecretRedactor.redact(stripe).contains("[REDACTED:stripe_key]"));
        assertTrue(SecretRedactor.redact(jwt).contains("[REDACTED:jwt]"));

        assertFalse(SecretRedactor.redact(glpat).contains(glpat));
        assertFalse(SecretRedactor.redact(jwt).contains("signaturepart"));
    }

    @Test
    void redactsGitlabLongerFormatToken() {
        // Newer/longer GitLab token formats (~34-38 chars after glpat-) must also be caught.
        String longer = "glpat-" + "c".repeat(34);
        String out = SecretRedactor.redact(longer);
        assertTrue(out.contains("[REDACTED:gitlab_token]"), out);
        assertFalse(out.contains("glpat-"));
    }

    @Test
    void redactsAwsAccessKey() {
        String out = SecretRedactor.redact("AKIA" + "A".repeat(16));
        assertEquals("[REDACTED:aws_key]", out);
    }

    @Test
    void redactsAwsKeyPairContiguousSecretHalf() {
        // An AWS access key id immediately followed by its 40-char secret access
        // key (e.g. a dumped credentials object): both halves must be consumed.
        String id = "AKIA" + "A".repeat(16);
        String secret = "aBcD012+/=".repeat(4); // exactly 40 base64-alphabet chars
        assertEquals(40, secret.length());
        String out = SecretRedactor.redact(id + secret);
        assertEquals("[REDACTED:aws_key]", out);
        assertFalse(out.contains(secret), "the 40-char secret half must be redacted: " + out);
    }

    @Test
    void redactsPasswordAssignment() {
        assertEquals("[REDACTED:password]", SecretRedactor.redact("password=secret"));
        assertEquals("[REDACTED:password]", SecretRedactor.redact("PWD: hunter2"));
        assertEquals("[REDACTED:password]", SecretRedactor.redact("passwd: p@ss"));
    }

    @Test
    void redactsGeneralizedCredentialAssignment() {
        assertEquals("[REDACTED:password]", SecretRedactor.redact("api_key=abc123"));
        assertEquals("[REDACTED:password]", SecretRedactor.redact("auth_token: tok"));
        assertEquals("[REDACTED:password]", SecretRedactor.redact("client_secret=xyz"));
        assertEquals("[REDACTED:password]", SecretRedactor.redact("webhook_secret: whsec"));
        assertEquals("[REDACTED:password]", SecretRedactor.redact("scm_token=tok"));
        assertEquals("[REDACTED:password]", SecretRedactor.redact("private_key: data"));
        assertEquals("[REDACTED:password]", SecretRedactor.redact("connection_string=Host=..."));
    }

    @Test
    void redactsEnvStyleSecretBinding() {
        assertEquals("[REDACTED:env_secret]", SecretRedactor.redact("SECRET_KEY=abc123"));
        assertEquals("[REDACTED:env_secret]", SecretRedactor.redact("PASSWORD_KEY=abc"));
        assertEquals("[REDACTED:env_secret]", SecretRedactor.redact("TOKEN_KEY=abc"));
    }

    @Test
    void doesNotRedactBareKeywordWithoutValue() {
        // A field name with no trailing := value must survive (false-positive guard).
        String prose = "set the password field, then the api_key label";
        assertEquals(prose, SecretRedactor.redact(prose));
        // The word "Authorization" in prose must not be eaten (no colon+value).
        assertEquals("see Authorization section", SecretRedactor.redact("see Authorization section"));
    }

    @Test
    void pemConsumedBeforeScalarPatternsCanNibbleItsBody() {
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
                + "github_pat_" + "z".repeat(82) + "\n"
                + "xoxb-" + "d".repeat(20) + "\n"
                + "AIza" + "e".repeat(35) + "\n"
                + "sk_live_" + "f".repeat(24) + "\n"
                + "password=hunter2\n"
                + "api_key=something\n"
                + "SECRET_KEY=envval\n"
                + "-----BEGIN PRIVATE KEY-----\nBODY\n-----END PRIVATE KEY-----";
        String once = SecretRedactor.redact(dirty);
        String twice = SecretRedactor.redact(once);
        assertNotEquals(dirty, once);
        assertEquals(once, twice);
    }

    // -------------------- redactJson: tree-walk, preserves JSON validity --------------------

    @Test
    void redactJsonRedactsStringValuesAndKeepsJsonValid() throws Exception {
        String json = "{\"note\":\"token=sk-ant-abcdefghijklmnopqrstuvwxyz\",\"ok\":true,\"n\":3}";
        String redacted = SecretRedactor.redactJson(json);

        // still valid JSON
        JsonNode node = MAPPER.readTree(redacted);
        assertTrue(node.path("ok").isBoolean());
        assertEquals(3, node.path("n").asInt());
        // secret inside the value redacted
        assertTrue(node.path("note").asText().contains("[REDACTED:api_key]"));
        assertFalse(redacted.contains("sk-ant-abcdef"));
    }

    @Test
    void redactJsonDoesNotBreakStructureWhenValueContainsBraces() throws Exception {
        // The greedy \S+ assignment pattern would eat the closing quote/brace if
        // applied to serialized JSON. Tree-walk redacts the isolated value, so the
        // document stays valid and the structure after the value is intact.
        String json = "{\"a\":\"secret=abc\",\"b\":{\"c\":1},\"list\":[\"x\"]}";
        String redacted = SecretRedactor.redactJson(json);
        JsonNode node = MAPPER.readTree(redacted);
        assertEquals("[REDACTED:password]", node.path("a").asText());
        assertEquals(1, node.path("b").path("c").asInt());
        assertEquals("x", node.path("list").get(0).asText());
    }

    @Test
    void redactJsonRecursesIntoNestedObjectsAndArrays() throws Exception {
        String json = "{\"outer\":{\"inner\":\"password=hunter2\"},\"arr\":[\"Bearer leaktok\"]}";
        String redacted = SecretRedactor.redactJson(json);
        JsonNode node = MAPPER.readTree(redacted);
        assertEquals("[REDACTED:password]", node.path("outer").path("inner").asText());
        assertEquals("[REDACTED:auth_header]", node.path("arr").get(0).asText());
    }

    @Test
    void redactJsonFallsBackToRedactOnNonJson() {
        // Non-JSON still gets plain redaction so a secret never leaks.
        String out = SecretRedactor.redactJson("not json, password=secret trailing");
        assertTrue(out.contains("[REDACTED:password]"));
        assertFalse(out.contains("secret trailing"));
    }

    @Test
    void redactJsonIsIdempotent() {
        String json = "{\"x\":\"sk-ant-abcdefghijklmnopqrstuvwxyz\"}";
        String once = SecretRedactor.redactJson(json);
        String twice = SecretRedactor.redactJson(once);
        assertEquals(once, twice);
    }
}
