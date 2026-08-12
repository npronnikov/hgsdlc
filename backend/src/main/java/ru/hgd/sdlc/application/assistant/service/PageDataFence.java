package ru.hgd.sdlc.application.assistant.service;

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
        String cappedBody = body == null ? "{}" : body;
        if (cappedBody.length() > PER_BLOCK_CEILING) {
            cappedBody = AssistantContextRender.capHead(cappedBody, PER_BLOCK_CEILING);
        }
        String hash = ContextDedup.blockHash(source, id, cappedBody);
        if (dedup != null && dedup.shouldSkip(hash, cappedBody.length())) {
            return;
        }
        String open = "<page_data source=\"" + source + "\" id=\"" + (id == null ? "" : id) + "\">";
        String fenced = open + cappedBody + PAGE_DATA_CLOSE;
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
