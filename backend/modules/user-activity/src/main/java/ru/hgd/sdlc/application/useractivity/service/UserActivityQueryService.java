package ru.hgd.sdlc.application.useractivity.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.useractivity.model.CategorySettings;
import ru.hgd.sdlc.application.useractivity.model.UserActivityPage;
import ru.hgd.sdlc.application.useractivity.model.UserActivityQuery;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySummary;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;
import ru.hgd.sdlc.domain.useractivity.JournalUnavailableException;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Чтение журнала. Доступ имеют только администратор и аудитор, оба видят все события
 * всех пользователей; для остальных журнал закрыт.
 * <p>
 * Отказ хранилища при чтении — не внутренняя ошибка: список, выгрузка и сверка отвечают отказом
 * с кодом {@code audit_journal_unavailable}, а сводка деградирует до счётчиков доставки.
 */
@Service
public class UserActivityQueryService {

    private static final Logger log = LoggerFactory.getLogger(UserActivityQueryService.class);

    static final int MAX_LIMIT = 200;
    public static final int EXPORT_LIMIT = 10_000;
    static final Duration SUMMARY_WINDOW = Duration.ofHours(24);

    private final UserActivityRepository repository;
    private final UserActivitySettingsCache settings;
    private final UserActivityWriter writer;
    private final ClockPort clock;

    public UserActivityQueryService(UserActivityRepository repository,
                                    UserActivitySettingsCache settings,
                                    UserActivityWriter writer,
                                    ClockPort clock) {
        this.repository = repository;
        this.settings = settings;
        this.writer = writer;
        this.clock = clock;
    }

    public boolean canViewAll(User viewer) {
        return viewer != null && viewer.isEnabled()
                && (viewer.hasGlobalRole(GlobalRole.ADMIN) || viewer.hasGlobalRole(GlobalRole.AUDITOR));
    }

    public UserActivityPage list(UserActivityQuery query, User viewer) {
        UserActivityQuery validated = validate(query, viewer);
        int limit = clampLimit(validated.getLimit(), MAX_LIMIT);
        UserActivityCursor cursor = validated.getCursor() == null || validated.getCursor().isBlank()
                ? null : UserActivityCursor.decode(validated.getCursor());
        List<UserActivityEventEntity> events = read(() -> repository.findEvents(toFilter(validated, cursor), limit + 1));
        boolean hasMore = events.size() > limit;
        List<UserActivityEventEntity> items = hasMore ? events.subList(0, limit) : events;
        String nextCursor = hasMore ? UserActivityCursor.encode(items.get(items.size() - 1)) : null;
        return new UserActivityPage(List.copyOf(items), nextCursor);
    }

    public UserActivitySummary summary(User viewer) {
        requireViewer(viewer);
        Instant since = clock.now().minus(SUMMARY_WINDOW);
        UserActivityQuery base = validate(UserActivityQuery.builder().from(since).build(), viewer);
        try {
            long total = repository.countEvents(toFilter(base, null));
            long failedLogins = repository.countEvents(toFilter(base.toBuilder()
                    .categories(Set.of()).eventTypes(Set.of(UserActivityType.LOGIN_FAILED.name())).build(), null));
            long scheduled = repository.countEvents(toFilter(base.toBuilder()
                    .categories(Set.of()).eventTypes(Set.of(UserActivityType.SCHEDULER_MUTATION.name())).build(), null));
            List<CategorySettings> categories = allCategorySettings();
            // тип без захвата — не «выключен», его нельзя включить; страница объясняет это отдельно
            List<String> disabled = categories.stream()
                    .filter(category -> category.captureAvailable() && !category.enabled())
                    .map(category -> category.category().key())
                    .toList();
            return new UserActivitySummary(true, total, failedLogins, scheduled, disabled, writer.failedCount(),
                    writer.lostCount(), writer.pendingCount(), categories);
        } catch (RuntimeException unreadable) {
            // журнал не читается: страница всё равно узнаёт, сколько событий ждёт хранилища и сколько потеряно
            log.warn("user_activity_summary_unreadable error={}", reason(unreadable));
            return new UserActivitySummary(false, null, null, null, null, writer.failedCount(),
                    writer.lostCount(), writer.pendingCount(), List.of());
        }
    }

    /** Выгрузка журнала (в пределах лимита). */
    public List<UserActivityEventEntity> export(UserActivityQuery query, User viewer) {
        UserActivityQuery validated = validate(query, viewer);
        return read(() -> repository.findEvents(toFilter(validated, null), EXPORT_LIMIT));
    }

    /** Чтение журнала: отказ хранилища — отказ с понятным клиенту кодом, а не внутренняя ошибка. */
    private static <T> T read(Supplier<T> query) {
        try {
            return query.get();
        } catch (RuntimeException unreadable) {
            // одна строка без стектрейса: отказ повторяется на каждом чтении, пока хранилище не вернётся
            log.warn("user_activity_journal_unreadable error={}", reason(unreadable));
            throw new JournalUnavailableException(JournalUnavailableException.READ_MESSAGE, unreadable);
        }
    }

    private static String reason(RuntimeException failure) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) {
            return failure.getClass().getSimpleName();
        }
        int lineEnd = message.indexOf('\n');
        return lineEnd < 0 ? message : message.substring(0, lineEnd);
    }

    /** Проверяет право на журнал и приводит фильтры запроса к известным типам и категориям. */
    private UserActivityQuery validate(UserActivityQuery query, User viewer) {
        requireViewer(viewer);
        UserActivityQuery source = query != null ? query : UserActivityQuery.builder().build();
        Set<ActivityCategory> categories = source.getCategories() == null || source.getCategories().isEmpty()
                ? EnumSet.noneOf(ActivityCategory.class) : EnumSet.copyOf(source.getCategories());
        Set<String> types = new LinkedHashSet<>();
        if (source.getEventTypes() != null) {
            for (String type : source.getEventTypes()) {
                UserActivityType parsed = parseType(type);
                if (parsed == null) {
                    throw new ValidationException("Unknown event type: " + type);
                }
                types.add(parsed.name());
            }
        }
        return source.toBuilder()
                .eventTypes(types.isEmpty() ? null : Set.copyOf(types))
                .categories(categories.isEmpty() ? null : Set.copyOf(categories))
                .build();
    }

    private void requireViewer(User viewer) {
        if (canViewAll(viewer)) {
            return;
        }
        throw new ForbiddenException(viewer == null
                ? "Authentication is required to view user activity"
                : "User activity journal is available to administrators and auditors only", "ADMIN, AUDITOR");
    }

    private UserActivityEventFilter toFilter(UserActivityQuery query, UserActivityCursor cursor) {
        List<String> eventTypes = new ArrayList<>();
        if (query.getEventTypes() != null) {
            eventTypes.addAll(query.getEventTypes());
        }
        if (query.getCategories() != null) {
            for (UserActivityType type : UserActivityType.values()) {
                if (query.getCategories().contains(type.category()) && !eventTypes.contains(type.name())) {
                    eventTypes.add(type.name());
                }
            }
        }
        return new UserActivityEventFilter(
                query.getUserId(),
                eventTypes.isEmpty() ? null : eventTypes,
                query.getProjectId(),
                query.getEntityType(),
                query.getEntityId(),
                query.getResult(),
                query.getFrom(),
                query.getTo(),
                query.getSearch(),
                cursor == null ? null : cursor.occurredAt(),
                cursor == null ? null : cursor.seq()
        );
    }

    private List<CategorySettings> allCategorySettings() {
        return Arrays.stream(ActivityCategory.values()).map(settings::get).toList();
    }

    static int clampLimit(int limit, int max) {
        if (limit <= 0) {
            return 50;
        }
        return Math.min(limit, max);
    }

    private static UserActivityType parseType(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.strip().toUpperCase(Locale.ROOT);
        for (UserActivityType type : UserActivityType.values()) {
            if (type.name().equals(normalized)) {
                return type;
            }
        }
        return null;
    }
}
