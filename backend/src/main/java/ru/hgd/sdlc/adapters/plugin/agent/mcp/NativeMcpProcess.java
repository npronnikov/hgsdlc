package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

final class NativeMcpProcess {
    private static final int STDERR_LIMIT = 8192;
    private final Process process;
    private final Thread stderrReader;
    private final byte[] tail = new byte[STDERR_LIMIT];
    private int next;
    private int size;

    NativeMcpProcess(Process process) {
        this.process = process;
        stderrReader = Thread.startVirtualThread(() -> {
            try (var stderr = process.getErrorStream()) {
                var chunk = new byte[4096];
                int count;
                while ((count = stderr.read(chunk)) != -1) append(chunk, count);
            } catch (IOException ignored) {
                // Cleanup can close the pipe before EOF.
            }
        });
    }

    Process process() { return process; }

    private synchronized void append(byte[] chunk, int count) {
        int first = Math.min(count, tail.length - next);
        System.arraycopy(chunk, 0, tail, next, first);
        System.arraycopy(chunk, first, tail, 0, count - first);
        next = (next + count) % tail.length;
        size = Math.min(tail.length, size + count);
    }

    private synchronized String stderrTail() {
        var bytes = new byte[size];
        int start = (tail.length + next - size) % tail.length;
        int first = Math.min(size, tail.length - start);
        System.arraycopy(tail, start, bytes, 0, first);
        System.arraycopy(tail, 0, bytes, first, size - first);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    String exitDetail(long deadline) {
        // stdout EOF can precede both Process exit notification and the final stderr drain.
        try {
            long drainDeadline = Math.min(deadline, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(200));
            if (process.waitFor(Math.max(0, drainDeadline - System.nanoTime()), TimeUnit.NANOSECONDS)) {
                stderrReader.join(Duration.ofNanos(Math.max(0, drainDeadline - System.nanoTime())));
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        return formatExitDetail(process, stderrTail());
    }

    static String exitDetail(Process process, String stderr, long deadline) {
        try {
            process.waitFor(Math.min(TimeUnit.MILLISECONDS.toNanos(200), Math.max(0, deadline - System.nanoTime())),
                    TimeUnit.NANOSECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        byte[] bytes = stderr.getBytes(StandardCharsets.UTF_8);
        int start = Math.max(0, bytes.length - STDERR_LIMIT);
        return formatExitDetail(process, new String(bytes, start, bytes.length - start, StandardCharsets.UTF_8));
    }

    private static String formatExitDetail(Process process, String stderr) {
        String status = process.isAlive() ? "" : "Agent exit code " + process.exitValue();
        if (stderr.isBlank()) return status;
        return (status.isEmpty() ? "" : status + "\n") + "Agent stderr:\n" + stderr;
    }

    static BufferedReader stdout(Process process) {
        return new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
    }

    /** Decode a literal argv only. A shell pipeline or expansion cannot be faithfully adapted to a native subcommand. */
    static List<String> launchWords(String command) {
        var words = new ArrayList<String>();
        var word = new StringBuilder();
        char quote = 0;
        boolean started = false;
        for (int i = 0; i < command.length(); i++) {
            char c = command.charAt(i);
            if (c == '\n' || c == '\r' || c == 0) return List.of();
            if (quote == 0 && (c == ' ' || c == '\t')) {
                if (started) words.add(word.toString());
                word.setLength(0);
                started = false;
                continue;
            }
            started = true;
            if (quote != 0 && c == quote) {
                quote = 0;
            } else if (quote == 0 && (c == '\'' || c == '"')) {
                quote = c;
            } else if (c == '\\' && quote != '\'') {
                if (++i == command.length()) return List.of();
                char escaped = command.charAt(i);
                if (escaped == '\n' || escaped == '\r') return List.of();
                if (quote == '"' && "\\\"$`".indexOf(escaped) < 0) word.append('\\');
                word.append(escaped);
            } else {
                if (quote == 0 && "|&;<>()$`{}*?[]~#!".indexOf(c) >= 0) return List.of();
                if (quote == '"' && (c == '$' || c == '`')) return List.of();
                word.append(c);
            }
        }
        if (quote != 0) return List.of();
        if (started) words.add(word.toString());
        return words;
    }

    static boolean executable(String word, String name) {
        return word.equals(name) || word.endsWith("/" + name);
    }

    static String readLine(BufferedReader reader, int limit) throws IOException {
        var line = new StringBuilder();
        int next;
        while ((next = reader.read()) != -1 && next != '\n') {
            if (line.length() >= limit) throw new IOException("Agent response exceeded the size limit");
            line.append((char) next);
        }
        if (next == -1 && line.isEmpty()) throw new IOException("Agent exited before reporting MCP status");
        return line.toString();
    }
}
