package ru.hgd.sdlc.application.useractivity.port.out;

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
    List<UserActivityEventEntity> findEvents(UserActivityEventFilter filter, int limit);

    long countEvents(UserActivityEventFilter filter);

    /** Идентификаторы строк типов, срок хранения которых истёк, — порциями для chunked-удаления. */
    List<UUID> findExpiredIds(Collection<UserActivityType> eventTypes, Instant before, int limit);

    /** Строки по идентификаторам — для архива перед удалением. */
    List<UserActivityEventEntity> findAllById(Collection<UUID> ids);

    /** Старейшие строки, записанные раньше указанного момента, — для очистки при переполнении. */
    List<UUID> findOldestIds(Instant before, int limit);

    /** Общее число строк журнала. */
    long countAll();

    /**
     * Удаляет строки и сообщает, что удалило: число строк и границы записанного в них периода
     * нужны событию об удалении, где бы оно ни записывалось.
     */
    PurgedRows deleteByIdIn(Collection<UUID> ids);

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
