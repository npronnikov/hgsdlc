package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.execution.log.ClaudeAgentLogParser;
import ru.hgd.sdlc.application.execution.result.NodeLogResult;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.SecretText;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.UnaryOperator;

/** Raw records, rendered lines and transport pages have independent boundaries. */
final class LogSnapshot {
    private static final int CHUNK = 256 * 1024;
    private static final int MAX_RECORD = 8 * CHUNK;
    private static final long MAX_READ = 64L * 1024 * 1024;
    private final ClaudeAgentLogParser.State parser = new ClaudeAgentLogParser.State();
    private final byte[] boundaryBytes = new byte[64];
    private long savedAt;
    private ByteArrayOutputStream raw = new ByteArrayOutputStream();
    private final StringBuilder line = new StringBuilder();
    private final ArrayDeque<String> last = new ArrayDeque<>();
    private final SecretText.OutputMask mask = new SecretText.OutputMask();
    private final StringBuilder page = new StringBuilder();
    private int pageStart;
    private WorkspacePort.FileStamp stamp;
    private long offset;
    private long end = -1;
    private int lines;
    private boolean cr;
    private int unstable = -1;
    private int suffixLines;
    private final boolean tail;

    private LogSnapshot(boolean tail) {
        this.tail = tail;
    }

    @FunctionalInterface
    interface Renderer {
        String render(String raw, boolean continuingLine, ClaudeAgentLogParser.State state);
    }

    // Only newline-terminated raw records are committed. A live, unfinished record is
    // rendered on a copy of the mask and replaced on the next poll.
    private void rendered(String text) {
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (cr) {
                cr = false;
                if (c == '\n') {
                    if (tail) last.addLast(last.removeLast() + "\n");
                    else page.append('\n');
                    start = i + 1;
                    continue;
                }
            }
            if (c != '\n' && c != '\r') continue;
            appendLine(text, start, i);
            String safe = mask.line(line.toString()) + c;
            if (tail) {
                if (last.size() == 8) last.removeFirst();
                last.addLast(safe);
            } else page.append(safe);
            lines++;
            line.setLength(0);
            if (line.capacity() > CHUNK) line.trimToSize();
            start = i + 1;
            cr = c == '\r';
        }
        appendLine(text, start, text.length());
    }

    private static void checkLineLength(int length) {
        if (length > MAX_RECORD) throw new ValidationException("Rendered log line too long");
    }

    private void appendLine(String text, int start, int end) {
        checkLineLength(line.length() + end - start);
        line.append(text, start, end);
    }

    // A copy-truncate rotation can reuse the inode and grow beyond the previous offset.
    private void rememberBoundary(byte[] bytes, int size) {
        int keep = Math.min(size, boundaryBytes.length);
        System.arraycopy(boundaryBytes, keep, boundaryBytes, 0, boundaryBytes.length - keep);
        System.arraycopy(bytes, size - keep, boundaryBytes, boundaryBytes.length - keep, keep);
    }

    private boolean unchanged(WorkspacePort workspace, Path path, WorkspacePort.FileStamp current) throws IOException {
        if (stamp == null || current == null) return stamp == current;
        if (!Objects.equals(stamp.key(), current.key()) || current.length() < stamp.length()) return false;
        if (current.length() == stamp.length()) return current.modified().equals(stamp.modified());
        int count = (int) Math.min(offset, boundaryBytes.length);
        while (count > 0) {
            var check = workspace.readChunk(path, offset - count, count);
            if (check.normalizedOffset() != offset - count || check.bytesRead() <= 0) return false;
            for (int i = 0; i < check.bytesRead() && count > 0; i++) {
                if (boundaryBytes[boundaryBytes.length - count--] != check.data()[i]) return false;
            }
        }
        return true;
    }

    private long retainedBytes() {
        return raw.size() + 2L * (line.capacity() + page.capacity() + parser.retainedChars()
                + last.stream().mapToLong(String::length).sum());
    }

    private void pinEnd(long length) {
        // Counting and masking the tail needs the entire unread range. A full log can page before EOF.
        if (tail && length - offset > MAX_READ) throw new ValidationException("Log snapshot read limit exceeded");
        end = length;
    }

    private NodeLogResult advance(WorkspacePort workspace, Path path, boolean running,
                                  Renderer render) throws IOException {
        long start = offset;
        while ((end < 0 || offset < end) && page.length() - pageStart < CHUNK) {
            var chunk = workspace.readChunk(path, offset, end < 0 ? CHUNK : (int) Math.min(CHUNK, end - offset));
            if (end < 0) pinEnd(chunk.fileLength());
            if (end == offset) break;
            if (chunk.normalizedOffset() != offset || chunk.fileLength() < end || chunk.bytesRead() <= 0) {
                throw new ConflictException("Incomplete log snapshot");
            }
            int size = (int) Math.min(chunk.bytesRead(), end - offset);
            if (offset + size - start > MAX_READ) throw new ValidationException("Log snapshot read limit exceeded");
            rememberBoundary(chunk.data(), size);
            offset += size;
            int boundary = size;
            while (boundary > 0 && chunk.data()[boundary - 1] != '\n' && chunk.data()[boundary - 1] != '\r') boundary--;
            if (raw.size() + (boundary == 0 ? size : boundary) > MAX_RECORD + CHUNK) {
                throw new ValidationException("Log record too long");
            }
            if (boundary > 0) {
                raw.write(chunk.data(), 0, boundary);
                rendered(render.render(raw.toString(StandardCharsets.UTF_8), !line.isEmpty(), parser));
                if (raw.size() > CHUNK) raw = new ByteArrayOutputStream();
                else raw.reset();
            }
            raw.write(chunk.data(), boundary, size - boundary);
        }
        if (offset == end && unstable < 0) finish(render);
        int limit = Math.min(page.length(), pageStart + CHUNK);
        if (limit < page.length() && Character.isHighSurrogate(page.charAt(limit - 1))) limit--;
        String content = page.substring(pageStart, limit);
        pageStart = limit;
        // Avoid shifting a very long line on every page, but release drained buffers
        // before reading further records or keeping the snapshot for another poll.
        if (pageStart == page.length() || page.length() - pageStart < CHUNK) {
            page.delete(0, pageStart);
            pageStart = 0;
            if (page.capacity() > CHUNK * 2) page.trimToSize();
        }
        return new NodeLogResult(content, end, running, lines + suffixLines);
    }

    private void finish(Renderer render) {
        String text = line.toString();
        if (raw.size() != 0) text += render.render(raw.toString(StandardCharsets.UTF_8), !line.isEmpty(), parser.copy());
        // The unfinished preview must obey the same limit without committing parser or mask state.
        if (text.length() > MAX_RECORD) text.lines().forEach(part -> checkLineLength(part.length()));
        String suffix = mask.copy().text(text);
        unstable = suffix.length();
        suffixLines = (int) suffix.lines().count() - (cr && suffix.startsWith("\n") ? 1 : 0);
        if (!tail) {
            page.append(suffix);
            return;
        }
        String content = String.join("", last) + suffix;
        int skip = last.size() + suffixLines - 8;
        int i = 0;
        while (skip > 0) {
            char c = content.charAt(i++);
            if (c == '\r' || c == '\n') {
                if (c == '\r' && i < content.length() && content.charAt(i) == '\n') i++;
                skip--;
            }
        }
        page.append(content, i, content.length());
    }

    static final class Cache {
        private record Key(Path path, long cursor) {}
        private static final long TTL = java.util.concurrent.TimeUnit.MINUTES.toNanos(1);
        private static final long MAX_BYTES = 32L * 1024 * 1024;
        private final LinkedHashMap<Key, LogSnapshot> entries = new LinkedHashMap<>();

        synchronized void invalidate(Path path) {
            entries.keySet().removeIf(k -> k.path.equals(path));
        }

        private synchronized long save(Path path, LogSnapshot state) {
            long cursor = state.tail && state.page.isEmpty() ? 0 : ThreadLocalRandom.current().nextLong(1, 1L << 52);
            long bytes = state.retainedBytes();
            if (bytes > MAX_BYTES) throw new ValidationException("Log snapshot exceeds cache budget");
            while (entries.size() >= 32 || entries.values().stream().mapToLong(LogSnapshot::retainedBytes).sum()
                    + bytes > MAX_BYTES) entries.pollFirstEntry();
            state.savedAt = System.nanoTime();
            entries.put(new Key(path, cursor), state);
            return cursor;
        }

        NodeLogResult read(WorkspacePort workspace, Path path, boolean running, boolean tail, long cursor,
                           UnaryOperator<String> render) throws IOException {
            return read(workspace, path, running, tail, cursor, (raw, ignored, state) -> render.apply(raw));
        }

        NodeLogResult read(WorkspacePort workspace, Path path, boolean running, boolean tail, long cursor,
                           Renderer render) throws IOException {
            LogSnapshot state;
            synchronized (this) {
                long now = System.nanoTime();
                entries.values().removeIf(entry -> now - entry.savedAt > TTL);
                state = tail || cursor != 0 ? entries.remove(new Key(path, cursor)) : null;
            }
            var stamp = workspace.fileStamp(path);
            if (state != null && (state.tail != tail || !state.unchanged(workspace, path, stamp))) state = null;
            if (state == null && cursor != 0) throw new ConflictException("Log snapshot expired");
            if (state == null) state = new LogSnapshot(tail);
            if (state.unstable >= 0 && state.page.isEmpty()) {
                state.end = -1;
                state.unstable = -1;
                state.suffixLines = 0;
            }
            if (state.end < 0 && stamp != null) state.pinEnd(stamp.length());
            state.stamp = stamp;
            var result = state.advance(workspace, path, running, render);
            if (!state.unchanged(workspace, path, workspace.fileStamp(path))) throw new ConflictException("Log replaced during read");
            if (tail && state.page.isEmpty()) {
                if (stamp != null && state.retainedBytes() < MAX_BYTES) {
                    save(path, state);
                }
                return result;
            }
            boolean more = state.offset < state.end || !state.page.isEmpty();
            Long next = more ? save(path, state) : null;
            Long resume = !more && running && state.raw.size() + state.line.length() < CHUNK ? save(path, state) : null;
            return new NodeLogResult(result.content(), result.offset(), running, result.lines(), next, resume,
                    resume == null ? 0 : state.unstable);
        }
    }
}
