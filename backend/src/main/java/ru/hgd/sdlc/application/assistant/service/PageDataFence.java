package ru.hgd.sdlc.application.assistant.service;

import ru.hgd.sdlc.application.shared.security.SecretRedactor;

public final class PageDataFence {

    public static final int PER_BLOCK_CEILING = 24 * 1024;
    public static final int TOTAL_PAGE_DATA_BUDGET = 48 * 1024;

    private static final String PAGE_DATA_CLOSE = "</page_data>";

    private PageDataFence() {}

    // Overflow branch does NOT record the hash: the body was never injected, so a later turn must re-attempt it.
    public static void appendBlock(
            StringBuilder blocks,
            String source,
            String id,
            String body,
            Budget budget,
            ContextDedup dedup
    ) {
        if (budget.exhausted()) {
            return;
        }
        // Redact BEFORE capping: a secret straddling the cap boundary must be fully replaced first.
        String cappedBody = body == null ? "{}" : redactBody(body);
        if (cappedBody.length() > PER_BLOCK_CEILING) {
            cappedBody = AssistantContextRender.capHead(cappedBody, PER_BLOCK_CEILING);
        }
        String hash = ContextDedup.blockHash(source, id, cappedBody);
        if (dedup != null && dedup.shouldSkip(hash, cappedBody.length())) {
            return;
        }
        // Escape attribute values and fenced body so attacker-controlled content
        // (run.featureRequest, HUMAN_INPUT instructions, NODE_LOG agent output)
        // cannot forge a `</page_data>` closer or inject attributes. Body keeps its
        // JSON structural `"` intact; only <>& are neutralized there.
        String open = "<page_data source=\""
                + escapeAttr(String.valueOf(source))
                + "\" id=\""
                + escapeAttr(id == null ? "" : id)
                + "\">";
        String fenced = open + escapeBody(cappedBody) + PAGE_DATA_CLOSE;
        if (fenced.length() <= budget.remaining()) {
            blocks.append(fenced).append('\n');
            budget.consume(fenced.length());
            if (dedup != null) {
                dedup.record(hash, cappedBody.length());
            }
            return;
        }
        String marker = open + "{\"truncated\":\"page_data budget exceeded\"}" + PAGE_DATA_CLOSE;
        if (marker.length() <= budget.remaining()) {
            blocks.append(marker).append('\n');
            budget.consume(marker.length());
        }
        budget.stop();
    }

    // Central SEC-4 guard: every page_data body is redacted here regardless of producer.
    // JSON goes through the tree-walking redactor (greedy \S+ patterns must not cross
    // structure); redactJson falls back to redact on unparseable input, so it never leaks.
    private static String redactBody(String body) {
        String trimmed = body.stripLeading();
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            return SecretRedactor.redactJson(body);
        }
        return SecretRedactor.redact(body);
    }

    // Neutralize fence-break tokens in fenced JSON content: only <>& need escaping
    // (they are not JSON structural chars), keeping `"` intact so the body stays valid JSON.
    private static String escapeBody(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    // Attribute values are interpolated into a double-quoted attribute, so `"` must
    // be escaped too (alongside <>&) to prevent attribute injection.
    private static String escapeAttr(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    /** Total-budget tracker for {@link #appendBlock}. */
    public static final class Budget {
        private int remaining;
        private boolean more;

        public Budget(int total) {
            this.remaining = total;
            this.more = true;
        }

        public int remaining() {
            return remaining;
        }

        public boolean exhausted() {
            return !more || remaining <= 0;
        }

        public void consume(int n) {
            remaining -= n;
            if (remaining <= 0) {
                remaining = 0;
                more = false;
            }
        }

        public void stop() {
            more = false;
        }
    }
}
