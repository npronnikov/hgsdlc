package ru.hgd.sdlc.adapters.rest.useractivity;

import ru.hgd.sdlc.application.useractivity.service.UserActivityEventMapper;
import ru.hgd.sdlc.application.useractivity.service.UserActivityFacts;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.OptionalLong;
import java.util.Set;

/**
 * Выгрузка журнала в CSV: разделитель «;» (Excel с русской локалью), кавычки по RFC 4180,
 * UTF-8 с BOM, чтобы Excel сразу определял кодировку. Ячейка, начинающаяся с символа формулы,
 * предваряется апострофом: таблица не выполняет её как формулу.
 * <p>
 * Столбцы у выгрузки одни и те же для любого читателя. Тому, кто видит только факт записи
 * (не аудитор), столбцы контекста и данных уходят с отметкой {@value #MASKED}: пустая ячейка
 * читалась бы как «значения не было». Столбцы факта — те же поля, что факт записи в ответе списка
 * ({@link UserActivityFacts#FIELDS}): у файла и у ответа один состав видимого.
 * <p>
 * Файл пишется в выходной поток строка за строкой и нигде не собирается целиком. Писатель знает
 * о файле только факты события о выгрузке: число строк, размер в байтах, сумму SHA-256 написанного
 * и номера первой и последней строки цепочки — и считает их при записи. Предел байт держится
 * по строкам: строка пишется целиком и только пока файл с ней укладывается в предел.
 */
final class UserActivityCsvWriter {

    /** Отметка в столбце, скрытом читателю без права на контекст и данные. */
    static final String MASKED = "[masked]";

    static final String[] HEADER = {
            "occurred_at", "seq", "user_id", "username_snapshot", "event_type", "category", "action",
            "entity_type", "entity_id", "entity_title", "project_id", "result", "error_code",
            "ip", "user_agent", "http_method", "http_path", "status_code", "on_behalf_of",
            "is_scheduled", "coalesce_count", "details_json",
            "request_id", "session_id", "auth_method", "source_node", "error_message", "schema_version"
    };

    /** Столбцы факта записи — поля факта из ответа списка; всё остальное — контекст и данные события. */
    private static final Set<String> FACT_COLUMNS = Set.copyOf(UserActivityFacts.FIELDS);

    private final OutputStream out;
    private final boolean masked;
    private final long maxBytes;
    private final MessageDigest digest = newDigest();
    /** Ушло в поток байт — вместе с BOM и строкой заголовка. */
    private long bytes;
    private long rows;
    /** Номера строк цепочки в файле: наименьший и наибольший. */
    private long firstSeq = Long.MAX_VALUE;
    private long lastSeq = Long.MIN_VALUE;
    private boolean headerWritten;
    private String sha256;

    /**
     * @param out      выходной поток ответа
     * @param masked   строки отдаются читателю, которому закрыты контекст и данные
     * @param maxBytes предел размера файла в байтах — вместе с BOM и строкой заголовка
     */
    UserActivityCsvWriter(OutputStream out, boolean masked, long maxBytes) {
        this.out = out;
        this.masked = masked;
        this.maxBytes = maxBytes;
    }

    /**
     * Пишет строку события целиком.
     *
     * @return {@code false} — строка не уложилась в предел байт и не записана; файл заканчивается
     *         на предыдущей строке, а следующие строки остаются за пределом
     */
    boolean writeRow(UserActivityEventEntity event) throws IOException {
        headerIfNeeded();
        byte[] line = row(event).getBytes(StandardCharsets.UTF_8);
        if (bytes + line.length > maxBytes) {
            return false;
        }
        write(line);
        rows++;
        // строка без номера (записана до появления цепочки) в диапазон не входит
        if (event.getSeq() > 0) {
            firstSeq = Math.min(firstSeq, event.getSeq());
            lastSeq = Math.max(lastSeq, event.getSeq());
        }
        return true;
    }

    /** Отдаёт написанное клиенту. Файл начинается заголовком, даже если строк событий не было. */
    void flush() throws IOException {
        headerIfNeeded();
        out.flush();
    }

    /** Число строк события в файле — без строки заголовка. */
    long rows() {
        return rows;
    }

    /** Размер файла в байтах — то, что ушло в поток. */
    long bytes() {
        return bytes;
    }

    /** SHA-256 байт, ушедших в поток; считается при записи, а не по собранному файлу. */
    String sha256() {
        if (sha256 == null) {
            sha256 = HexFormat.of().formatHex(digest.digest());
        }
        return sha256;
    }

    /** Номер первой строки цепочки в файле — наименьший из вынесенных; пусто — нумерованных строк нет. */
    OptionalLong firstSeq() {
        return firstSeq == Long.MAX_VALUE ? OptionalLong.empty() : OptionalLong.of(firstSeq);
    }

    /** Номер последней строки цепочки в файле — наибольший из вынесенных; пусто — нумерованных строк нет. */
    OptionalLong lastSeq() {
        return lastSeq == Long.MIN_VALUE ? OptionalLong.empty() : OptionalLong.of(lastSeq);
    }

    /** BOM и строка заголовка — первой строкой файла, один раз. */
    private void headerIfNeeded() throws IOException {
        if (!headerWritten) {
            write(("\uFEFF" + String.join(";", HEADER) + "\r\n").getBytes(StandardCharsets.UTF_8));
            headerWritten = true;
        }
    }

    private void write(byte[] line) throws IOException {
        out.write(line);
        // сумма и счёт — после записи: файлом считается только то, что поток принял
        digest.update(line);
        bytes += line.length;
    }

    private String row(UserActivityEventEntity event) {
        StringBuilder line = new StringBuilder(256);
        for (int i = 0; i < HEADER.length; i++) {
            if (i > 0) {
                line.append(';');
            }
            String column = HEADER[i];
            line.append(cell(masked && !FACT_COLUMNS.contains(column) ? MASKED : value(event, column)));
        }
        return line.append("\r\n").toString();
    }

    private static String value(UserActivityEventEntity event, String column) {
        return switch (column) {
            // без значения ячейка пустая: String.valueOf(null) писал бы в неё текст «null»
            case "occurred_at" -> text(event.getOccurredAt());
            case "seq" -> text(event.getSeq());
            case "user_id" -> event.getUserId();
            case "username_snapshot" -> event.getUsernameSnapshot();
            case "event_type" -> text(event.getEventType());
            case "category" -> event.getEventType().category().key();
            case "action" -> event.getAction();
            case "entity_type" -> event.getEntityType();
            case "entity_id" -> event.getEntityId();
            case "entity_title" -> event.getEntityTitleSnapshot();
            // без проекта ячейка пустая: String.valueOf(null) писал бы в неё текст «null»
            case "project_id" -> event.getProjectId() == null ? null : event.getProjectId().toString();
            case "result" -> text(event.getResult());
            case "error_code" -> event.getErrorCode();
            case "ip" -> event.getIp();
            case "user_agent" -> event.getUserAgent();
            case "http_method" -> event.getHttpMethod();
            case "http_path" -> event.getHttpPath();
            case "status_code" -> event.getStatusCode() == null ? null : String.valueOf(event.getStatusCode());
            case "on_behalf_of" -> event.getOnBehalfOf();
            case "is_scheduled" -> text(event.isScheduled());
            case "coalesce_count" -> text(event.getCoalesceCount());
            case "details_json" -> event.getDetailsJson();
            case "request_id" -> event.getRequestId();
            case "session_id" -> event.getSessionId();
            case "auth_method" -> event.getAuthMethod();
            case "source_node" -> event.getSourceNode();
            case "error_message" -> event.getErrorMessage();
            // версия схемы — своя у каждой строки: в таблицу попадают и записи других версий контракта
            case "schema_version" -> text(UserActivityEventMapper.schemaVersion(event));
            default -> null;
        };
    }

    /** Текст значения либо пустая ячейка: null даёт пустую, а не текст «null». */
    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String cell(String value) {
        if (value == null) {
            return "";
        }
        // первым знакам ячейки таблица верит и тогда, когда перед ними стоят пробелы
        int first = 0;
        while (first < value.length() && Character.isWhitespace(value.charAt(first))) {
            first++;
        }
        if (first < value.length() && "=+-@".indexOf(value.charAt(first)) >= 0) {
            value = "'" + value;
        }
        if (value.indexOf(';') >= 0 || value.indexOf('"') >= 0 || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
            return '"' + value.replace("\"", "\"\"") + '"';
        }
        return value;
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 not available", ex);
        }
    }
}
