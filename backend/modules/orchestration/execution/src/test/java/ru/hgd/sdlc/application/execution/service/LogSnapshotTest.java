package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.application.execution.log.AcpAgentLogParser;
import ru.hgd.sdlc.application.execution.log.ClaudeAgentLogParser;
import ru.hgd.sdlc.application.execution.log.QwenAgentLogParser;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort.ReadChunkResult;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LogSnapshotTest {
    private final WorkspacePort workspace = mock(WorkspacePort.class);
    private final Path file = Path.of("output");

    private void chunks(String text) throws IOException {
        chunks(text, 37);
    }

    private void chunks(String text, int limit) throws IOException {
        var bytes = text.getBytes(StandardCharsets.UTF_8);
        when(workspace.readChunk(eq(file), anyLong(), anyInt())).thenAnswer(call -> {
            int start = Math.toIntExact(call.<Long>getArgument(1));
            int end = Math.min(start + Math.min(limit, call.<Integer>getArgument(2)), bytes.length);
            return new ReadChunkResult(start, bytes.length, Arrays.copyOfRange(bytes, start, end), end - start);
        });
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 8, 9, 500, 501})
    void preservesLogicalLinesAndUtf8(int count) throws IOException {
        var lines = IntStream.rangeClosed(1, count).mapToObj(i -> "Проверка " + i).toList();
        var output = String.join("\r\n", lines);
        chunks(output);
        var tail = new LogSnapshot.Cache().read(workspace, file, true, true, 0, UnaryOperator.identity());
        assertThat(tail.lines()).isEqualTo(count);
        assertThat(tail.content()).isEqualTo(lines.stream().skip(Math.max(0, count - 8)).collect(Collectors.joining("\r\n")));
        assertThat(new LogSnapshot.Cache().read(workspace, file, true, false, 0, UnaryOperator.identity()).content()).isEqualTo(output);
    }

    @Test
    void countsRenderedLinesAndMasksSecrets() throws IOException {
        chunks("raw\n".repeat(12));
        var result = new LogSnapshot.Cache().read(workspace, file, false, true, 0, raw -> raw.replace("raw", "a\npassword=sensitive token=opaque"));
        assertThat(result.lines()).isEqualTo(24);
        assertThat(result.content().lines()).hasSize(8);
        assertThat(result.content()).doesNotContain("sensitive", "opaque");
    }

    @Test
    void masksUrlUserInfoAndPlainYamlInTailAndFullLog() throws IOException {
        chunks("https://demo:fake@example.invalid/path\r\npassword: 'fake''tail'\npassword: fake phrase tail", 1);
        for (boolean tail : List.of(true, false)) {
            var result = new LogSnapshot.Cache().read(workspace, file, true, tail, 0, UnaryOperator.identity());
            assertThat(result.content()).isEqualTo("https://[REDACTED]@example.invalid/path\r\n[REDACTED:password]\n[REDACTED:password]");
        }
    }

    @Test
    void masksSplitHeaderAndUnfinishedEscapedFieldInTailAndFullLog() throws IOException {
        chunks("header: Authorization:\n  Basic\nEXAMPLE\nOk\n{\\\"token\\\":\\\"EXAMPLE", 1);
        for (boolean tail : List.of(true, false)) {
            var result = new LogSnapshot.Cache().read(workspace, file, true, tail, 0, UnaryOperator.identity());
            assertThat(result.content()).doesNotContain("EXAMPLE").contains("\nOk\n");
        }
    }

    @Test
    void redactsBeforeDiscardingTheBeginningOfAPrivateKey() throws IOException {
        chunks("-----BEGIN PRIVATE KEY-----\n" + "hidden data\n".repeat(12) + "-----END PRIVATE KEY-----\n");
        var result = new LogSnapshot.Cache().read(workspace, file, true, true, 0, UnaryOperator.identity());
        assertThat(result.content()).doesNotContain("hidden data");
        assertThat(result.lines()).isEqualTo(14);
    }

    @Test
    void excludesLaterAppendsAndRejectsShortReads() throws IOException {
        when(workspace.readChunk(eq(file), anyLong(), anyInt()))
                .thenReturn(new ReadChunkResult(0, 2, new byte[]{65}, 1))
                .thenReturn(new ReadChunkResult(1, 3, new byte[]{66, 67}, 2))
                .thenReturn(new ReadChunkResult(0, 2, new byte[]{65}, 1))
                .thenReturn(new ReadChunkResult(1, 1, new byte[0], 0));
        assertThat(new LogSnapshot.Cache().read(workspace, file, true, false, 0, UnaryOperator.identity()).content()).isEqualTo("AB");
        assertThatThrownBy(() -> new LogSnapshot.Cache().read(workspace, file, true, false, 0, UnaryOperator.identity()))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void masksRenderedAcpAcrossRawRecordBoundariesAndQuotedLines() throws IOException {
        var parser = new AcpAgentLogParser(new ObjectMapper());
        var first = "{\"type\":\"agent_message_chunk\",\"data\":\"password=\"}\n";
        var second = "{\"type\":\"agent_message_chunk\",\"data\":\"\\\"fictional value\\nsecond half\\\"\\nOK\"}\n";
        String padding = "{\"type\":\"token_usage\",\"data\":\"";
        String ending = "\"}\n";
        chunks(padding + "x".repeat(256 * 1024 - first.length() - padding.length() - ending.length()) + ending + first + second,
                256 * 1024);
        for (boolean tail : List.of(true, false)) {
            var result = new LogSnapshot.Cache().read(workspace, file, false, tail, 0, parser::parseChunk);
            assertThat(result.content()).doesNotContain("fictional", "value", "second", "half").endsWith("OK");
            assertThat(result.lines()).isEqualTo(3);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 37, 256 * 1024})
    void rendersMixedAgentRecordsTheSameForTailAndCopyRegardlessOfReadSize(int size) throws IOException {
        var parser = new AcpAgentLogParser(new ObjectMapper());
        var fallback = new QwenAgentLogParser(new ObjectMapper());
        chunks("""
                startup warning
                {"type":"agent_message_chunk","data":{"text":"pass"}}
                {"type":"agent_message_chunk","data":{"text":"word='fictional "}}
                {"type":"agent_message_chunk","data":{"text":"credential' OK"}}
                {"type":"tool_call","data":{"title":"build"}}
                {"type":"agent_message_chunk","data":{"text":"abc"}}
                {"type":"agent_message_chunk","data":{"text":"\\r"}}
                {"type":"agent_message_chunk","data":{"text":"\\ndef"}}""", size);
        for (boolean tail : List.of(true, false)) {
            var result = new LogSnapshot.Cache().read(workspace, file, false, tail, 0,
                    (raw, continuing, state) -> parser.parseSnapshot(raw, fallback, continuing, false, state));
            assertThat(result.content()).isEqualTo("startup warning\n[REDACTED:password] OK\n[tool] build\nabc\r\ndef");
            assertThat(result.lines()).isEqualTo(5);
        }
    }

    @Test
    void incompleteAgentJsonIsNeverReturnedAndResumeReplacesThePreview() throws IOException {
        var parser = new AcpAgentLogParser(new ObjectMapper());
        var fallback = new QwenAgentLogParser(new ObjectMapper());
        LogSnapshot.Renderer render = (raw, continuing, state) -> parser.parseSnapshot(raw, fallback, continuing, true, state);
        var cache = new LogSnapshot.Cache();
        var partial = """
                {"type":"agent_message_chunk","data":"before\\npassword="}
                {"type":"agent_message_chunk","data":"fake""";
        chunks(partial);
        assertThatThrownBy(() -> parser.parseSnapshot(partial + "\n", fallback, false, true, new ClaudeAgentLogParser.State()))
                .isInstanceOf(ValidationException.class);
        var first = cache.read(workspace, file, true, false, 0, render);
        assertThat(first.content()).isEqualTo("before\n[REDACTED:password]");
        chunks(partial + "value\\nOK\"}\n");
        var next = cache.read(workspace, file, false, false, first.resume(), render);
        String resumed = first.content().substring(0, first.content().length() - first.unstable()) + next.content();
        assertThat(resumed).isEqualTo("before\n[REDACTED:password]\nOK");
        assertThat(cache.read(workspace, file, false, false, 0, render).content()).isEqualTo(resumed);
    }

    @Test
    void stoppedAgentMasksRecoveredTextAcrossRecordsAndDoesNotExposeRawToolInput() throws IOException {
        var mapper = new ObjectMapper();
        var parser = new AcpAgentLogParser(mapper);
        var fallback = new QwenAgentLogParser(mapper);
        LogSnapshot.Renderer render = (raw, continuing, state) -> parser.parseSnapshot(raw, fallback, continuing, false, state);
        for (boolean tail : List.of(true, false)) {
            chunks("""
                    {"type":"agent_message_chunk","data":"start\\npass"}
                    {"type":"agent_message_chunk","data":"word=private""");
            var output = new LogSnapshot.Cache().read(workspace, file, false, tail, 0, render);
            assertThat(output.content()).isEqualTo("start\n[REDACTED:password]");
            assertThat(output.lines()).isEqualTo(2);

            chunks("{\"type\":\"agent_thought_chunk\",\"data\":\"last message\"");
            var closedString = new LogSnapshot.Cache().read(workspace, file, false, tail, 0, render);
            assertThat(closedString.content()).isEqualTo("last message");

            chunks("""
                    {"type":"agent_message_chunk","data":"start\\n"}
                    {"type":"tool_call","data":{"input":"private""");
            var unknown = new LogSnapshot.Cache().read(workspace, file, false, tail, 0, render);
            assertThat(unknown.content()).isEqualTo("start\n[incomplete agent log record]");
        }
    }

    @Test
    void handlesCarriageReturnsAndReusesTheOwnerOffsetUntilReplacement() throws IOException {
        var cache = new LogSnapshot.Cache();
        var data = new StringBuilder("progress\r".repeat(15));
        var key = new java.util.concurrent.atomic.AtomicInteger();
        var total = new java.util.concurrent.atomic.AtomicLong();
        when(workspace.fileStamp(file)).thenAnswer(call -> new WorkspacePort.FileStamp(key.get(), data.length(),
                java.nio.file.attribute.FileTime.fromMillis(data.length())));
        when(workspace.readChunk(eq(file), anyLong(), anyInt())).thenAnswer(call -> {
            int start = Math.toIntExact(call.<Long>getArgument(1));
            byte[] bytes = data.substring(start, Math.min(data.length(), start + call.<Integer>getArgument(2)))
                    .getBytes(StandardCharsets.UTF_8);
            total.addAndGet(bytes.length);
            return new ReadChunkResult(start, data.length(), bytes, bytes.length);
        });
        var preview = cache.read(workspace, file, true, true, 0, UnaryOperator.identity());
        assertThat(preview.lines()).isEqualTo(15);
        assertThat(preview.content()).isEqualTo("progress\r".repeat(8));
        data.append("next\n");
        assertThat(cache.read(workspace, file, true, true, 0, UnaryOperator.identity()).lines()).isEqualTo(16);
        assertThat(total.get()).isEqualTo(data.length() + 64L); // only the previous boundary is rechecked
        data.setLength(0);
        data.append("new\n".repeat(100_000));
        key.incrementAndGet();
        assertThat(cache.read(workspace, file, true, true, 0, UnaryOperator.identity()).lines()).isEqualTo(100_000);
        var page = cache.read(workspace, file, true, false, 0, UnaryOperator.identity());
        assertThat(page.next()).isNotNull();
        int pinned = data.length();
        data.append("later");
        var end = cache.read(workspace, file, true, false, page.next(), UnaryOperator.identity());
        assertThat(page.content() + end.content()).isEqualTo(data.substring(0, pinned));
        var delta = cache.read(workspace, file, true, false, end.resume(), UnaryOperator.identity());
        assertThat(delta.content()).isEqualTo("later");
        data.setLength(1);
        assertThatThrownBy(() -> cache.read(workspace, file, true, false, delta.resume(), UnaryOperator.identity()))
                .isInstanceOf(ConflictException.class);
        assertThat(cache.read(workspace, file, true, true, 0, UnaryOperator.identity()).lines()).isEqualTo(1);
    }

    @Test
    void doesNotMixRegrownDataOrAcceptAnExpiredCopyCursor() throws IOException {
        var cache = new LogSnapshot.Cache();
        String previous = "old\n".repeat(70_000);
        chunks(previous, 256 * 1024);
        when(workspace.fileStamp(file)).thenReturn(new WorkspacePort.FileStamp("same", previous.length(),
                java.nio.file.attribute.FileTime.fromMillis(1)));
        cache.read(workspace, file, true, true, 0, UnaryOperator.identity());
        var page = cache.read(workspace, file, true, false, 0, UnaryOperator.identity());
        String current = "NEW INFORMATION\n".repeat(20_000);
        chunks(current, 256 * 1024);
        when(workspace.fileStamp(file)).thenReturn(new WorkspacePort.FileStamp("same", current.length(),
                java.nio.file.attribute.FileTime.fromMillis(2)));
        assertThat(cache.read(workspace, file, true, true, 0, UnaryOperator.identity()).content())
                .isEqualTo("NEW INFORMATION\n".repeat(8));
        assertThatThrownBy(() -> cache.read(workspace, file, true, false, page.next(), UnaryOperator.identity()))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void preservesClaudeResultSuppressionAcrossPollsAndUnfinishedRecords() throws IOException {
        var cache = new LogSnapshot.Cache();
        var mapper = new ObjectMapper();
        var parser = new AcpAgentLogParser(mapper);
        var fallback = new ClaudeAgentLogParser(mapper);
        LogSnapshot.Renderer render = (raw, line, state) -> parser.parseSnapshot(raw, fallback, line, true, state);
        String first = "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"OK\"}]}}\n";
        String result = "{\"type\":\"result\",\"result\":\"OK\"}";
        for (String input : List.of(first, first + result, first + result + "\n")) {
            chunks(input, 128);
            when(workspace.fileStamp(file)).thenReturn(new WorkspacePort.FileStamp(1, input.length(),
                    java.nio.file.attribute.FileTime.fromMillis(input.length())));
            var tail = cache.read(workspace, file, true, true, 0, render);
            assertThat(tail.content()).isEqualTo("Assistant: OK\n");
            assertThat(tail.lines()).isEqualTo(1);
            assertThat(cache.read(workspace, file, true, false, 0, render).content()).isEqualTo(tail.content());
        }
    }

    @Test
    void refusesOversizedUnfinishedRecordInsteadOfReturningAPartialCopy() throws IOException {
        chunks("x".repeat(3 * 1024 * 1024), 256 * 1024);
        for (boolean tail : List.of(true, false)) {
            assertThatThrownBy(() -> new LogSnapshot.Cache().read(workspace, file, true, tail, 0, UnaryOperator.identity()))
                    .isInstanceOf(ValidationException.class);
        }
    }

    @Test
    void rejectsAnOversizedColdTailWithoutReadingItAndStillPagesTheFullLog() throws IOException {
        long size = 64L * 1024 * 1024 + 1;
        when(workspace.fileStamp(file)).thenReturn(new WorkspacePort.FileStamp("large", size,
                java.nio.file.attribute.FileTime.fromMillis(1)));
        var cache = new LogSnapshot.Cache();
        assertThatThrownBy(() -> cache.read(workspace, file, true, true, 0, UnaryOperator.identity()))
                .isInstanceOf(ValidationException.class);
        verify(workspace, never()).readChunk(eq(file), anyLong(), anyInt());

        var bytes = ("x".repeat(1023) + "\n").repeat(256).getBytes(StandardCharsets.UTF_8);
        when(workspace.readChunk(eq(file), anyLong(), anyInt())).thenAnswer(call ->
                new ReadChunkResult(call.getArgument(1), size, bytes, bytes.length));
        var page = cache.read(workspace, file, true, false, 0, UnaryOperator.identity());
        assertThat(page.offset()).isEqualTo(size);
        assertThat(page.content()).hasSize(bytes.length);
        assertThat(page.next()).isPositive();
    }

    @Test
    void boundsTheLastRenderedLineEvenWithoutATerminator() throws IOException {
        for (String end : List.of("", "\n")) {
            chunks("output" + end);
            assertThatThrownBy(() -> new LogSnapshot.Cache().read(workspace, file, false, true, 0,
                    raw -> "a".repeat(2 * 1024 * 1024 + 1) + end))
                    .isInstanceOf(ValidationException.class);
        }
    }

    @Test
    void lostSnapshotIsAConflictButRealIoFailureIsNotValidation() throws IOException {
        chunks("normal\n");
        var cache = new LogSnapshot.Cache();
        var page = cache.read(workspace, file, true, false, 0, UnaryOperator.identity());
        cache.read(workspace, file, true, false, page.resume(), UnaryOperator.identity());
        assertThatThrownBy(() -> cache.read(workspace, file, true, false, page.resume(), UnaryOperator.identity()))
                .isInstanceOf(ConflictException.class);
        when(workspace.fileStamp(file)).thenThrow(new IOException("storage unavailable"));
        assertThatThrownBy(() -> cache.read(workspace, file, false, true, 0, UnaryOperator.identity()))
                .isInstanceOf(IOException.class).hasMessage("storage unavailable");
    }

    @Test
    void pagesLongLinesWithoutBreakingASurrogatePairOrLeakingTheirSuffix() throws IOException {
        var cache = new LogSnapshot.Cache();
        String visible = "x".repeat(256 * 1024 - 1) + "🔎";
        var bytes = (visible + " token='fake phrase'\n").getBytes(StandardCharsets.UTF_8);
        when(workspace.readChunk(eq(file), anyLong(), anyInt())).thenAnswer(call -> {
            int start = Math.toIntExact(call.<Long>getArgument(1));
            int end = Math.min(start + call.<Integer>getArgument(2), bytes.length);
            return new ReadChunkResult(start, bytes.length, Arrays.copyOfRange(bytes, start, end), end - start);
        });
        for (boolean tail : List.of(true, false)) {
            var page = cache.read(workspace, file, false, tail, 0, UnaryOperator.identity());
            assertThat(page.content()).hasSize(256 * 1024 - 1);
            var next = cache.read(workspace, file, false, tail, page.next(), UnaryOperator.identity());
            assertThat(next.content()).startsWith("🔎").doesNotContain("fake", "phrase");
            assertThat(next.next()).isNull();
        }
    }
}
