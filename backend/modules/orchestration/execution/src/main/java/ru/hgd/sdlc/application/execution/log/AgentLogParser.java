package ru.hgd.sdlc.application.execution.log;

public interface AgentLogParser {
    boolean supports(String codingAgent);

    default String parseChunk(String rawChunk) {
        return parseChunk(rawChunk, new Context());
    }

    /** A single response owns the context. Parsers are shared across runs. */
    default String parseChunk(String rawChunk, Context context) {
        int before = context.output.length();
        int start = 0;
        while (start < rawChunk.length()) {
            int newline = rawChunk.indexOf('\n', start);
            int end = newline < 0 ? rawChunk.length() : newline;
            appendLine(context, rawChunk.substring(start, end));
            start = end + 1;
        }
        return context.output.substring(before);
    }

    void appendLine(Context context, String line);

    final class Context {
        final StringBuilder output = new StringBuilder();
        String lastOutput = "";

        boolean endsWithBody(String body) {
            int end = output.length();
            if (end > 0 && output.charAt(end - 1) == '\n') {
                end--;
            }
            if (body.isEmpty() || body.length() > end) {
                return false;
            }
            int start = end - body.length();
            for (int i = 0; i < body.length(); i++) {
                if (body.charAt(i) != output.charAt(start + i)) {
                    return false;
                }
            }
            return true;
        }
    }
}
