package ru.hgd.sdlc.domain.shared.util;

import java.util.regex.Pattern;

/** Ordered, idempotent redaction for human-readable output. */
public final class SecretText {
    private SecretText() {}

    // 1. PEM private-key block (DOTALL, non-greedy) — FIRST.
    private static final Pattern PEM_PRIVATE_KEY = Pattern.compile(
            "-----BEGIN (?:RSA |EC |DSA |OPENSSH |PGP |ENCRYPTED )?PRIVATE KEY-----.*?"
                    + "-----END (?:RSA |EC |DSA |OPENSSH |PGP |ENCRYPTED )?PRIVATE KEY-----",
            Pattern.DOTALL);

    // 2. Anthropic-style scalar api key.
    private static final Pattern ANTHROPIC_KEY = Pattern.compile("sk-[A-Za-z0-9_-]{20,}");

    // 3. Stripe restricted/secret keys (prefix sk_, distinct from Anthropic sk-).
    private static final Pattern STRIPE_KEY = Pattern.compile("sk_(?:live|test)_[A-Za-z0-9]+");

    // Free-text assignments can span lines. Possessive repetition avoids recursive
    // backtracking on long values and lets an unterminated quote run to the end.
    private static final String VALUE = "(?:\"(?:[^\"\\\\]++|\\\\[\\s\\S])*+\"?|'(?:''|[^'\\\\]++|\\\\[\\s\\S])*+'?|\\S+)";
    // 4. HTTP Authorization/Bearer: consume scheme word too, else "Authorization: Bearer <tok>" leaks the token.
    private static final Pattern AUTH_HEADER = Pattern.compile(
            "(?i)(?:Bearer\\s+|(?:Authorization|header)\\s*:\\s*(?:[A-Za-z]+\\s+)?)" + VALUE);

    // 5. GitHub token: legacy (pat/user/app/system/oauth/refresh) and fine-grained PAT.
    private static final Pattern GITHUB_TOKEN = Pattern.compile("gh[pousr]_[A-Za-z0-9]{36,}");
    private static final Pattern GITHUB_PAT = Pattern.compile("github_pat_[A-Za-z0-9_]{82}");

    // 6. GitLab/Slack/Google API keys. GitLab glpat- uses {20,} to also cover newer ~34-38 char formats.
    private static final Pattern GITLAB_TOKEN = Pattern.compile("glpat-[A-Za-z0-9_-]{20,}");
    private static final Pattern SLACK_TOKEN = Pattern.compile("xox[baprs]-[A-Za-z0-9-]{10,}");
    private static final Pattern GOOGLE_KEY = Pattern.compile("AIza[0-9A-Za-z_-]{35}");

    // 6b. Platform SCM PAT (scm_providers.api_token): "...-PAT-..."/"..._PAT_..."-shaped tokens.
    // Runs AFTER GitHub patterns so github_pat_ keeps its own sentinel.
    private static final Pattern SCM_PAT_TOKEN = Pattern.compile(
            "(?i)\\b[A-Za-z0-9]+[-_]PAT[-_][A-Za-z0-9_.-]{15,}");

    // 7. JWT: three base64url segments, the first two opening with eyJ ("{\"").
    private static final Pattern JWT = Pattern.compile(
            "eyJ[A-Za-z0-9_-]+\\.eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+");

    // 8. AWS key+secret pair (contiguous): must run BEFORE AWS_KEY so the longer match consumes the secret half.
    private static final Pattern AWS_KEY_PAIR = Pattern.compile("AKIA[0-9A-Z]{16}[A-Za-z0-9/+=]{40}");
    // 8b. AWS access key id alone; the secret half on a separate line is caught by ENV_SECRET/CREDENTIAL_ASSIGNMENT.
    private static final Pattern AWS_KEY = Pattern.compile("AKIA[0-9A-Z]{16}");

    // 9. Env-style secret binding: SECRET_KEY=, TOKEN_KEY=, PASSWORD_KEY=, etc.
    private static final Pattern ENV_SECRET = Pattern.compile(
            "(?i)\\b(SECRET|TOKEN|PASSWORD)_?KEY?\\s*=\\s*" + VALUE);

    // 9b. Platform MCP secrets (mcp_server_secrets): agent-env bindings MCP_SECRET_<id>=<value>
    // (McpEnvironmentNameUtil); value format is arbitrary, so bind on the env name.
    private static final Pattern MCP_SECRET_BINDING = Pattern.compile(
            "(?i)\\bMCP_(?:SECRET|PREVIEW)_[0-9A-Za-z_]*\\s*[:=]\\s*" + VALUE);

    // 10. Bare credential assignment (YAML/env; the optional closing quote also catches
    // JSON-style keys dumped in free text, e.g. NODE_LOG stdout carrying {"api_token": "..."}) .
    // api_token/scm_pat/secret_value are the platform's own storage fields (scm_providers, mcp_server_secrets).
    private static final Pattern CREDENTIAL_ASSIGNMENT = Pattern.compile(
            "(?i)(password|passwd|pwd|secret|secret[_-]?value|api[_-]?key|api[_-]?token|"
                    + "auth[_-]?token|access[_-]?token|scm[_-]?token|scm[_-]?pat|"
                    + "webhook[_-]?secret|client[_-]?secret|private[_-]?key|"
                    + "connection[_-]?string)[\"']?\\s*[:=]\\s*" + VALUE);

    // Logs may contain quoted values across rendered lines, including partial PEM blocks.
    private static final String SENSITIVE_NAME = "(?:password|passwd|pwd|secret(?:[_-]?value)?|"
            + "(?:api|private|secret|password|token)[_-]?key|token|scm[_-]?pat|connection[_-]?string|"
            + "MCP_(?:SECRET|PREVIEW)_\\w+|authorization|header|cookie|crumb)";
    private static final Pattern SENSITIVE_FIELD = Pattern.compile("(?i)" + SENSITIVE_NAME + "$");
    private static final String FIELD_SEPARATOR = "(?:\\\\*+[\"'])?\\h*[:=]\\h*";
    private static final Pattern OUTPUT_FIELD = Pattern.compile("(?i)(?:"
            + "(authorization|cookie|header)" + FIELD_SEPARATOR + "|\\bBearer\\h+|"
            + SENSITIVE_NAME + FIELD_SEPARATOR + "(?:(?:Bearer|Basic)\\h+)?)");
    private static final Pattern INCOMPLETE_HEADER = Pattern.compile(
            "(?i)\\h*+(?:(?:authorization|cookie)" + FIELD_SEPARATOR + ")?(?:Bearer|Basic)?\\h*+");
    private static final Pattern URL_USERINFO = Pattern.compile("://[^\\s/?#]+@");
    private static final Pattern BLOCK_SCALAR = Pattern.compile("[|>][+-]?[1-9]?\\h*(?:#.*)?");
    private static final Pattern BEGIN_KEY = Pattern.compile("-----BEGIN [^\\r\\n]*PRIVATE KEY-----");
    private static final Pattern END_KEY = Pattern.compile("-----END [^\\r\\n]*PRIVATE KEY-----");

    public static boolean sensitiveField(String name) {
        return SENSITIVE_FIELD.matcher(name).find();
    }

    public static final class OutputMask {
        private boolean pem;
        private char quote;
        private boolean awaitingValue;
        private int yamlIndent = -1;
        private boolean foldedHeader;
        private int blockIndent = -1;

        public OutputMask copy() {
            var next = new OutputMask();
            next.pem = pem;
            next.quote = quote;
            next.foldedHeader = foldedHeader;
            next.awaitingValue = awaitingValue;
            next.yamlIndent = yamlIndent;
            next.blockIndent = blockIndent;
            return next;
        }

        public String line(String input) {
            if (input.isEmpty()) return input;
            if (blockIndent >= 0) {
                if (input.isBlank() || indentation(input) > blockIndent) return "[REDACTED:password]";
                blockIndent = -1;
            }
            if (pem || BEGIN_KEY.matcher(input).find()) {
                if (foldedHeader) awaitingValue = false;
                pem = !END_KEY.matcher(input).find();
                return "[REDACTED:private_key]";
            }
            if (foldedHeader) {
                if (awaitingValue || quote != 0 || Character.isWhitespace(input.charAt(0))) {
                    header(input, 0);
                    return "[REDACTED:password]";
                }
                foldedHeader = false;
            }
            input = URL_USERINFO.matcher(input).replaceAll("://[REDACTED]@");
            var field = OUTPUT_FIELD.matcher(input);
            var result = new StringBuilder();
            int pos = 0;
            while (pos < input.length()) {
                if (quote == 0 && !awaitingValue) {
                    if (!field.find(pos)) break;
                    result.append(input, pos, field.start());
                    pos = field.end();
                    yamlIndent = field.group().indexOf(':') >= 0 ? indentation(input) : -1;
                    // A header may contain several credentials and quoted delimiters.
                    if (field.group(1) != null) {
                        header(input, pos);
                        result.append("[REDACTED:password]");
                        pos = input.length();
                        break;
                    }
                    awaitingValue = true;
                }
                result.append("[REDACTED:password]");
                if (awaitingValue) {
                    while (pos < input.length() && Character.isWhitespace(input.charAt(pos))) pos++;
                    if (pos == input.length()) break;
                    awaitingValue = false;
                    char start = input.charAt(pos);
                    if (start == '"' || start == '\'') {
                        quote = start;
                        pos++;
                    } else if ((start == '|' || start == '>') && BLOCK_SCALAR.matcher(input.substring(pos)).matches()) {
                        blockIndent = indentation(input);
                        pos = input.length();
                    } else if (start == '\\' && pos + 1 < input.length()
                            && (input.charAt(pos + 1) == '"' || input.charAt(pos + 1) == '\'')) {
                        // Nested quoted text from a command trace. Do not expose the suffix.
                        pos = input.length();
                    } else if (yamlIndent >= 0) {
                        // A plain YAML scalar includes spaces and may continue on indented lines.
                        blockIndent = yamlIndent;
                        pos = input.length();
                    } else {
                        while (pos < input.length() && !Character.isWhitespace(input.charAt(pos))) pos++;
                        continue;
                    }
                }
                while (pos < input.length()) {
                    char c = input.charAt(pos++);
                    if (c == '\\' && pos < input.length()) pos++;
                    else if (quote == '\'' && c == quote && pos < input.length() && input.charAt(pos) == quote) pos++;
                    else if (c == quote) {
                        quote = 0;
                        break;
                    }
                }
            }
            return redact(result.isEmpty() ? input : result.append(input, pos, input.length()).toString());
        }

        private void header(String input, int start) {
            foldedHeader = true;
            awaitingValue = INCOMPLETE_HEADER.matcher(input).region(start, input.length()).matches()
                    || input.stripTrailing().endsWith(";");
            for (int i = start; i < input.length(); i++) {
                char c = input.charAt(i);
                if (c == '\\') i++;
                else if (c == quote) quote = 0;
                else if (quote == 0 && (c == '"' || c == '\'')
                        && (i == start || input.charAt(i - 1) == '=' || Character.isWhitespace(input.charAt(i - 1)))) {
                    quote = c;
                }
            }
        }

        private static int indentation(String input) {
            int i = 0;
            while (i < input.length() && Character.isWhitespace(input.charAt(i))) i++;
            return i;
        }

        public String text(String input) {
            var output = new StringBuilder();
            int start = 0;
            for (int i = 0; i < input.length(); i++) {
                char c = input.charAt(i);
                if (c == '\r' || c == '\n') {
                    output.append(line(input.substring(start, i))).append(c);
                    if (c == '\r' && i + 1 < input.length() && input.charAt(i + 1) == '\n') {
                        output.append('\n');
                        i++;
                    }
                    start = i + 1;
                }
            }
            if (start == 0) return line(input);
            return start == input.length() ? output.toString() : output.append(line(input.substring(start))).toString();
        }
    }

    public static String redactOutput(String input) {
        return input == null ? null : new OutputMask().text(input);
    }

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
        s = SCM_PAT_TOKEN.matcher(s).replaceAll("[REDACTED:scm_pat]");
        s = JWT.matcher(s).replaceAll("[REDACTED:jwt]");
        s = AWS_KEY_PAIR.matcher(s).replaceAll("[REDACTED:aws_key]");
        s = AWS_KEY.matcher(s).replaceAll("[REDACTED:aws_key]");
        s = MCP_SECRET_BINDING.matcher(s).replaceAll("[REDACTED:mcp_secret]");
        s = ENV_SECRET.matcher(s).replaceAll("[REDACTED:env_secret]");
        s = CREDENTIAL_ASSIGNMENT.matcher(s).replaceAll("[REDACTED:password]");
        return s;
    }
}
