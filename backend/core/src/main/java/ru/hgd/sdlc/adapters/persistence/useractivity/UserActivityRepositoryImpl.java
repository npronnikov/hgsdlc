package ru.hgd.sdlc.adapters.persistence.useractivity;

import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.PurgedRows;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Transactional(readOnly = true)
public class UserActivityRepositoryImpl implements UserActivityRepository {

    private static final Sort NEWEST_FIRST = Sort.by(Sort.Order.desc("occurredAt"), Sort.Order.desc("seq"));

    private final UserActivityJpaRepository repository;
    /** null — локальная таблица без цепочки (площадка пишет в топик): удаляются просто строки. */
    private final JdbcUserActivityChain chain;

    public UserActivityRepositoryImpl(UserActivityJpaRepository repository) {
        this(repository, null);
    }

    public UserActivityRepositoryImpl(UserActivityJpaRepository repository, JdbcUserActivityChain chain) {
        this.repository = repository;
        this.chain = chain;
    }

    @Override
    public List<UserActivityEventEntity> findEvents(UserActivityEventFilter filter, int limit) {
        return repository.findAll(specification(filter), PageRequest.of(0, limit, NEWEST_FIRST)).getContent();
    }

    @Override
    public long countEvents(UserActivityEventFilter filter) {
        return repository.count(specification(filter));
    }

    @Override
    public List<UUID> findExpiredIds(Collection<UserActivityType> eventTypes, Instant before, int limit) {
        return repository.findExpiredIds(eventTypes, before, Pageable.ofSize(limit));
    }

    @Override
    public List<UserActivityEventEntity> findAllById(Collection<UUID> ids) {
        return ids == null || ids.isEmpty() ? List.of() : repository.findAllById(ids);
    }

    @Override
    public List<UUID> findOldestIds(Instant before, int limit) {
        return repository.findOldestIds(before, PageRequest.of(0, limit));
    }

    @Override
    public long countAll() {
        return repository.count();
    }

    /**
     * Удаляет строки — единственное место, где это делается. Строки цепочки получают отметку
     * в той же транзакции, под блокировкой её головы: пока удаление не закоммичено, писатели ждут,
     * а после него цепочка через освободившееся место сходится по отметкам.
     * <p>
     * Описание удалённой порции считается по строкам до удаления: цепочка и так читает их целиком
     * (для отметок), а без цепочки хватает одного агрегатного запроса.
     */
    @Override
    @Transactional
    public PurgedRows deleteByIdIn(Collection<UUID> ids) {
        if (ids == null || ids.isEmpty()) {
            return PurgedRows.EMPTY;
        }
        PurgedRows purged;
        if (chain != null) {
            chain.lockHead();
            List<UserActivityEventEntity> rows = repository.findAllById(ids);
            chain.markDeleted(rows);
            purged = PurgedRows.of(rows);
        } else {
            purged = period(ids);
        }
        repository.deleteAllByIdInBatch(ids);
        return purged;
    }

    private PurgedRows period(Collection<UUID> ids) {
        Object[] summary = repository.summarizeByIds(ids).get(0);
        return new PurgedRows(((Number) summary[0]).intValue(), (Instant) summary[1], (Instant) summary[2]);
    }

    private Specification<UserActivityEventEntity> specification(UserActivityEventFilter f) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (f.userId() != null && !f.userId().isBlank()) {
                predicates.add(cb.equal(root.get("userId"), f.userId()));
            }
            if (f.eventTypes() != null && !f.eventTypes().isEmpty()) {
                predicates.add(root.get("eventType").in(f.eventTypes()));
            }
            if (f.projectId() != null) {
                predicates.add(cb.equal(root.get("projectId"), f.projectId()));
            }
            if (f.entityType() != null && !f.entityType().isBlank()) {
                predicates.add(cb.equal(root.get("entityType"), f.entityType()));
            }
            if (f.entityId() != null && !f.entityId().isBlank()) {
                predicates.add(cb.equal(root.get("entityId"), f.entityId()));
            }
            if (f.result() != null) {
                predicates.add(cb.equal(root.get("result"), f.result()));
            }
            if (f.from() != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("occurredAt"), f.from()));
            }
            if (f.to() != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("occurredAt"), f.to()));
            }
            if (f.search() != null && !f.search().isBlank()) {
                String pattern = "%" + f.search().strip().toLowerCase(java.util.Locale.ROOT) + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("action")), pattern),
                        cb.like(cb.lower(root.get("entityTitleSnapshot")), pattern),
                        cb.like(cb.lower(root.get("entityId")), pattern),
                        cb.like(cb.lower(root.get("userId")), pattern),
                        cb.like(cb.lower(root.get("ip")), pattern)));
            }
            if (f.cursorTime() != null && f.cursorSeq() != null) {
                predicates.add(cb.or(
                        cb.lessThan(root.get("occurredAt"), f.cursorTime()),
                        cb.and(cb.equal(root.get("occurredAt"), f.cursorTime()),
                                cb.lessThan(root.get("seq"), f.cursorSeq()))));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }
}
