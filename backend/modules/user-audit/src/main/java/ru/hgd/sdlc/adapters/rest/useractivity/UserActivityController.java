package ru.hgd.sdlc.adapters.rest.useractivity;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import ru.hgd.sdlc.adapters.http.useractivity.ActivityErrorCodes;
import ru.hgd.sdlc.application.authz.UserActivityAccess;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;
import ru.hgd.sdlc.application.useractivity.model.ActivityRequestContext;
import ru.hgd.sdlc.application.useractivity.model.UserActivityQuery;
import ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestContextPort;
import ru.hgd.sdlc.application.useractivity.service.UserActivityQueryService;
import ru.hgd.sdlc.application.useractivity.service.UserActivityQueryService.UserActivityExport;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;

@RequiredArgsConstructor
@RestController
public class UserActivityController {

    static final String LIST_PATH = "/api/user-activity";
    static final String SUMMARY_PATH = LIST_PATH + "/summary";
    static final String EXPORT_PATH = LIST_PATH + "/export";
    /** Карточка записи: в пути — номер строки журнала. */
    static final String CARD_PATH = LIST_PATH + "/{eventId}";
    static final String CARD_VARIABLE = "eventId";
    static final String ACTORS_PATH = LIST_PATH + "/actors";
    private static final String NOT_FOUND_MESSAGE = "User activity event is not found";
    private static final String EXPORT_ACTION = "user_activity.export.csv";
    private static final String SUMMARY_ACTION = "user_activity.summary";
    /** Сводка, которую журнал не смог сосчитать, — неудачное чтение, а не успех. */
    private static final String JOURNAL_UNAVAILABLE_CODE = "journal_unavailable";

    private final UserActivityQueryService queryService;
    private final UserActivityRecorder recorder;
    private final UserActivityRestMapper mapper;
    /** Контекст запроса для события выгрузки: берётся до старта потока — в нити потока запроса не видно. */
    private final ActivityRequestContextPort requestContext;

    @GetMapping(LIST_PATH)
    public UserActivityRestMapper.UserActivityPageResponse list(
            @RequestParam(name = "user", required = false) String user,
            @RequestParam(name = "types", required = false) String types,
            @RequestParam(name = "categories", required = false) String categories,
            @RequestParam(name = "project_id", required = false) String projectId,
            @RequestParam(name = "entity_type", required = false) String entityType,
            @RequestParam(name = "entity_id", required = false) String entityId,
            @RequestParam(name = "result", required = false) String result,
            @RequestParam(name = "from", required = false) String from,
            @RequestParam(name = "to", required = false) String to,
            @RequestParam(name = "q", required = false) String search,
            @RequestParam(name = "cursor", required = false) String cursor,
            @RequestParam(name = "limit", required = false) Integer limit,
            @RequestParam(name = "page", required = false) Integer page,
            @RequestParam(name = "size", required = false) Integer size,
            @AuthenticationPrincipal User viewer) {
        // сначала право читать журнал, затем разбор фильтров: неверный фильтр не превращает чужой
        // запрос в строку журнала о чтении
        queryService.requireViewer(viewer);
        UserActivityQuery query = toQuery(user, types, categories, projectId, entityType, entityId, result, from, to, search);
        // страница по номеру (page, size) — как в списке запусков; cursor и limit листают прежним способом
        return mapper.toPageResponse(queryService.list(
                query.toBuilder().cursor(cursor).limit(limit == null ? 50 : limit).page(page).size(size).build(), viewer));
    }

    /**
     * Карточка записи журнала по номеру строки ({@code seq} — им же список называет показанные строки).
     * Право — как у списка: аудитору строка приходит целиком, той же записью, что в его списке, остальным —
     * только факт записи. Записи нет или номер не разбирается — «не найдено». Событие доступа к журналу
     * пишет перехватчик — одно на запрос.
     */
    @GetMapping(CARD_PATH)
    public UserActivityRestMapper.UserActivityItemResponse card(
            @PathVariable(CARD_VARIABLE) String eventId,
            @AuthenticationPrincipal User viewer) {
        // право читать журнал — до разбора адреса, как у списка: отказ в доступе записывает перехватчик
        queryService.requireViewer(viewer);
        UserActivityEventEntity event = queryService.card(parseSeq(eventId), viewer);
        return mapper.toItemResponse(event, !queryService.canViewContext(viewer));
    }

    /**
     * Субъекты записанных событий — для выбора фильтра {@code user}: логин и записанное имя, недавние сверху.
     * Отвечает на вопрос «кто» — это контекст событий, поэтому закрыт читателю факта до любого чтения.
     */
    @GetMapping(ACTORS_PATH)
    public List<UserActivityRestMapper.UserActivityActorResponse> actors(
            @RequestParam(name = "q", required = false) String search,
            @RequestParam(name = "limit", required = false) Integer limit,
            @AuthenticationPrincipal User viewer) {
        return mapper.toActorResponses(queryService.actors(search, limit, viewer));
    }

    /** Номер строки в адресе карточки; иной текст — той же «не найдено», что отсутствующая строка. */
    private static long parseSeq(String eventId) {
        try {
            return Long.parseLong(eventId.strip());
        } catch (NumberFormatException notANumber) {
            throw new NotFoundException(NOT_FOUND_MESSAGE);
        }
    }

    @GetMapping(SUMMARY_PATH)
    public UserActivityRestMapper.UserActivitySummaryResponse summary(@AuthenticationPrincipal User user) {
        UserActivityRestMapper.UserActivitySummaryResponse summary = mapper.toSummaryResponse(queryService.summary(user));
        // чтение журнала не должно зависеть от записи в него: при отказе хранилища сводка отвечает
        // счётчиками ожидания (counts_available = false, когда таблица не читается), а обращение ждёт в очереди записи
        recorder.recordAfterRequest(journalEvent(UserActivityType.JOURNAL_ACCESSED, SUMMARY_ACTION, user)
                .result(summary.countsAvailable() ? ActivityResult.SUCCESS : ActivityResult.FAILURE)
                .errorCode(summary.countsAvailable() ? null : JOURNAL_UNAVAILABLE_CODE)
                .build());
        return summary;
    }

    /**
     * Выгрузка журнала в CSV — потоком. Ответ начинается заголовками, строки пишутся страницами по курсору:
     * в памяти одна страница, файл целиком не собирается. Фильтры те же, что у списка. Файл ограничен
     * пределом строк ({@link UserActivityQueryService#EXPORT_LIMIT}) и пределом байт
     * ({@link AuditJournalDefaults.Query#EXPORT_MAX_BYTES}): строка пишется целиком и только пока файл
     * с ней укладывается в предел; достигнув любого предела, файл заканчивается без ошибки ответа.
     * <p>
     * Заголовки ставятся до первой строки, и только те, что известны до неё:
     * <ul>
     *   <li>{@code X-Export-Masked: true} — читателю закрыты контекст и данные, их столбцы —
     *       {@link UserActivityCsvWriter#MASKED};</li>
     *   <li>{@code X-Export-Truncated: true} — выборка по тем же фильтрам больше предела строк: файл
     *       заведомо обрезан, и это известно до потока. Иначе заголовка нет вовсе: обрезку пределом байт
     *       до потока не узнать, и ответ не обещает ни «не обрезан», ни полноты. Отсутствие заголовка —
     *       не признак полного файла;</li>
     *   <li>числа строк и суммы файла в заголовках нет: они известны после последней строки.</li>
     * </ul>
     * Итог выгрузки знает только событие {@code user_activity.export.csv} — фильтры, {@code rows},
     * {@code truncated}, {@code bytes} и {@code sha256} файла, {@code first_seq}/{@code last_seq}. Оно
     * пишется в той же нити сразу после последней строки, с контекстом запроса, взятым до старта потока.
     * <p>
     * Отказ до ответа — право, фильтр, нечитаемое хранилище — как у списка: код ошибки клиенту и событие
     * о неудаче без файла. Сбой после начала ответа — хранилище отказало на следующей странице или клиент
     * оборвал приём — тоже событие о неудаче: с числом строк, размером и суммой того, что ушло в поток.
     * Исключение уходит фреймворку: ответ уже начат со статусом 200, изменить его нельзя, и клиент
     * не получает вида целого файла.
     */
    @GetMapping(EXPORT_PATH)
    public ResponseEntity<StreamingResponseBody> export(
            @RequestParam(name = "user", required = false) String user,
            @RequestParam(name = "types", required = false) String types,
            @RequestParam(name = "categories", required = false) String categories,
            @RequestParam(name = "project_id", required = false) String projectId,
            @RequestParam(name = "entity_type", required = false) String entityType,
            @RequestParam(name = "entity_id", required = false) String entityId,
            @RequestParam(name = "result", required = false) String result,
            @RequestParam(name = "from", required = false) String from,
            @RequestParam(name = "to", required = false) String to,
            @RequestParam(name = "q", required = false) String search,
            @AuthenticationPrincipal User viewer) {
        // право читать журнал — до разбора фильтров: событие о неудачной выгрузке пишет только тот, кому она доступна
        queryService.requireViewer(viewer);
        // фильтры попытки известны до чтения: они нужны и событию о неудачной выгрузке
        Map<String, Object> filters = filters(user, types, categories, projectId, entityType, entityId, result, from, to,
                search);
        final UserActivityExport export;
        try {
            // первая страница читается здесь, пока ответ не начат: нечитаемое хранилище — отказ с кодом, как у списка
            export = queryService.export(
                    toQuery(user, types, categories, projectId, entityType, entityId, result, from, to, search), viewer);
        } catch (RuntimeException failure) {
            recordExportFailure(failure, filters, viewer);
            throw failure;
        }
        // контекст запроса — до старта потока: поток пишется в другой нити, где запрос уже не виден
        final ActivityRequestContext context = requestContext.current().orElse(null);
        StreamingResponseBody body = out -> stream(out, export, filters, viewer, context);
        // выгрузка без контекста и данных названа заголовком; число строк и сумма файла в заголовки не попадают
        ResponseEntity.BodyBuilder response = ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"user-activity.csv\"");
        // обрезка пределом строк известна заранее — заголовок говорит о ней до потока и не ставится иначе
        if (export.overLimit()) {
            response.header(EXPORT_TRUNCATED_HEADER, Boolean.TRUE.toString());
        }
        if (export.masked()) {
            response.header(EXPORT_MASKED_HEADER, Boolean.TRUE.toString());
        }
        return response.body(body);
    }

    /**
     * Файл обрезан пределом строк. Ставится до потока и только тогда, когда обрезка известна заранее;
     * когда предел достигнут уже в потоке, клиент узнаёт это из события {@code user_activity.export.csv}.
     */
    static final String EXPORT_TRUNCATED_HEADER = "X-Export-Truncated";
    /** Выгрузка отдана без контекста и данных строк: их видит только аудитор. */
    static final String EXPORT_MASKED_HEADER = "X-Export-Masked";
    /**
     * Пишет страницы выгрузки в поток ответа и оставляет событие о выгрузке — в той же нити, сразу после
     * последней строки. Сбой посреди потока тоже оставляет событие: о неудаче, с тем, что успело уйти
     * клиенту, — а исключение уходит фреймворку.
     */
    private void stream(OutputStream out, UserActivityExport export, Map<String, Object> filters, User viewer,
                        ActivityRequestContext context) throws IOException {
        UserActivityCsvWriter csv = new UserActivityCsvWriter(out, export.masked(), AuditJournalDefaults.Query.EXPORT_MAX_BYTES);
        final boolean truncated;
        try {
            truncated = copy(csv, export);
            csv.flush();
        } catch (IOException | RuntimeException failure) {
            recordExportFailure(failure, filters, viewer, context, export, csv);
            throw failure;
        }
        recorder.recordAfterRequest(exportEvent(viewer, context)
                .details(exportDetails(filters, export, csv, truncated))
                .build());
    }

    /**
     * Страницы выгрузки — в файл строка за строкой; прочитанная страница уходит клиенту до чтения следующей.
     *
     * @return обрезан ли файл: либо строка не уложилась в предел байт, либо вынесен весь предел строк,
     *         а выборка за ним ещё есть
     */
    private static boolean copy(UserActivityCsvWriter csv, UserActivityExport export) throws IOException {
        List<UserActivityEventEntity> page = export.page();
        while (!page.isEmpty()) {
            for (UserActivityEventEntity event : page) {
                if (!csv.writeRow(event)) {
                    // строка не уложилась в предел байт: она и всё после неё остаются за пределом
                    return true;
                }
            }
            csv.flush();
            page = export.nextPage();
        }
        // предел строк выборка не переступает: файл обрезан им, только когда за ним есть ещё строки
        return csv.rows() >= UserActivityQueryService.EXPORT_LIMIT && export.overLimit();
    }

    /**
     * Неудачная выгрузка — тоже событие: кто, с какими фильтрами и с какой ошибкой; содержимого в нём нет.
     * Отказ в доступе записывает перехватчик событием {@code ACCESS_DENIED} — второго события не нужно.
     */
    private void recordExportFailure(RuntimeException failure, Map<String, Object> filters, User viewer) {
        recordExportFailure(failure, filters, viewer, null, null, null);
    }

    /**
     * Неудача выгрузки — до ответа или посреди потока. До ответа файла нет: в событии одни фильтры.
     * Посреди потока событие называет то, что успело уйти клиенту, — строки, размер и сумму.
     *
     * @param context контекст запроса, взятый до старта потока; null — неудача до потока, рекордер возьмёт текущий
     */
    private void recordExportFailure(Exception failure, Map<String, Object> filters, User viewer,
                                     ActivityRequestContext context, UserActivityExport export, UserActivityCsvWriter csv) {
        if (failure instanceof ForbiddenException) {
            return;
        }
        recordFailure(UserActivityType.EXPORT, EXPORT_ACTION, viewer, context,
                ActivityErrorCodes.of(failure, 500), exportDetails(filters, export, csv, false));
    }

    /** Неудачное действие с журналом: результат «ошибка» и стабильный код причины. */
    private void recordFailure(UserActivityType type, String action, User viewer, ActivityRequestContext context,
                               String errorCode, Map<String, Object> details) {
        recorder.recordAfterRequest(journalEvent(type, action, viewer)
                .context(context)
                .result(ActivityResult.FAILURE)
                .errorCode(errorCode)
                .details(details)
                .build());
    }

    /** Строка события о самом журнале: объект — журнал, актёр — читающий. */
    private static UserActivityRecord.UserActivityRecordBuilder journalEvent(UserActivityType type, String action,
                                                                             User viewer) {
        return UserActivityRecord.builder()
                .type(type)
                .action(action)
                .userId(viewer == null ? null : viewer.getUsername())
                .displayName(viewer == null ? null : viewer.getDisplayName())
                .entityType(UserActivityHttpInterceptor.JOURNAL_ID)
                .entityId(UserActivityHttpInterceptor.JOURNAL_ID)
                .entityTitle(UserActivityHttpInterceptor.JOURNAL_TITLE);
    }

    /** Строка события выгрузки: объект — журнал, актёр — выгружающий, контекст — тот, что взят до старта потока. */
    private static UserActivityRecord.UserActivityRecordBuilder exportEvent(User viewer, ActivityRequestContext context) {
        return journalEvent(UserActivityType.EXPORT, EXPORT_ACTION, viewer).context(context);
    }

    /**
     * Что вынесено: число строк, обрезан ли файл, размер и SHA-256 файла — по ним файл позже
     * связывают с этим событием, — номера первой и последней строки и фильтры. Поисковая строка —
     * только длиной: в ней может быть секрет.
     *
     * @param export    открытая выгрузка; null — отказ до ответа, файла нет
     * @param csv       файл, начатый в потоке; null — файла нет
     * @param truncated за пределом строк или байт остались строки, которых в файле нет
     */
    private static Map<String, Object> exportDetails(Map<String, Object> filters, UserActivityExport export,
                                                     UserActivityCsvWriter csv, boolean truncated) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("format", "csv");
        details.put("rows", csv == null ? 0 : csv.rows());
        details.put("truncated", truncated);
        details.put("filters", filters);
        // выгрузка без контекста и данных — тоже факт: по нему файл отличают от полного
        if (export != null && export.masked()) {
            details.put("masked", true);
        }
        if (csv != null) {
            details.put("bytes", csv.bytes());
            details.put("sha256", csv.sha256());
            
            putSeq(details, "first_seq", csv.firstSeq());
            putSeq(details, "last_seq", csv.lastSeq());
        }
        return details;
    }

    private static void putSeq(Map<String, Object> details, String key, OptionalLong seq) {
        if (seq.isPresent() && seq.getAsLong() > 0) {
            details.put(key, seq.getAsLong());
        }
    }

    /** Фильтры выгрузки или чтения журнала: только заданные. */
    private static Map<String, Object> filters(String user, String types, String categories, String projectId,
                                               String entityType, String entityId, String result,
                                               String from, String to, String search) {
        Map<String, Object> filters = new LinkedHashMap<>();
        putFilter(filters, "user", user);
        putFilter(filters, "types", types);
        putFilter(filters, "categories", categories);
        putFilter(filters, "project_id", projectId);
        putFilter(filters, "entity_type", entityType);
        putFilter(filters, "entity_id", entityId);
        putFilter(filters, "result", result);
        putFilter(filters, "from", from);
        putFilter(filters, "to", to);
        String normalizedSearch = blankToNull(search);
        if (normalizedSearch != null) {
            filters.put("q_length", normalizedSearch.length());
        }
        return filters;
    }

    private static void putFilter(Map<String, Object> filters, String name, String value) {
        String normalized = blankToNull(value);
        if (normalized != null) {
            filters.put(name, normalized);
        }
    }

    private UserActivityQuery toQuery(String user, String types, String categories, String projectId,
                                      String entityType, String entityId, String result,
                                      String from, String to, String search) {
        return UserActivityQuery.builder()
                .userId(blankToNull(user))
                .eventTypes(split(types))
                .categories(parseCategories(categories))
                .projectId(parseUuid(projectId, "project_id"))
                .entityType(blankToNull(entityType))
                .entityId(blankToNull(entityId))
                .result(parseResult(result))
                .from(parseInstant(from, "from"))
                .to(parseInstant(to, "to"))
                .search(blankToNull(search))
                .build();
    }

    private static Set<ActivityCategory> parseCategories(String value) {
        Set<String> parts = split(value);
        if (parts == null) {
            return null;
        }
        Set<ActivityCategory> categories = new LinkedHashSet<>();
        for (String part : parts) {
            ActivityCategory category = ActivityCategory.fromKey(part);
            if (category == null) {
                throw new ValidationException("Unknown activity category: " + part);
            }
            categories.add(category);
        }
        return categories;
    }

    private static ActivityResult parseResult(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return ActivityResult.valueOf(value.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("result must be one of SUCCESS, FAILURE, DENIED");
        }
    }

    private static UUID parseUuid(String value, String field) {
        String normalized = blankToNull(value);
        if (normalized == null) {
            return null;
        }
        try {
            return UUID.fromString(normalized);
        } catch (IllegalArgumentException ex) {
            throw new ValidationException(field + " must be a UUID");
        }
    }

    private static Instant parseInstant(String value, String field) {
        String normalized = blankToNull(value);
        if (normalized == null) {
            return null;
        }
        try {
            Instant parsed = Instant.parse(normalized);
            // база не хранит такие даты: отказ проверки, а не «журнал недоступен»
            if (parsed.isBefore(java.time.OffsetDateTime.MIN.toInstant())
                    || parsed.isAfter(java.time.OffsetDateTime.MAX.toInstant())) {
                throw new ValidationException(field + " is out of range");
            }
            return parsed;
        } catch (DateTimeParseException ex) {
            throw new ValidationException(field + " must be an ISO-8601 instant");
        }
    }

    private static Set<String> split(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        Set<String> parts = new LinkedHashSet<>();
        for (String part : Arrays.asList(value.split(","))) {
            String trimmed = part.strip();
            if (!trimmed.isEmpty()) {
                parts.add(trimmed);
            }
        }
        return parts;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
