package ru.hgd.sdlc.application.applogs.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.applogs.config.AppLogsProperties;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.Optional;

/**
 * Движок follow-tail лога приложения.
 *
 * <p>Файл лога не настраивается отдельно — берётся стандартный {@code logging.file.name}
 * (пусто/blank → файловое логирование выключено, все публичные методы отдают disabled).
 * Слой не знает про SSE: контроллер спрашивает {@link #tick} и сам решает, какой кадр
 * отправить клиенту.
 */
@Service
public class AppLogTailService {
    private static final Logger log = LoggerFactory.getLogger(AppLogTailService.class);

    private final Environment environment;
    private final AppLogsProperties properties;

    public AppLogTailService(Environment environment, AppLogsProperties properties) {
        this.environment = environment;
        this.properties = properties;
    }

    /**
     * Активный файл лога: {@code logging.file.name}, приведённый к абсолютному пути.
     * Пусто (в тестовом профиле — {@code ""}) → Optional.empty().
     */
    public Optional<Path> activeLogFile() {
        String value = environment.getProperty("logging.file.name");
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(Path.of(value).toAbsolutePath().normalize());
    }

    /**
     * Хвост файла: окно {@code [max(0, size-cap), size)}. Если окно начинается
     * посреди строки (байт перед ним — не {@code \n}), голова выравнивается до
     * первого {@code \n} в окне. Хвост окна НЕ выравнивается: последняя недописанная
     * строка остаётся в срезе, а {@code endOffset} указывает в EOF — дозаписанная
     * часть строки доедет следующим тиком дельтой.
     */
    public Tail readTail(Path file, int capBytes) throws IOException {
        long size = Files.size(file);
        long from = Math.max(0L, size - capBytes);
        byte[] window = readRange(file, from, size);
        int head = startsMidLine(file, from) ? indexAfterFirstNewline(window) : 0;
        String content = new String(window, head, window.length - head, StandardCharsets.UTF_8);
        return new Tail(from > 0, content, size);
    }

    /**
     * Один тик follow-tail.
     *
     * <ul>
     *   <li>файла нет → {@link TickType#MISS} (клиент ничего не получает, состояние
     *       «файл пропадал» запоминается контроллером и форсирует reset при возврате);</li>
     *   <li>{@code size < lastOffset} или файл исчезал-появился → {@link TickType#RESET}
     *       со свежим хвостом (ролловер логбека);</li>
     *   <li>новые строки → {@link TickType#LOG}: потребляем до последнего {@code \n},
     *       недописанная строка ждёт следующего тика; строка длиннее окна целиком
     *       режется на части, чтобы стрим не завис навсегда.</li>
     * </ul>
     */
    public Tick tick(Path file, long lastOffset, boolean previousTickMissed) {
        if (!Files.exists(file)) {
            return Tick.missed(lastOffset);
        }
        try {
            long size = Files.size(file);
            if (previousTickMissed || size < lastOffset) {
                Tail tail = readTail(file, properties.getTailBytes());
                return new Tick(TickType.RESET, tail.content(), tail.endOffset(), tail.endOffset(), tail.truncated());
            }
            if (size <= lastOffset) {
                return Tick.idle(lastOffset);
            }
            long limit = Math.min(size, lastOffset + properties.getMaxDeltaBytes());
            byte[] window = readRange(file, lastOffset, limit);
            int consumed = consumedLineDelimitedBytes(window);
            if (consumed == 0 && window.length >= properties.getMaxDeltaBytes()) {
                // строка длиннее окна: без этого стрим завис бы на ней навсегда,
                // клиент склеивает куски конкатенацией; срез добиваем до границы
                // целого UTF-8 символа, чтобы склейка не рождала U+FFFD
                consumed = utf8CompleteBytes(window);
            }
            if (consumed <= 0) {
                return Tick.idle(lastOffset);
            }
            String content = new String(window, 0, consumed, StandardCharsets.UTF_8);
            return new Tick(TickType.LOG, content, lastOffset + consumed, size, false);
        } catch (IOException ex) {
            log.debug("Failed to read app log delta at {}: {}", file, ex.getMessage());
            return Tick.missed(lastOffset);
        }
    }

    /**
     * Срез хвоста в воркспейс ассистента: {@code workspace/logs/app.log} ← хвост
     * {@code workspaceTailBytes}, файл помечается r--r--r--. Выключено или ошибка —
     * тихий no-op: срез вспомогательный и не должен ронять turn ассистента.
     */
    public void writeWorkspaceSnapshot(Path workspaceRoot) {
        Optional<Path> file = activeLogFile();
        if (file.isEmpty()) {
            return;
        }
        try {
            Tail tail;
            try {
                tail = readTail(file.get(), properties.getWorkspaceTailBytes());
            } catch (NoSuchFileException ex) {
                // логгер ещё не создал файл: пустой срез, чтобы скилл видел актуальное «лога нет»
                tail = new Tail(false, "", 0L);
            }
            Path target = workspaceRoot.resolve("logs").resolve("app.log");
            Files.createDirectories(target.getParent());
            restoreWritable(target);
            Files.writeString(target, tail.content(), StandardCharsets.UTF_8);
            markReadOnly(target);
        } catch (IOException ex) {
            log.debug("Failed to write app log snapshot into workspace {}: {}",
                    workspaceRoot, ex.toString());
        }
    }

    // ---- внутреннее ----

    /** Начинается ли окно посреди строки: байт перед from не '\n' (для from==0 — начало файла). */
    private boolean startsMidLine(Path file, long from) throws IOException {
        if (from <= 0) {
            return false;
        }
        byte[] previous = readRange(file, from - 1, from);
        return previous.length == 1 && previous[0] != '\n';
    }

    /** Чтение диапазона [from, to) позиционными read — без seek-состояния, потокобезопасно. */
    private byte[] readRange(Path file, long from, long to) throws IOException {
        int length = (int) (to - from);
        if (length <= 0) {
            return new byte[0];
        }
        ByteBuffer buffer = ByteBuffer.allocate(length);
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            while (buffer.hasRemaining()) {
                if (channel.read(buffer, from + buffer.position()) < 0) {
                    break; // файл усох между Files.size и read — отдаём что есть
                }
            }
        }
        return Arrays.copyOfRange(buffer.array(), 0, buffer.position());
    }

    /** Индекс байта после первого \n: 0, если переводов строк в окне нет. */
    private static int indexAfterFirstNewline(byte[] window) {
        for (int i = 0; i < window.length; i++) {
            if (window[i] == '\n') {
                return i + 1;
            }
        }
        return 0;
    }

    /**
     * Длина окна без хвостового неполного UTF-8 символа: недописанный многобайтовый
     * символ (до 4 байт) откладывается на следующий тик, чтобы дельта никогда не
     * резала символ посередине.
     */
    private static int utf8CompleteBytes(byte[] window) {
        int cut = window.length;
        if (cut == 0 || (window[cut - 1] & 0x80) == 0) {
            return cut; // ASCII-хвост — символ завершён
        }
        int lead = cut - 1;
        while (lead > 0 && (window[lead] & 0xC0) == 0x80 && cut - lead < 4) {
            lead--; // байты-продолжения (10xxxxxx) позади
        }
        int b = window[lead] & 0xFF;
        if ((b & 0xC0) != 0xC0) {
            return lead; // дошли не до lead-байта — отрезаем болтающиеся байты-продолжения
        }
        int expected = (b & 0xE0) == 0xC0 ? 2 : (b & 0xF0) == 0xE0 ? 3 : 4;
        return cut - lead >= expected ? cut : lead;
    }

    /** Сколько байт с головы окна укладывается в целые строки (до последнего \n). */
    private static int consumedLineDelimitedBytes(byte[] window) {
        for (int i = window.length - 1; i >= 0; i--) {
            if (window[i] == '\n') {
                return i + 1;
            }
        }
        return 0;
    }

    /** Прошлый срез помечен r--r--r--: вернуть write-bit перед перезаписью. */
    private void restoreWritable(Path target) {
        try {
            if (Files.exists(target)) {
                Files.setPosixFilePermissions(target, PosixFilePermissions.fromString("rw-r--r--"));
            }
        } catch (UnsupportedOperationException | IOException ignored) {
            // best-effort: не-POSIX FS не имеет модели прав
        }
    }

    private void markReadOnly(Path snapshotFile) {
        try {
            Files.setPosixFilePermissions(snapshotFile, PosixFilePermissions.fromString("r--r--r--"));
        } catch (UnsupportedOperationException | IOException ignored) {
            // best-effort: не-POSIX FS не имеет модели прав
        }
    }

    // ---- кадры ----

    /**
     * Хвост файла: content — срез с выровненной головой, endOffset — докуда дочитали
     * (для follow-tail-дельт равно размеру файла на момент чтения).
     */
    public record Tail(boolean truncated, String content, long endOffset) {}

    /** Тип одного тика follow-tail. */
    public enum TickType { MISS, IDLE, LOG, RESET }

    /** Результат тика: для RESET поля size/truncated/content описывают свежий хвост. */
    public record Tick(TickType type, String content, long nextOffset, long size, boolean truncated) {
        public static Tick idle(long offset) {
            return new Tick(TickType.IDLE, "", offset, 0L, false);
        }

        public static Tick missed(long offset) {
            return new Tick(TickType.MISS, "", offset, 0L, false);
        }
    }
}
