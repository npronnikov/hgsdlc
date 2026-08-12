package ru.hgd.sdlc.application.assistant.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;

import java.util.regex.Pattern;

// Patterns run in fixed order (PEM first); sentinels carry no trigger bytes so redact() is idempotent. Use redactJson for JSON.
public final class SecretRedactor {
    private SecretRedactor() {}

    private static final ObjectMapper MAPPER = new ObjectMapper();

    // 1. PEM private-key block (DOTALL, non-greedy) — FIRST.
    private static final Pattern PEM_PRIVATE_KEY = Pattern.compile(
            "-----BEGIN (?:RSA |EC |DSA |OPENSSH |PGP |ENCRYPTED )?PRIVATE KEY-----.*?"
                    + "-----END (?:RSA |EC |DSA |OPENSSH |PGP |ENCRYPTED )?PRIVATE KEY-----",
            Pattern.DOTALL);

    // 2. Anthropic-style scalar api key.
    private static final Pattern ANTHROPIC_KEY = Pattern.compile("sk-[A-Za-z0-9_-]{20,}");

    // 3. Stripe restricted/secret keys (prefix sk_, distinct from Anthropic sk-).
    private static final Pattern STRIPE_KEY = Pattern.compile("sk_(?:live|test)_[A-Za-z0-9]+");

    // 4. HTTP Authorization/Bearer: consume scheme word too, else "Authorization: Bearer <tok>" leaks the token.
    private static final Pattern AUTH_HEADER = Pattern.compile(
            "(?i)(Bearer\\s+\\S+|(?:Authorization|header)\\s*:\\s*(?:[A-Za-z]+\\s+)?\\S+)");

    // 5. GitHub token: legacy (pat/user/app/system/oauth/refresh) and fine-grained PAT.
    private static final Pattern GITHUB_TOKEN = Pattern.compile("gh[pousr]_[A-Za-z0-9]{36,}");
    private static final Pattern GITHUB_PAT = Pattern.compile("github_pat_[A-Za-z0-9_]{82}");

    // 6. GitLab/Slack/Google API keys. GitLab glpat- uses {20,} to also cover newer ~34-38 char formats.
    private static final Pattern GITLAB_TOKEN = Pattern.compile("glpat-[A-Za-z0-9_-]{20,}");
    private static final Pattern SLACK_TOKEN = Pattern.compile("xox[baprs]-[A-Za-z0-9-]{10,}");
    private static final Pattern GOOGLE_KEY = Pattern.compile("AIza[0-9A-Za-z_-]{35}");

    // 7. JWT: three base64url segments, the first two opening with eyJ ("{\"").
    private static final Pattern JWT = Pattern.compile(
            "eyJ[A-Za-z0-9_-]+\\.eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+");

    // 8. AWS key+secret pair (contiguous): must run BEFORE AWS_KEY so the longer match consumes the secret half.
    private static final Pattern AWS_KEY_PAIR = Pattern.compile("AKIA[0-9A-Z]{16}[A-Za-z0-9/+=]{40}");
    // 8b. AWS access key id alone; the secret half on a separate line is caught by ENV_SECRET/CREDENTIAL_ASSIGNMENT.
    private static final Pattern AWS_KEY = Pattern.compile("AKIA[0-9A-Z]{16}");

    // 9. Env-style secret binding: SECRET_KEY=, TOKEN_KEY=, PASSWORD_KEY=, etc.
    private static final Pattern ENV_SECRET = Pattern.compile(
            "(?i)\\b(SECRET|TOKEN|PASSWORD)_?KEY?\\s*=\\s*\\S+");

    // 10. Bare credential assignment (YAML/env). \S+ value is safe: NOT applied to serialized JSON (use redactJson).
    private static final Pattern CREDENTIAL_ASSIGNMENT = Pattern.compile(
            "(?i)(password|passwd|pwd|secret|api[_-]?key|auth[_-]?token|access[_-]?token|"
                    + "scm[_-]?token|webhook[_-]?secret|client[_-]?secret|private[_-]?key|"
                    + "connection[_-]?string)\\s*[:=]\\s*\\S+");

    public static String redact(String input) {
        if (input == null || input.isEmpty()) {
            return input;
        }
        String s = input;
        s = PEM_PRIVATE_KEY.matcher(s).replaceAll("[REDACTED:private_key]");
        s = ANTHROPIC_KEY.matcher(s).replaceAll("[REDACTED:api_key]");
        s = STRIPE_KEY.matcher(s).replaceAll("[REDACTED:stripe_key]");
        s = AUTH_HEADER.matcher(s).replaceAll("[REDACTED:auth_header]");
        s = GITHUB_TOKEN.matcher(s).replaceAll("[REDACTED:github_token]");
        s = GITHUB_PAT.matcher(s).replaceAll("[REDACTED:github_token]");
        s = GITLAB_TOKEN.matcher(s).replaceAll("[REDACTED:gitlab_token]");
        s = SLACK_TOKEN.matcher(s).replaceAll("[REDACTED:slack_token]");
        s = GOOGLE_KEY.matcher(s).replaceAll("[REDACTED:google_key]");
        s = JWT.matcher(s).replaceAll("[REDACTED:jwt]");
        s = AWS_KEY_PAIR.matcher(s).replaceAll("[REDACTED:aws_key]");
        s = AWS_KEY.matcher(s).replaceAll("[REDACTED:aws_key]");
        s = ENV_SECRET.matcher(s).replaceAll("[REDACTED:env_secret]");
        s = CREDENTIAL_ASSIGNMENT.matcher(s).replaceAll("[REDACTED:password]");
        return s;
    }

    // Tree-walk per leaf so greedy \S+ can't cross JSON structure; unparseable input falls back to redact() (never leak).
    public static String redactJson(String json) {
        if (json == null || json.isEmpty()) {
            return json;
        }
        try {
            JsonNode tree = MAPPER.readTree(json);
            if (tree == null || tree.isMissingNode()) {
                return redact(json);
            }
            return MAPPER.writeValueAsString(redactNode(tree));
        } catch (Exception ex) {
            return redact(json);
        }
    }

    private static JsonNode redactNode(JsonNode node) {
        if (node == null || node.isNull()) {
            return node;
        }
        if (node.isTextual()) {
            return TextNode.valueOf(redact(node.asText()));
        }
        if (node.isObject()) {
            ObjectNode obj = MAPPER.createObjectNode();
            node.fields().forEachRemaining(e -> obj.set(e.getKey(), redactNode(e.getValue())));
            return obj;
        }
        if (node.isArray()) {
            ArrayNode arr = MAPPER.createArrayNode();
            for (JsonNode element : node) {
                arr.add(redactNode(element));
            }
            return arr;
        }
        return node;
    }
}
