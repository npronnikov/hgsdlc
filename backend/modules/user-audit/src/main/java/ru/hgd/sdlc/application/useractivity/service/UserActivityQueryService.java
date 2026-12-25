package ru.hgd.sdlc.application.useractivity.service;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.authz.IdentityAuthorization;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.useractivity.model.UserActivityActor;
import ru.hgd.sdlc.application.useractivity.model.CategorySettings;
import ru.hgd.sdlc.application.useractivity.model.UserActivityPage;
import ru.hgd.sdlc.application.useractivity.model.UserActivityQuery;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySummary;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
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
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;

/**
 * Чтение журнала. Доступ имеют только администратор и аудитор, оба видят все события всех пользователей;
 * для остальных журнал закрыт.
 * <p>
 * Контекст и данные события — кто, над чем, откуда и что именно изменилось — открыты только аудитору.
 * Администратор без роли аудитора видит факт записи (время, класс действия, результат и статус ответа)
 * и отбирать строки может только по типу, результату и времени: выборка по пользователю, проекту,
 * сущности или свободным поиском отвечает на вопрос «кто и над чем» и тоже закрыта. Такому читателю
 * хранилище отдаёт из базы только столбцы факта ({@link UserActivityFacts#COLUMNS}).
 * <p>
 * Отказ хранилища при чтении — не внутренняя ошибка: список, выгрузка и сверка отвечают отказом
 * с кодом {@code audit_journal_unavailable}, а сводка деградирует до счётчиков доставки.
 */
@Service
@RequiredArgsConstructor
public class UserActivityQueryService {

    private static final Logger log = LoggerFactory.getLogger(UserActivityQueryService.class);

    public static final int EXPORT_LIMIT = 10_000;

    /** Субъекты для фильтра журнала: сколько отвечает по умолчанию, предел размера и предел длины текста поиска. */
    public static final int ACTORS_DEFAULT_LIMIT = 20;
    public static final int ACTORS_MAX_LIMIT = 50;
    public static final int ACTOR_SEARCH_MAX_LENGTH = 200;

    private final UserActivityRepository repository;
    private final UserActivitySettingsCache settings;
    private final UserActivityWriter writer;
    private final ClockPort clock;

    public boolean canViewAll(User viewer) {
        return viewer != null && viewer.isEnabled()
                && (viewer.hasGlobalRole(GlobalRole.ADMIN) || viewer.hasGlobalRole(GlobalRole.AUDITOR));
    }

    /** Видит ли читатель контекст и данные событий: только аудитор. */
    public boolean canViewContext(User viewer) {
        return IdentityAuthorization.isAuditor(viewer);
    }

    public UserActivityPage list(UserActivityQuery query, User viewer) {
        UserActivityQuery validated = validate(query, viewer);
        boolean masked = !canViewContext(viewer);
        if (validated.getPage() != null) {
            return page(validated, Math.max(validated.getPage(), 0), masked);
        }
        int limit = clampLimit(validated.getLimit(), AuditJournalDefaults.Query.MAX_LIMIT);
        UserActivityCursor cursor = validated.getCursor() == null || validated.getCursor().isBlank()
                ? null : UserActivityCursor.decode(validated.getCursor());
        List<UserActivityEventEntity> events = read(() -> rows(toFilter(validated, cursor), limit + 1, masked));
        boolean hasMore = events.size() > limit;
        List<UserActivityEventEntity> items = hasMore ? events.subList(0, limit) : events;
        String nextCursor = hasMore ? UserActivityCursor.encode(items.get(items.size() - 1)) : null;
        return new UserActivityPage(visible(items, masked), nextCursor, null, null, null, masked);
    }

    /**
     * Страница по номеру — как в списке запусков: {@code size} строк, начиная с {@code page}-й с нуля,
     * и общее число строк выборки, по нему страница рисует номера. Курсор сохранён и здесь: клиент,
     * листающий прежним способом, продолжает со строки после последней на странице.
     */
    private UserActivityPage page(UserActivityQuery query, int page, boolean masked) {
        int size = clampLimit(query.getSize() == null ? query.getLimit() : query.getSize(), AuditJournalDefaults.Query.MAX_LIMIT);
        UserActivityEventFilter filter = toFilter(query, null);
        long offset = (long) page * size;
        List<UserActivityEventEntity> items =
                read(() -> rows(filter, (int) Math.min(offset, Integer.MAX_VALUE), size, masked));
        long total = read(() -> repository.countEvents(filter));
        String nextCursor = !items.isEmpty() && offset + items.size() < total
                ? UserActivityCursor.encode(items.get(items.size() - 1)) : null;
        return new UserActivityPage(visible(items, masked), nextCursor, total, page, size, masked);
    }

    public UserActivitySummary summary(User viewer) {
        requireViewer(viewer);
        Instant since = clock.now().minus(AuditJournalDefaults.Query.SUMMARY_WINDOW);
        UserActivityQuery base = validate(UserActivityQuery.builder().from(since).build(), viewer);
        try {
            long total = repository.countEvents(toFilter(base, null));
            long failedLogins = repository.countEvents(toFilter(base.toBuilder()
                    .categories(Set.of()).eventTypes(Set.of(UserActivityType.LOGIN_FAILED.name())).build(), null));
            List<CategorySettings> categories = allCategorySettings();
            // тип без захвата — не «выключен», его нельзя включить; страница объясняет это отдельно
            List<String> disabled = categories.stream()
                    .filter(category -> category.captureAvailable() && !category.enabled())
                    .map(category -> category.category().key())
                    .toList();
            return new UserActivitySummary(true, total, failedLogins, disabled, writer.failedCount(),
                    writer.lostCount(), writer.droppedCount(), writer.pendingCount(), categories);
        } catch (RuntimeException unreadable) {
            // журнал не читается: страница всё равно узнаёт, сколько событий ждёт хранилища и сколько потеряно
            log.warn("user_activity_summary_unreadable error={}", reason(unreadable));
            return new UserActivitySummary(false, null, null, null, writer.failedCount(),
                    writer.lostCount(), writer.droppedCount(), writer.pendingCount(), List.of());
        }
    }

    /**
     * Открывает выгрузку журнала: проверяет право и фильтры, читает первую страницу и узнаёт у хранилища,
     * больше ли выборка предела строк ({@link #EXPORT_LIMIT}) — обрезка файла пределом строк тогда
     * известна ещё до первой строки ответа. Дальше страницы читаются по курсору
     * ({@link UserActivityExport#nextPage()}), по одной в памяти: выгрузка не собирается ни в памяти,
     * ни в одном запросе к хранилищу.
     * <p>
     * Первая страница читается здесь, пока ответ не начат: нечитаемое хранилище отказывает выгрузке
     * кодом {@code audit_journal_unavailable}, как списку. Отказ на следующей странице случается уже
     * в потоке ответа — его записывает контроллер.
     */
    public UserActivityExport export(UserActivityQuery query, User viewer) {
        UserActivityQuery validated = validate(query, viewer);
        boolean masked = !canViewContext(viewer);
        return read(() -> {
            UserActivityRepository.UserActivityEventFilter filter = toFilter(validated, null);
            // выборка из стольких строк, сколько предел, целиком помещается и обрезанной не считается
            boolean overLimit = repository.countEvents(filter) > EXPORT_LIMIT;
            UserActivityExport export = new UserActivityExport(validated, masked, overLimit);
            export.readPage();
            return export;
        });
    }

    /** Карточка записи — одна строка в том виде, в каком её видит читатель: аудитору целиком, остальным — факт записи. */
    public UserActivityEventEntity card(long seq, User viewer) {
        requireViewer(viewer);
        if (!canViewContext(viewer)) {
            // читателю факта хранилище отдаёт только столбцы факта — то же правило выборки, что у списка
            UserActivityEventEntity fact = read(() -> repository instanceof UserActivityFacts.ColumnReader selecting
                    ? selecting.findFactBySeq(seq)
                    : factOf(repository.findEventBySeq(seq)));
            return found(fact);
        }
        return found(read(() -> repository.findEventBySeq(seq)));
    }

    /**
     * Субъекты, встречающиеся в журнале, — для выбора фильтра: логин и записанное имя, недавние сверху.
     * Отвечает на вопрос «кто» — это контекст событий, поэтому закрыт читателю факта до любого чтения.
     *
     * @param search подстрока имени или логина без учёта регистра; пусто — все субъекты
     * @param limit  размер ответа; null или неположительный — {@link #ACTORS_DEFAULT_LIMIT}, свыше {@link #ACTORS_MAX_LIMIT} — он
     */
    public List<UserActivityActor> actors(String search, Integer limit, User viewer) {
        requireViewer(viewer);
        if (!canViewContext(viewer)) {
            throw new ForbiddenException("Journal lookup of actors is available to auditors only", "AUDITOR");
        }
        String term = search == null ? "" : search.strip();
        if (term.length() > ACTOR_SEARCH_MAX_LENGTH) {
            throw new ValidationException("q must be at most " + ACTOR_SEARCH_MAX_LENGTH + " characters");
        }
        int size = limit == null || limit <= 0 ? ACTORS_DEFAULT_LIMIT : Math.min(limit, ACTORS_MAX_LIMIT);
        String needle = term.isEmpty() ? null : term;
        return read(() -> repository.findActors(needle, size));
    }

    private static UserActivityEventEntity factOf(UserActivityEventEntity event) {
        return event == null ? null : UserActivityFacts.of(event);
    }

    /** Строки с таким номером в журнале нет — то же «не найдено», что у прочих карточек платформы. */
    private static UserActivityEventEntity found(UserActivityEventEntity event) {
        if (event == null) {
            throw new NotFoundException("User activity event is not found");
        }
        return event;
    }

    /**
     * Открытая выгрузка: страницы строк — по одной, новые сверху, всего не больше {@link #EXPORT_LIMIT}.
     * Первая страница прочитана при открытии и ждёт в {@link #page()}; каждую следующую читает
     * {@link #nextPage()} по курсору за последней прочитанной строкой. Строки приходят в том виде,
     * в каком их видит читатель: аудитору — целиком, остальным — только факт записи.
     */
    public final class UserActivityExport {

        private final UserActivityQuery query;
        private final boolean masked;
        private final boolean overLimit;
        /** Курсор за последней прочитанной строкой; null — выборка кончилась. */
        private UserActivityCursor cursor;
        /** Прочитано строк выборки — в счёт предела выгрузки. */
        private int fetched;
        private List<UserActivityEventEntity> page = List.of();

        private UserActivityExport(UserActivityQuery query, boolean masked, boolean overLimit) {
            this.query = query;
            this.masked = masked;
            this.overLimit = overLimit;
        }

        /** Строки без контекста и данных — их видит только аудитор. */
        public boolean masked() {
            return masked;
        }

        /** Выборка больше предела строк: файл обрезан пределом, и это известно до первой строки ответа. */
        public boolean overLimit() {
            return overLimit;
        }

        /** Прочитанная страница строк: первая — с открытия, дальше — та, что вернул {@link #nextPage()}. */
        public List<UserActivityEventEntity> page() {
            return page;
        }

        /**
         * Читает следующую страницу и запоминает её в {@link #page()}. Пусто — строк больше нет либо
         * прочитан уже весь предел выгрузки; хранилище в этих случаях не читается. Отказ хранилища —
         * как у списка: отказ с кодом журнала.
         */
        public List<UserActivityEventEntity> nextPage() {
            if (cursor == null || fetched >= EXPORT_LIMIT) {
                page = List.of();
                return page;
            }
            return read(this::readPage);
        }

        private List<UserActivityEventEntity> readPage() {
            int size = Math.min(AuditJournalDefaults.Query.EXPORT_PAGE_SIZE, EXPORT_LIMIT - fetched);
            List<UserActivityEventEntity> events = rows(toFilter(query, cursor), size, masked);
            fetched += events.size();
            // страница короче запрошенного — выборка кончилась; за полной нужно смотреть дальше
            cursor = events.size() < size ? null : new UserActivityCursor(
                    events.get(events.size() - 1).getOccurredAt(), events.get(events.size() - 1).getSeq());
            page = events;
            return events;
        }
    }

    /** Строки в том виде, в каком их видит читатель: аудитору — целиком, остальным — только факт записи. */
    private static List<UserActivityEventEntity> visible(List<UserActivityEventEntity> events, boolean masked) {
        return List.copyOf(masked ? events.stream().map(UserActivityFacts::of).toList() : events);
    }

    /**
     * Строки выборки, новые сверху, — не более {@code limit}: аудитору целиком, остальным — факт записи;
     * строка факта обрезается всегда, каким бы хранилищем она ни была прочитана.
     */
    private List<UserActivityEventEntity> rows(UserActivityEventFilter filter, int limit, boolean masked) {
        if (!masked) {
            return repository.findEvents(filter, limit);
        }
        return visible(repository instanceof UserActivityFacts.ColumnReader selecting
                ? selecting.findFacts(filter, limit)
                : repository.findEvents(filter, limit), true);
    }

    /** Окно строк по номеру: аудитору — целиком, остальным — факт записи (см. {@link #rows}). */
    private List<UserActivityEventEntity> rows(UserActivityEventFilter filter, int offset, int limit, boolean masked) {
        if (!masked) {
            return repository.findEvents(filter, offset, limit);
        }
        return visible(repository instanceof UserActivityFacts.ColumnReader selecting
                ? selecting.findFacts(filter, offset, limit)
                : repository.findEvents(filter, offset, limit), true);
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
        if (!canViewContext(viewer)) {
            requireFactFiltersOnly(source);
        }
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

    /**
     * Право читать журнал. Вызывается контроллером до разбора фильтров: запрос без права не
     * разбирается и не оставляет в журнале строки о неудачном чтении, какой бы текст ни нёс, —
     * отказ в доступе записывает перехватчик одним событием {@code ACCESS_DENIED}.
     */
    public void requireViewer(User viewer) {
        if (canViewAll(viewer)) {
            return;
        }
        throw new ForbiddenException(viewer == null
                ? "Authentication is required to view user activity"
                : "User activity journal is available to administrators and auditors only", "ADMIN, AUDITOR");
    }

    /**
     * Отбор по пользователю, проекту, сущности и свободный поиск отвечают на вопрос «кто и над чем» — это
     * контекст событий. Тому, кто видит только факт записи, они закрыты: иначе маскировка строк обходилась бы
     * выборкой («все события этого пользователя»). Отказ — до чтения журнала.
     */
    private static void requireFactFiltersOnly(UserActivityQuery query) {
        if (query.getUserId() != null || query.getProjectId() != null || query.getEntityType() != null
                || query.getEntityId() != null || query.getSearch() != null) {
            throw new ForbiddenException(
                    "Journal filters by user, project, entity and search are available to auditors only", "AUDITOR");
        }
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
