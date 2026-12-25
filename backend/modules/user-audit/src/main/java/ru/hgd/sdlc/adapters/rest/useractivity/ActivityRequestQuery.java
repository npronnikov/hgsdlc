package ru.hgd.sdlc.adapters.rest.useractivity;

import jakarta.servlet.http.HttpServletRequest;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.adapters.http.useractivity.ActivityResponseFacts;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;

/**
 * Параметры запроса в событии журнала: чем задан показанный объект, выборка или окно чтения.
 * Хранятся только разрешённые значения — идентификаторы, логические значения, целые числа и слова
 * закрытых перечислений; путь, свободный текст и произвольный фильтр журнал не хранит. Поисковая
 * строка хранится только длиной и отпечатком — в ней бывает секрет без распознаваемого формата.
 */
final class ActivityRequestQuery {

    /** Имя параметра поиска в окне чтения журнала: хранится длиной и отпечатком, как и прочий поиск. */
    private static final String JOURNAL_SEARCH = "q";
    private static final List<String> JOURNAL_FILTER_PARAMS = List.of(
            "user", "types", "categories", "project_id", "entity_type", "entity_id", "result", "from", "to", JOURNAL_SEARCH);
    /** Параметры окна чтения журнала: страница по номеру ({@code page}, {@code size}) либо по курсору ({@code limit}, {@code cursor}). */
    private static final List<String> JOURNAL_WINDOW_PARAMS = List.of("page", "size", "limit");
    private static final String CURSOR_PARAM = "cursor";
    /** Параметры, меняющиеся при каждом опросе (страница, курсор, окно времени): в событии просмотра их нет. */
    private static final List<String> POLLING_PARAMS = List.of("limit", "cursor", "page", "size", "offset", "from", "to");
    /** Параметры свободного текста (поиск): в журнале — только длина, как у поиска по самому журналу. */
    private static final Set<String> TEXT_SEARCH_PARAMS = Set.of("q", "search", "query", "term");
    /** Параметры-перечисления (статус, тип, сортировка): значение — слова из знаков перечисления, не текст. */
    private static final Set<String> ENUM_PARAMS = Set.of("status", "state", "result", "type", "types", "category",
            "categories", "kind", "mode", "scope", "role", "roles", "source", "sort", "order", "direction", "level");
    private static final Pattern ENUM_TOKEN = Pattern.compile("[A-Za-z0-9_-]{1,48}");
    private static final Pattern INSTANT = Pattern.compile("\\d{4}-\\d{2}-\\d{2}T[0-9:.]{8,}(Z|[+-]\\d{2}:\\d{2})?");
    /** Результаты фильтра чтения журнала — имена констант: другой текст результатом не был. */
    private static final Set<String> RESULTS = Arrays.stream(ActivityResult.values())
            .map(result -> result.name().toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());

    private final ActivitySearchFingerprint searchFingerprint;

    ActivityRequestQuery(ActivitySearchFingerprint searchFingerprint) {
        this.searchFingerprint = searchFingerprint;
    }

    /**
     * Разрешённые параметры, которыми задан показанный объект: без пустых и постраничных. Имя параметра —
     * из закрытого списка ({@code id}, {@code …_id}, {@code …_canonical_name}, перечисления) либо значение —
     * логическое или целое; всё остальное в журнал не попадает.
     */
    Map<String, Object> of(HttpServletRequest request) {
        Map<String, Object> query = new LinkedHashMap<>();
        for (Map.Entry<String, String[]> parameter : request.getParameterMap().entrySet()) {
            String name = parameter.getKey();
            String value = first(parameter.getValue());
            if (value == null || query.size() >= AuditJournalDefaults.Http.MAX_QUERY_PARAMS
                    || POLLING_PARAMS.contains(name)) {
                continue;
            }
            if (TEXT_SEARCH_PARAMS.contains(name)) {
                query.put(name + "_length", value.length());
                continue;
            }
            putAllowed(query, name, value);
        }
        return query;
    }

    /** Разрешённое значение параметра: идентификатор, логическое значение, целое число или слова перечисления. */
    private static void putAllowed(Map<String, Object> query, String name, String value) {
        String text = value.strip();
        if (isIdentifierName(name)) {
            if (ActivityRequestFacts.isIdentifierText(text)) {
                query.put(name, text);
            }
            return;
        }
        if (text.equals("true") || text.equals("false")) {
            query.put(name, Boolean.valueOf(text));
            return;
        }
        try {
            query.put(name, Long.parseLong(text));
            return;
        } catch (NumberFormatException notANumber) {
            // не число: остаётся проверить слово перечисления
        }
        if (ENUM_PARAMS.contains(name) && isEnumTokens(text)) {
            query.put(name, text);
        }
    }

    /** {@code id}, {@code …_id}, {@code …_ids}, {@code …_uuid} и каноническое имя — то, чем объект называют. */
    private static boolean isIdentifierName(String name) {
        return name.equals("id") || name.endsWith("_id") || name.endsWith("_ids") || name.endsWith("_uuid")
                || name.endsWith("_canonical_name");
    }

    /** Список слов перечисления через запятую: строчные буквы, цифры, знак подчёркивания и дефис. */
    private static boolean isEnumTokens(String value) {
        for (String token : value.split(",")) {
            if (token.isBlank() || !ENUM_TOKEN.matcher(token.strip()).matches()) {
                return false;
            }
        }
        return true;
    }

    /** Фильтры чтения журнала: только заданные; поиск — длиной и отпечатком, прочее маскируется. */
    void putJournalFilters(HttpServletRequest request, Map<String, Object> details) {
        for (String parameter : JOURNAL_FILTER_PARAMS) {
            String value = request.getParameter(parameter);
            if (value == null || value.isBlank()) {
                continue;
            }
            if (JOURNAL_SEARCH.equals(parameter)) {
                // в поисковой строке может оказаться секрет, который ищут в журнале: хранятся её длина и отпечаток
                details.put("q_length", value.length());
                details.put("q_hash", searchFingerprint.of(value));
            } else {
                // фильтр хранится только словом закрытого перечисления или идентификатором: произвольный текст — нет
                String stored = filterValue(parameter, value.strip());
                if (stored != null) {
                    details.put(parameter, stored);
                }
            }
        }
    }

    /**
     * Окно чтения журнала: страница по номеру ({@code page}, {@code size}) либо продолжение по курсору
     * ({@code limit}, номер строки {@code cursor_seq}). Сам курсор — непрозрачная строка
     * (закодированные момент и номер строки) — в журнале не хранится. Отклонённое значение — не факт чтения.
     */
    static void putJournalWindow(HttpServletRequest request, Map<String, Object> details) {
        for (String parameter : JOURNAL_WINDOW_PARAMS) {
            String value = request.getParameter(parameter);
            Long number = value == null || value.isBlank() ? null : longOrNull(value);
            if (number != null) {
                details.put(parameter, number);
            }
        }
        Long cursorSeq = cursorSeq(request.getParameter(CURSOR_PARAM));
        if (cursorSeq != null) {
            details.put("cursor_seq", cursorSeq);
        }
        Long total = ActivityResponseFacts.total(request);
        if (total != null) {
            details.put("total", total);
        }
    }

    /** Страница после первой: задан курсор или номер страницы больше нуля. */
    static boolean furtherPage(HttpServletRequest request) {
        String cursor = request.getParameter(CURSOR_PARAM);
        if (cursor != null && !cursor.isBlank()) {
            return true;
        }
        String page = request.getParameter("page");
        if (page == null || page.isBlank()) {
            return false;
        }
        try {
            return Integer.parseInt(page.strip()) > 0;
        } catch (NumberFormatException notANumber) {
            return false;
        }
    }

    /** Первое значение параметра; null — параметра нет, он без значений или с пустым значением. */
    static String first(String[] values) {
        return values == null || values.length == 0 || values[0] == null || values[0].isBlank() ? null : values[0];
    }

    private static Long longOrNull(String value) {
        try {
            return Long.parseLong(value.strip());
        } catch (NumberFormatException notANumber) {
            return null;
        }
    }

    /** Значение фильтра чтения журнала: момент, категория, результат, иначе — слово-идентификатор; null — не хранится. */
    private static String filterValue(String parameter, String value) {
        if (INSTANT.matcher(value).matches()) {
            return value;
        }
        if ("categories".equals(parameter)) {
            return isEnumTokens(value) ? value : null;
        }
        if ("result".equals(parameter)) {
            return RESULTS.contains(value.toLowerCase(Locale.ROOT)) ? value.toLowerCase(Locale.ROOT) : null;
        }
        return ActivityRequestFacts.isIdentifierText(value) ? value : null;
    }

    /** Номер строки, с которой курсор продолжает чтение; null — курсора нет или он не разобрался. */
    private static Long cursorSeq(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        try {
            String decoded = new String(Base64.getUrlDecoder().decode(cursor.strip()), StandardCharsets.UTF_8);
            return Long.parseLong(decoded.substring(decoded.lastIndexOf('|') + 1));
        } catch (IllegalArgumentException notACursor) {
            return null;
        }
    }
}
