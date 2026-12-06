package ru.hgd.sdlc.application.repochat.port.out;

import ru.hgd.sdlc.domain.repochat.RepoChatEntity;
import ru.hgd.sdlc.domain.repochat.RepoChatStatus;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RepoChatRepository {
    RepoChatEntity save(RepoChatEntity chat);

    /** Неудалённый чат по id. */
    Optional<RepoChatEntity> findActiveById(UUID id);

    /** Неудалённые чаты владельца, новые сверху. */
    List<RepoChatEntity> findActiveByOwner(UUID ownerUserId, List<UUID> projectIds, int limit);

    /** Неудалённые чаты в статусах {@code statuses}, не обновлявшиеся с {@code before}. */
    List<RepoChatEntity> findActiveIdleBefore(Collection<RepoChatStatus> statuses, Instant before);

    /*
     * Точечные обновления вместо save() загруженной сущности: параллельное удаление или смена
     * статуса не перезаписываются устаревшими полями. Возвращают число изменённых строк (0 или 1).
     */

    /** Отмечает активность неудалённого чата; {@code title} задаётся, только если заголовка ещё нет. */
    int touch(UUID id, String title, Instant now);

    /** Переводит неудалённый чат из статуса {@code from} в {@code to} вместе с базовым коммитом и ошибкой. */
    int transition(UUID id, RepoChatStatus from, RepoChatStatus to, String baseHeadSha, String errorMessage, Instant now);

    /** Закрывает неудалённый чат, если он не обновлялся с {@code before}. */
    int closeIfIdle(UUID id, Instant before, Instant now);

    boolean hasReleasedSandbox(UUID id);

    /** Мягко удаляет чат. */
    int markDeleted(UUID id, Instant now);
}
