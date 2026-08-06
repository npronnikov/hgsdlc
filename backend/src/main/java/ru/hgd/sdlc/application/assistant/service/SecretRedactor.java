package ru.hgd.sdlc.application.assistant.service;

import java.util.regex.Pattern;

/**
 * Pure-static secret redactor applied to every free-text blob before it is
 * fenced into the prompt. Patterns are applied in the locked order so that a
 * PEM private-key block is consumed wholesale before the scalar key patterns
 * can nibble inside its base64 body.
 *
 * <p>Replacements are typed sentinels {@code [REDACTED:<kind>]} chosen to
 * contain no trigger bytes of any pattern, so a second pass is a no-op
 * (idempotent): no {@code sk-}, {@code Bearer}, {@code Authorization:},
 * {@code gh[pousr]_}, {@code AKIA}, and the bare-password pattern requires a
 * trailing {@code :}/{@code =} which none of the sentinels have.
 */
public final class SecretRedactor {
    private SecretRedactor() {}

    // 1. PEM private-key block (DOTALL, non-greedy) — FIRST.
    private static final Pattern PEM_PRIVATE_KEY = Pattern.compile(
            "-----BEGIN (?:RSA |EC |DSA |OPENSSH |PGP |ENCRYPTED )?PRIVATE KEY-----.*?"
                    + "-----END (?:RSA |EC |DSA |OPENSSH |PGP |ENCRYPTED )?PRIVATE KEY-----",
            Pattern.DOTALL);

    // 2. Anthropic-style scalar api key.
    private static final Pattern ANTHROPIC_KEY = Pattern.compile("sk-[A-Za-z0-9_-]{20,}");

    // 3. HTTP Authorization header / Bearer token. The credential must be
    //    consumed together with an optional scheme word (Bearer/Basic/...),
    //    otherwise "Authorization: Bearer <tok>" leaks the token: \S+ after the
    //    colon would stop at the space following the scheme. "header:" is
    //    treated as a keyword too (agent logs often echo headers that way).
    //    The [REDACTED:auth_header] sentinel contains no "header:" / "Bearer",
    //    so this stays idempotent.
    private static final Pattern AUTH_HEADER = Pattern.compile(
            "(?i)(Bearer\\s+\\S+|(?:Authorization|header)\\s*:\\s*(?:[A-Za-z]+\\s+)?\\S+)");

    // 4. GitHub token (pat/fine-grained/user/app/system/oauth/refresh).
    private static final Pattern GITHUB_TOKEN = Pattern.compile("gh[pousr]_[A-Za-z0-9]{36,}");

    // 5. AWS access key id.
    private static final Pattern AWS_KEY = Pattern.compile("AKIA[0-9A-Z]{16}");

    // 6. Bare password assignment.
    private static final Pattern PASSWORD = Pattern.compile(
            "(?i)(password|passwd|pwd)\\s*[:=]\\s*\\S+");

    public static String redact(String input) {
        if (input == null || input.isEmpty()) {
            return input;
        }
        String s = input;
        s = PEM_PRIVATE_KEY.matcher(s).replaceAll("[REDACTED:private_key]");
        s = ANTHROPIC_KEY.matcher(s).replaceAll("[REDACTED:api_key]");
        s = AUTH_HEADER.matcher(s).replaceAll("[REDACTED:auth_header]");
        s = GITHUB_TOKEN.matcher(s).replaceAll("[REDACTED:github_token]");
        s = AWS_KEY.matcher(s).replaceAll("[REDACTED:aws_key]");
        s = PASSWORD.matcher(s).replaceAll("[REDACTED:password]");
        return s;
    }
}
