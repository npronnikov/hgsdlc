package ru.hgd.sdlc.application.useractivity.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.Properties;
import java.util.UUID;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;

/**
 * Метка состояния писателя на локальном диске — единственное свидетельство потерь при падении
 * процесса: дискового буфера у журнала нет, и что ждало хранилища в момент гибели, знает только
 * она. Метка пишется на старте и снимается корректной остановкой: найденная при следующем старте
 * без отметки остановки, она значит, что прошлый запуск не остановился (kill -9, нехватка памяти,
 * потеря узла). Пока идёт сбой доставки, в ней хранится число ждущих событий.
 * <p>
 * Здесь же хранятся итоги сбоёв, чьё событие хранилище ещё не приняло — свои и перенесённые из
 * прошлых запусков. Итог покидает метку только записанным в хранилище: остановка, после которой
 * итог ещё ждёт, оставляет метку с отметкой {@code report_pending}.
 * <p>
 * Один файл на узел в каталоге состояния. Ошибка диска не мешает журналу: метка — свидетельство,
 * а не условие записи.
 */
final class DeliveryStateMarker {

    private static final Logger log = LoggerFactory.getLogger(DeliveryStateMarker.class);
    private static final ObjectMapper JSON = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();
    private static final TypeReference<List<UserActivityWriter.DeliveryReport>> REPORT_LIST = new TypeReference<>() {
    };
    private static final String FILE_SUFFIX = ".marker";
    /** Остановка корректна, но её итоги ещё не приняты хранилищем: они сохранены в метке. */
    private static final String STOP_REPORT_PENDING = "report_pending";
    private static final PreviousStop CLEAN = new PreviousStop(Kind.CLEAN, 0, null, null, null, List.of());

    /** Чем закончился прошлый запуск, по метке, найденной на старте. */
    record PreviousStop(Kind kind, int lastKnownPending, Instant startedAt, Instant updatedAt,
                        Instant firstFailureAt, List<UserActivityWriter.DeliveryReport> reports) {
        PreviousStop {
            reports = reports == null ? List.of() : List.copyOf(reports);
        }
    }

    enum Kind {
        /** Метки не было: прошлый запуск остановился корректно. */
        CLEAN,
        /** Метка осталась без отметки остановки: прошлый запуск не остановился, потеря возможна, её размер неизвестен. */
        UNCLEAN,
        /** Остановка была корректной, но её итоги не приняты хранилищем и сохранены в метке. */
        REPORT_PENDING
    }

    private final Path file;
    private final String node;
    /** Текущее состояние на диске. */
    private Properties state;
    private long lastPendingWriteNanos;
    /** Итоги, чьё событие хранилище ещё не приняло. */
    private final List<UserActivityWriter.DeliveryReport> pendingReports = new ArrayList<>();
    /** Потеря, итог которой сохранить не удалось: метка остаётся свидетелем некорректной остановки. */
    private boolean unsavedLoss;
    private boolean stoppedCleanly;
    /** Другой работающий процесс держит метку с тем же именем узла: файл не трогаем. */
    private boolean foreign;

    private DeliveryStateMarker(Path file, String node) {
        this.file = file;
        this.node = node;
    }

    /** Метка в каталоге состояния; пустой или недоступный каталог — без метки. */
    static DeliveryStateMarker open(String stateDir, String node) {
        if (stateDir == null || stateDir.isBlank()) {
            return new DeliveryStateMarker(null, node);
        }
        try {
            Path dir = Path.of(stateDir.strip());
            Files.createDirectories(dir);
            return new DeliveryStateMarker(dir.resolve(fileName(node)), node);
        } catch (RuntimeException | IOException failure) {
            log.warn("user_activity_state_marker_disabled dir={} error={}", stateDir, reason(failure));
            return new DeliveryStateMarker(null, node);
        }
    }

    /** Имя узла бывает длинным и с знаками, которых нет в именах файлов: остаётся безопасная часть и хеш целого. */
    static String fileName(String node) {
        String name = node == null ? "" : node.replaceAll("[^A-Za-z0-9._-]", "_");
        if (name.length() > 48) {
            name = name.substring(0, 48);
        }
        return name + "-" + digest(node == null ? "" : node) + FILE_SUFFIX;
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8))).substring(0, 12);
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 unavailable", missing);
        }
    }

    /** Включена ли метка: каталог задан и файл принадлежит этому процессу. */
    synchronized boolean enabled() {
        return file != null && !foreign;
    }

    /**
     * Читает, чем закончился прошлый запуск, и перезаписывает метку новым запуском — без отметки
     * остановки, пока она не произошла, и с итогами, которые хранилище ещё не приняло. Метка чужого
     * работающего процесса не читается и не перезаписывается: узлы с одним именем в журнале не различить.
     */
    synchronized PreviousStop begin() {
        if (!enabled()) {
            return CLEAN;
        }
        Properties found = read();
        if (found != null && heldByAnotherProcess(found)) {
            log.error("user_activity_state_marker_shared file={} pid={} node={}", file, found.getProperty("pid"), node);
            foreign = true;
            return CLEAN;
        }
        state = new Properties();
        state.setProperty("node", node);
        state.setProperty("started_at", Instant.now().toString());
        state.setProperty("pending", "0");
        lastPendingWriteNanos = System.nanoTime();
        PreviousStop previous = found == null ? CLEAN : stopOf(found);
        pendingReports.clear();
        pendingReports.addAll(previous.reports());
        write();
        return previous;
    }

    /** Событие итога записано в хранилище: метка больше его не хранит. */
    synchronized void reportDelivered(UUID eventId) {
        if (!pendingReports.removeIf(report -> eventId.equals(report.eventId()))) {
            return;
        }
        if (state == null) {
            return;
        }
        if (pendingReports.isEmpty() && stoppedCleanly) {
            remove();
        } else {
            write();
        }
    }

    /** Итог, чьё событие хранилище не приняло: он остаётся в метке, пока его не запишет повтор либо следующий запуск. */
    synchronized void reportUndelivered(UserActivityWriter.DeliveryReport report) {
        if (report == null) {
            unsavedLoss = true;
            return;
        }
        UUID eventId = report.eventId();
        pendingReports.removeIf(pending -> eventId.equals(pending.eventId()));
        if (pendingReports.size() >= AuditJournalDefaults.Writer.MAX_PENDING_REPORTS) {
            UserActivityWriter.DeliveryReport dropped = pendingReports.remove(0);
            // потеря названа счётом и типами: поимённо потерянные знает сам итог, журнал приложения — нет
            log.error("user_activity_delivery_report_dropped reason={} closed_at={} lost_events={} lost_by_type={}",
                    dropped.reason(), dropped.closedAt(), dropped.lostEvents(), dropped.lostByType());
        }
        pendingReports.add(report);
        if (state != null) {
            if (stoppedCleanly) {
                state.setProperty("stop", STOP_REPORT_PENDING);
            }
            write();
        }
    }

    /** Состояние доставки: сколько событий ждёт хранилища и когда начался сбой (null — сбоя нет). */
    synchronized void pending(int events, Instant firstFailureAt, boolean force) {
        if (!enabled() || state == null) {
            return;
        }
        long now = System.nanoTime();
        if (!force && now - lastPendingWriteNanos < TimeUnit.MILLISECONDS.toNanos(AuditJournalDefaults.Writer.PENDING_REFRESH_MILLIS)) {
            return;
        }
        lastPendingWriteNanos = now;
        state.setProperty("pending", Integer.toString(Math.max(0, events)));
        if (firstFailureAt == null) {
            state.remove("first_failure_at");
        } else {
            state.setProperty("first_failure_at", firstFailureAt.toString());
        }
        write();
    }

    /**
     * Корректная остановка: метка снимается, если хранилище приняло всё, включая итоги сбоев.
     * Ждущие итогы остаются в метке с отметкой остановки; потеря без итога оставляет метку без
     * отметки — следующий запуск сообщит о ней как о некорректной остановке.
     */
    synchronized void cleanStop() {
        stoppedCleanly = true;
        if (!enabled() || state == null) {
            return;
        }
        if (!pendingReports.isEmpty()) {
            state.setProperty("stop", STOP_REPORT_PENDING);
            write();
        } else if (!unsavedLoss) {
            remove();
        }
    }

    private void remove() {
        try {
            Files.deleteIfExists(file);
        } catch (IOException failure) {
            log.warn("user_activity_state_marker_not_removed file={} error={}", file, reason(failure));
        }
    }

    private boolean heldByAnotherProcess(Properties found) {
        long pid;
        try {
            pid = Long.parseLong(found.getProperty("pid", ""));
        } catch (NumberFormatException notANumber) {
            return false;
        }
        long own = ProcessHandle.current().pid();
        if (pid == own) {
            return false;
        }
        // номер процесса мог достаться другой программе: сверяется и момент её запуска; метка без момента
        // (прежний выпуск) или процесс, момент запуска которого не узнать, считается чужой — как прежде
        Instant startedAt = instantOf(found, "process_started_at");
        return ProcessHandle.of(pid).map(process -> process.isAlive()
                && (startedAt == null || process.info().startInstant().map(start -> start.equals(startedAt)).orElse(true)))
                .orElse(false);
    }

    /** Метка без отметки остановки — свидетельство некорректной остановки, какие бы итоги она ни хранила. */
    private PreviousStop stopOf(Properties found) {
        int pending;
        try {
            pending = Integer.parseInt(found.getProperty("pending", "0"));
        } catch (NumberFormatException notANumber) {
            pending = 0;
        }
        Instant startedAt = instantOf(found, "started_at");
        Instant updatedAt = instantOf(found, "updated_at");
        Instant firstFailureAt = instantOf(found, "first_failure_at");
        String stored = found.getProperty("reports");
        if (stored == null) {
            // прежний выпуск хранил один итог
            stored = found.getProperty("report");
        }
        List<UserActivityWriter.DeliveryReport> reports = new ArrayList<>();
        boolean readable = true;
        if (stored != null) {
            try {
                reports.addAll(stored.stripLeading().startsWith("[")
                        ? JSON.readValue(stored, REPORT_LIST)
                        : List.of(JSON.readValue(stored, UserActivityWriter.DeliveryReport.class)));
            } catch (JsonProcessingException unreadable) {
                // сохранённый итог не читается: о потере известно лишь то, что она была
                readable = false;
                log.warn("user_activity_state_marker_report_unreadable file={} error={}", file, reason(unreadable));
            }
        }
        boolean clean = readable && !reports.isEmpty() && STOP_REPORT_PENDING.equals(found.getProperty("stop"));
        return new PreviousStop(clean ? Kind.REPORT_PENDING : Kind.UNCLEAN, pending, startedAt, updatedAt,
                firstFailureAt, reports);
    }

    private static Instant instantOf(Properties properties, String key) {
        String value = properties.getProperty(key);
        if (value == null) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (RuntimeException unreadable) {
            return null;
        }
    }

    /** Прочитанная метка; null — метки нет. Нечитаемая метка считается оставленной: остановка не была корректной. */
    private Properties read() {
        Properties found = new Properties();
        try (InputStream input = Files.newInputStream(file)) {
            found.load(input);
        } catch (NoSuchFileException absent) {
            return null;
        } catch (IOException unreadable) {
            log.warn("user_activity_state_marker_unreadable file={} error={}", file, reason(unreadable));
            found.setProperty("stop", "");
        }
        return found;
    }

    /** Целиком и атомарно: наполовину записанная метка не должна выглядеть как метка упавшего процесса. */
    private void write() {
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            state.setProperty("pid", Long.toString(ProcessHandle.current().pid()));
            ProcessHandle.current().info().startInstant().ifPresent(start -> state.setProperty("process_started_at", start.toString()));
            state.setProperty("updated_at", Instant.now().toString());
            if (pendingReports.isEmpty()) {
                state.remove("reports");
            } else {
                state.setProperty("reports", JSON.writeValueAsString(pendingReports));
            }
            try (OutputStream output = Files.newOutputStream(temporary)) {
                state.store(output, "user activity delivery state");
            }
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException notAtomic) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException failure) {
            log.warn("user_activity_state_marker_write_failed file={} error={}", file, reason(failure));
        }
    }

    private static String reason(Throwable failure) {
        String message = failure.getMessage();
        String text = message == null || message.isBlank() ? failure.getClass().getSimpleName() : message;
        // одна строка: в сообщении исключения доступа к данным бывает весь оператор
        int lineEnd = text.indexOf('\n');
        return lineEnd < 0 ? text : text.substring(0, lineEnd);
    }
}
