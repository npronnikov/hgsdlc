package ru.hgd.sdlc.application.useractivity.port.out;

import ru.hgd.sdlc.application.useractivity.model.UserActivityActor;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Порт чтения журнала действий. Фильтр — простая запись без JPA-деталей:
 * условия собирает адаптер. Запись идёт отдельно — через {@link UserActivityEventSink}.
 */
public interface UserActivityRepository {


    /** Страница событий, новые сверху: occurred_at DESC, seq DESC; null-поля фильтра не применяются. */
    default List<UserActivityEventEntity> findEvents(UserActivityEventFilter filter, int limit) {
        return findEvents(filter, 0, limit);
    }

    /** Страница по номеру: {@code limit} строк, начиная с {@code offset}-й, в том же порядке. */
    List<UserActivityEventEntity> findEvents(UserActivityEventFilter filter, int offset, int limit);

    /** Строка журнала по её номеру ({@code seq}) — карточка записи аудитору; null — строки нет. */
    default UserActivityEventEntity findEventBySeq(long seq) {
        throw new UnsupportedOperationException("Reading a journal row by seq is not supported by this store");
    }

    /**
     * Субъекты записанных событий — по одному на логин, недавние сверху, не более {@code limit}: логин и имя,
     * под которым субъект записан. {@code search} — подстрока без учёта регистра в имени или логине; null или пусто — все субъекты.
     */
    default List<UserActivityActor> findActors(String search, int limit) {
        throw new UnsupportedOperationException("Listing journal actors is not supported by this store");
    }

    long countEvents(UserActivityEventFilter filter);

    /** true — в выборке больше {@code offset} строк: признак превышения предела без подсчёта всей выборки. */
    default boolean exceeds(UserActivityEventFilter filter, long offset) {
        return countEvents(filter) > offset;
    }

    /** Идентификаторы строк типов, срок хранения которых истёк (от момента записи строки), — порциями для chunked-удаления. */
    List<UUID> findExpiredIds(Collection<UserActivityType> eventTypes, Instant before, int limit);

    /** Строки по идентификаторам — для архива перед удалением. */
    List<UserActivityEventEntity> findAllById(Collection<UUID> ids);

    /** Старейшие по времени события среди строк, записанных раньше указанного момента, — для очистки при переполнении. */
    List<UUID> findOldestIds(Instant before, int limit);

    /** Общее число строк журнала. */
    long countAll();

    /**
     * Удаляет строки и сообщает, что удалило: число строк и границы записанного в них периода
     * нужны событию об удалении, где бы оно ни записывалось. Отказ базы по праву — {@link DeleteRefused}.
     */
    PurgedRows deleteByIdIn(Collection<UUID> ids);

    /** База отказалась удалять: у роли подключения нет права DELETE на строки журнала. */
    class DeleteRefused extends RuntimeException {

        public DeleteRefused(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** Удалённая порция: число строк и границы их периода — для события об удалении. */
    record PurgedRows(int rows, Instant oldest, Instant newest) {

        public static final PurgedRows EMPTY = new PurgedRows(0, null, null);

        public static PurgedRows of(Collection<UserActivityEventEntity> rows) {
            if (rows == null || rows.isEmpty()) {
                return EMPTY;
            }
            return new PurgedRows(rows.size(),
                    rows.stream().map(UserActivityEventEntity::getOccurredAt).min(Instant::compareTo).orElseThrow(),
                    rows.stream().map(UserActivityEventEntity::getOccurredAt).max(Instant::compareTo).orElseThrow());
        }
    }

    /**
     * Фильтр выборки. {@code entityId} находит события, где идентификатор — объект события или
     * сущность, названная в {@code details}; с {@code entityType} — пара целиком. {@code search}
     * ищет подстроку без учёта регистра в колонках строки, а слово-идентификатор — ещё и точным
     * совпадением среди сущностей, названных в {@code details}.
     */
    record UserActivityEventFilter(
            String userId,
            Collection<String> eventTypes,
            UUID projectId,
            String entityType,
            String entityId,
            ActivityResult result,
            Instant from,
            Instant to,
            String search,
            Instant cursorTime,
            Long cursorSeq
    ) {}
}
