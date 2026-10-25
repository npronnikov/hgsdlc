package ru.hgd.sdlc.application.applogs.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import ru.hgd.sdlc.application.applogs.config.AppLogsProperties;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Движок follow-tail: line-alignment снапшота, дельты целыми строками, ролловер-reset,
 * окно «файла нет», выключенное файловое логирование и срез в воркспейс.
 */
class AppLogTailServiceTest {

    @TempDir
    Path tempDir;

    private AppLogsProperties properties;

    @BeforeEach
    void setUp() {
        properties = new AppLogsProperties();
    }

    private AppLogTailService serviceFor(Path logFile) {
        MockEnvironment environment = new MockEnvironment();
        if (logFile != null) {
            environment.setProperty("logging.file.name", logFile.toString());
        }
        return new AppLogTailService(environment, properties);
    }

    private Path logFile(String content) throws IOException {
        Path file = tempDir.resolve("app.log");
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }

    @Test
    void disabledWhenLoggingFileNameIsMissing() {
        AppLogTailService service = serviceFor(null);
        assertThat(service.activeLogFile()).isEmpty();
    }

    @Test
    void disabledWhenLoggingFileNameIsBlank() {
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty("logging.file.name", "   ");
        assertThat(new AppLogTailService(environment, properties).activeLogFile()).isEmpty();
    }

    @Test
    void readTailReturnsFullFileWhenUnderCap() throws IOException {
        Path file = logFile("line-1\nline-2\n");
        AppLogTailService.Tail tail = serviceFor(file).readTail(file, properties.getTailBytes());
        assertThat(tail.content()).isEqualTo("line-1\nline-2\n");
        assertThat(tail.truncated()).isFalse();
        assertThat(tail.endOffset()).isEqualTo("line-1\nline-2\n".length());
    }

    @Test
    void readTailAlignsHeadToFirstNewline() throws IOException {
        Path file = logFile("12345\n67890\nhello"); // size=17
        properties.setTailBytes(10); // окно [7,17) = "890\nhello" → голова после \n
        AppLogTailService.Tail tail = serviceFor(file).readTail(file, properties.getTailBytes());
        assertThat(tail.content()).isEqualTo("hello");
        assertThat(tail.truncated()).isTrue();
        assertThat(tail.endOffset()).isEqualTo(17);
    }

    @Test
    void readTailKeepsTrailingPartialLineWithEofOffset() throws IOException {
        // недописанная последняя строка остаётся в срезе: дозапись доедет дельтой
        Path file = logFile("line-1\npartial");
        AppLogTailService.Tail tail = serviceFor(file).readTail(file, properties.getTailBytes());
        assertThat(tail.content()).isEqualTo("line-1\npartial");
        assertThat(tail.endOffset()).isEqualTo("line-1\npartial".length());
    }

    @Test
    void readTailOfMissingFileThrows() {
        // контроллер различает «файл ещё не создан» (NoSuchFileException → пустой
        // снапшот) от прочих ошибок чтения (abort стрима)
        Path gone = tempDir.resolve("gone.log");
        assertThatThrownBy(() -> serviceFor(gone).readTail(gone, properties.getTailBytes()))
                .isInstanceOf(java.nio.file.NoSuchFileException.class);
    }

    @Test
    void deltaConsumesCompleteLinesAndHoldsPartialTail() throws IOException {
        Path file = logFile("a\nb\nc"); // без завершающего \n
        AppLogTailService service = serviceFor(file);

        AppLogTailService.Tick first = service.tick(file, 0L, false);
        assertThat(first.type()).isEqualTo(AppLogTailService.TickType.LOG);
        assertThat(first.content()).isEqualTo("a\nb\n");
        assertThat(first.nextOffset()).isEqualTo(4L);

        // "c" без \n не отдаётся: ждём завершения строки
        assertThat(service.tick(file, 4L, false).type()).isEqualTo(AppLogTailService.TickType.IDLE);

        Files.writeString(file, "d\n", StandardCharsets.UTF_8,
                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        AppLogTailService.Tick second = service.tick(file, 4L, false);
        assertThat(second.type()).isEqualTo(AppLogTailService.TickType.LOG);
        assertThat(second.content()).isEqualTo("cd\n");
        assertThat(second.nextOffset()).isEqualTo(7L);
    }

    @Test
    void deltaSplitsLineLongerThanWindowInsteadOfStalling() throws IOException {
        Path file = logFile("abcdefghij\n"); // 11 байт
        properties.setMaxDeltaBytes(4);
        AppLogTailService service = serviceFor(file);

        assertThat(service.tick(file, 0L, false).content()).isEqualTo("abcd");
        assertThat(service.tick(file, 4L, false).content()).isEqualTo("efgh");
        AppLogTailService.Tick last = service.tick(file, 8L, false);
        assertThat(last.content()).isEqualTo("ij\n");
        assertThat(last.nextOffset()).isEqualTo(11L);
    }

    @Test
    void oversizedLineSplitNeverCutsMultibyteCharInHalf() throws IOException {
        // "θθθ\n": θ — 2 байта; окно в 3 байта режет второй символ посередине —
        // без выравнивания по границе символа склейка кусков рождала бы U+FFFD
        Path file = logFile("θθθ\n");
        properties.setMaxDeltaBytes(3);
        AppLogTailService service = serviceFor(file);

        assertThat(service.tick(file, 0L, false).content()).isEqualTo("θ");
        assertThat(service.tick(file, 2L, false).content()).isEqualTo("θ");
        assertThat(service.tick(file, 4L, false).content()).isEqualTo("θ\n");
    }

    @Test
    void deltaIdleWhenNothingNew() throws IOException {
        Path file = logFile("a\n");
        AppLogTailService.Tick tick = serviceFor(file).tick(file, 2L, false);
        assertThat(tick.type()).isEqualTo(AppLogTailService.TickType.IDLE);
        assertThat(tick.nextOffset()).isEqualTo(2L);
    }

    @Test
    void rolloverByShrinkingFileResetsWithFreshTail() throws IOException {
        Path file = logFile("old-1\nold-2\nold-3\n");
        AppLogTailService service = serviceFor(file);
        long offset = service.tick(file, 0L, false).nextOffset();

        Files.writeString(file, "new\n", StandardCharsets.UTF_8); // truncate: size < offset
        AppLogTailService.Tick tick = service.tick(file, offset, false);
        assertThat(tick.type()).isEqualTo(AppLogTailService.TickType.RESET);
        assertThat(tick.content()).isEqualTo("new\n");
        assertThat(tick.size()).isEqualTo(4L);
        assertThat(tick.nextOffset()).isEqualTo(4L);
    }

    @Test
    void reappearedFileResetsEvenWhenGrownPastOffset() throws IOException {
        Path file = logFile("aaa\n");
        AppLogTailService service = serviceFor(file);
        long offset = service.tick(file, 0L, false).nextOffset();

        Files.delete(file);
        assertThat(service.tick(file, offset, false).type()).isEqualTo(AppLogTailService.TickType.MISS);

        // файл появился заново и успел перерасти старый offset — всё равно reset
        Files.writeString(file, "bbbbbbbb\n", StandardCharsets.UTF_8);
        AppLogTailService.Tick tick = service.tick(file, offset, true);
        assertThat(tick.type()).isEqualTo(AppLogTailService.TickType.RESET);
        assertThat(tick.content()).isEqualTo("bbbbbbbb\n");
    }

    @Test
    void workspaceSnapshotWritesReadOnlyTailAndOverwritesPrevious() throws IOException {
        Path file = logFile("line-1\nline-2\n");
        Path workspace = tempDir.resolve("ws");
        AppLogTailService service = serviceFor(file);

        service.writeWorkspaceSnapshot(workspace);
        Path snapshot = workspace.resolve("logs").resolve("app.log");
        assertThat(snapshot).exists();
        assertThat(Files.readString(snapshot)).isEqualTo("line-1\nline-2\n");
        if (Files.getFileAttributeView(snapshot, PosixFileAttributeView.class) != null) {
            assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(snapshot)))
                    .isEqualTo("r--r--r--");
        }

        // повторный срез перезаписывает read-only файл прошлого раза
        Files.writeString(file, "line-3\n", StandardCharsets.UTF_8,
                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        service.writeWorkspaceSnapshot(workspace);
        assertThat(Files.readString(snapshot)).isEqualTo("line-1\nline-2\nline-3\n");
    }

    @Test
    void workspaceSnapshotDisabledIsNoOp() {
        Path workspace = tempDir.resolve("ws-disabled");
        serviceFor(null).writeWorkspaceSnapshot(workspace);
        assertThat(workspace.resolve("logs")).doesNotExist();
    }

    @Test
    void workspaceSnapshotOfMissingLogFileWritesEmptySlice() {
        Path workspace = tempDir.resolve("ws-empty");
        serviceFor(tempDir.resolve("no.log")).writeWorkspaceSnapshot(workspace);
        assertThat(workspace.resolve("logs").resolve("app.log")).exists();
    }
}
