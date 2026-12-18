package ru.hgd.sdlc.adapters.rest.useractivity;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.useractivity.model.UserActivityIntegrityReport;
import ru.hgd.sdlc.application.useractivity.model.UserActivityQuery;
import ru.hgd.sdlc.application.useractivity.service.UserActivityIntegrityService;
import ru.hgd.sdlc.application.useractivity.service.UserActivityQueryService;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@RestController
public class UserActivityController {

    static final String LIST_PATH = "/api/user-activity";
    static final String EXPORT_PATH = "/api/user-activity/export";
    static final String INTEGRITY_PATH = "/api/user-activity/integrity";
    /** Журнал — объект событий о самом себе; тип же отличает выгрузку журнала от прочих выгрузок. */
    private static final String JOURNAL = UserActivityHttpInterceptor.JOURNAL_ID;
    private static final String JOURNAL_TITLE = UserActivityHttpInterceptor.JOURNAL_TITLE;

    private final UserActivityQueryService queryService;
    private final UserActivityIntegrityService integrityService;
    private final AuthorizationService authorization;
    private final UserActivityRecorder recorder;
    private final UserActivityRestMapper mapper;

    public UserActivityController(UserActivityQueryService queryService,
                                  UserActivityIntegrityService integrityService,
                                  AuthorizationService authorization,
                                  UserActivityRecorder recorder,
                                  UserActivityRestMapper mapper) {
        this.queryService = queryService;
        this.integrityService = integrityService;
        this.authorization = authorization;
        this.recorder = recorder;
        this.mapper = mapper;
    }

    /**
     * Сверка цепочки журнала — только администратору. Обращение записывается, как и другие
     * чтения журнала, но уже после ответа: проверка не должна зависеть от записи о ней.
     * Нечитаемый журнал — отказ 503 {@code audit_journal_unavailable}: сверке нечего вернуть.
     */
    @GetMapping(INTEGRITY_PATH)
    public UserActivityRestMapper.IntegrityResponse integrity(@AuthenticationPrincipal User user) {
        authorization.requireUserActivityIntegrityCheck(user);
        UserActivityIntegrityReport report = integrityService.readReport();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("intact", report.intact());
        details.put("problem_count", report.problemCount());
        recorder.recordAfterRequest(UserActivityRecord.builder()
                .type(UserActivityType.JOURNAL_ACCESSED)
                .action("user_activity.integrity")
                .userId(user == null ? null : user.getUsername())
                .displayName(user == null ? null : user.getDisplayName())
                .entityType(JOURNAL)
                .entityId(JOURNAL)
                .entityTitle(JOURNAL_TITLE)
                .details(details)
                .build());
        return mapper.toIntegrityResponse(report);
    }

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
            @AuthenticationPrincipal User viewer) {
        UserActivityQuery query = toQuery(user, types, categories, projectId, entityType, entityId, result, from, to, search);
        return mapper.toPageResponse(queryService.list(
                query.toBuilder().cursor(cursor).limit(limit == null ? 50 : limit).build(), viewer));
    }

    @GetMapping("/api/user-activity/summary")
    public UserActivityRestMapper.UserActivitySummaryResponse summary(@AuthenticationPrincipal User user) {
        UserActivityRestMapper.UserActivitySummaryResponse summary = mapper.toSummaryResponse(queryService.summary(user));
        // чтение журнала не должно зависеть от записи в него: при отказе хранилища сводка отвечает
        // счётчиками ожидания (counts_available = false, когда таблица не читается), а обращение ждёт в очереди записи
        recorder.recordAfterRequest(UserActivityRecord.builder()
                .type(UserActivityType.JOURNAL_ACCESSED)
                .action("user_activity.summary")
                .userId(user == null ? null : user.getUsername())
                .displayName(user == null ? null : user.getDisplayName())
                .entityType(JOURNAL)
                .entityId(JOURNAL)
                .entityTitle(JOURNAL_TITLE)
                .build());
        return summary;
    }

    @GetMapping(EXPORT_PATH)
    public ResponseEntity<byte[]> export(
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
        List<UserActivityEventEntity> events = queryService.export(
                toQuery(user, types, categories, projectId, entityType, entityId, result, from, to, search), viewer);
        recorder.recordAfterRequest(UserActivityRecord.builder()
                .type(UserActivityType.EXPORT)
                .action("user_activity.export.csv")
                .userId(viewer == null ? null : viewer.getUsername())
                .displayName(viewer == null ? null : viewer.getDisplayName())
                .entityType(JOURNAL)
                .entityId(JOURNAL)
                .entityTitle(JOURNAL_TITLE)
                .details(exportDetails(user, types, categories, projectId, entityType, entityId, result, from, to,
                        search, events.size()))
                .build());
        // выгрузка ограничена: клиент узнаёт из заголовков, сколько строк вынесено и обрезана ли выгрузка
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"user-activity.csv\"")
                .header(EXPORT_ROWS_HEADER, Integer.toString(events.size()))
                .header(EXPORT_TRUNCATED_HEADER, Boolean.toString(events.size() >= UserActivityQueryService.EXPORT_LIMIT))
                .body(UserActivityCsvWriter.write(events));
    }

    /** Число строк в выгрузке и признак того, что она обрезана по пределу выгрузки. */
    static final String EXPORT_ROWS_HEADER = "X-Export-Rows";
    static final String EXPORT_TRUNCATED_HEADER = "X-Export-Truncated";

    /** Что именно вынесено: фильтры выгрузки. Поисковая строка — только длиной: в ней может быть секрет. */
    private static Map<String, Object> exportDetails(String user, String types, String categories, String projectId,
                                                      String entityType, String entityId, String result,
                                                      String from, String to, String search, int rows) {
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
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("format", "csv");
        details.put("rows", rows);
        details.put("truncated", rows >= UserActivityQueryService.EXPORT_LIMIT);
        details.put("filters", filters);
        return details;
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
            return Instant.parse(normalized);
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
