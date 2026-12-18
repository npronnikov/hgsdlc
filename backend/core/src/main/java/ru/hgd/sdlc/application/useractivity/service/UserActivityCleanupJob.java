package ru.hgd.sdlc.application.useractivity.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityJobLease;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityArchivePort;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.PurgedRows;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Очистка журнала — единственное место, где строки журнала удаляются. Срок у каждого типа свой
 * и не короче заданной границы; удаление идёт порциями, чтобы не держать длинную транзакцию.
 * <p>
 * На нескольких экземплярах очистку за раз ведёт один: он берёт аренду в базе и продлевает её
 * перед каждой порцией; экземпляр, не получивший аренду, пропускает запуск, а потерявший —
 * останавливается. Экземпляр без аренды в контексте (ручная сборка) чистит без согласования.
 * <p>
 * Каждое удаление протоколируется: перед порцией строки уходят в архив (если он задан), затем
 * пишутся события архивации и очистки с числом строк, периодом и причиной. Событие очистки
 * пишется в той же транзакции, что и удаление, — не бывает удалённых строк без события о них:
 * не принятое хранилищем, оно откатывает удаление, и строки ждут следующего прохода. Если архив
 * не принял пакет, порция не удаляется. При переполнении журнала действуют два порога: на первом
 * поднимается предупреждение, на втором старейшие строки уходят в архив и удаляются.
 */
@Component
public class UserActivityCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(UserActivityCleanupJob.class);
    private static final int CHUNK_SIZE = 5000;
    private static final String SYSTEM_ACTOR = "system";

    private final UserActivityRepository repository;
    private final UserActivitySettingsCache settings;
    private final ClockPort clock;
    private final AuditUserActivityProperties properties;
    /** null — архив не задан, строки удаляются без копии. */
    private final UserActivityArchivePort archive;
    /** null — очистка не протоколируется (ручная сборка в тестах). */
    private final UserActivityRecorder recorder;
    /** null — аренды в контексте нет (ручная сборка): очистка не согласуется между экземплярами. */
    private final UserActivityJobLease lease;
    private final Duration leaseDuration;
    /** null — общей транзакции нет (ручная сборка): удаление и событие о нём идут подряд. */
    private final TransactionOperations transactions;

    public UserActivityCleanupJob(UserActivityRepository repository, UserActivitySettingsCache settings, ClockPort clock) {
        this(repository, settings, clock, new AuditUserActivityProperties(), (UserActivityArchivePort) null, null);
    }

    @Autowired
    public UserActivityCleanupJob(UserActivityRepository repository,
                                  UserActivitySettingsCache settings,
                                  ClockPort clock,
                                  AuditUserActivityProperties properties,
                                  ObjectProvider<UserActivityArchivePort> archive,
                                  ObjectProvider<UserActivityRecorder> recorder,
                                  ObjectProvider<UserActivityJobLease> lease,
                                  ObjectProvider<PlatformTransactionManager> transactionManager) {
        this(repository, settings, clock, properties, archive.getIfAvailable(), recorder.getIfAvailable(),
                lease.getIfAvailable(), transactionManager.getIfAvailable());
    }

    UserActivityCleanupJob(UserActivityRepository repository,
                           UserActivitySettingsCache settings,
                           ClockPort clock,
                           AuditUserActivityProperties properties,
                           UserActivityArchivePort archive,
                           UserActivityRecorder recorder) {
        this(repository, settings, clock, properties, archive, recorder, null, null);
    }

    UserActivityCleanupJob(UserActivityRepository repository,
                           UserActivitySettingsCache settings,
                           ClockPort clock,
                           AuditUserActivityProperties properties,
                           UserActivityArchivePort archive,
                           UserActivityRecorder recorder,
                           UserActivityJobLease lease,
                           PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.settings = settings;
        this.clock = clock;
        this.properties = properties;
        this.archive = archive;
        this.recorder = recorder;
        this.lease = lease;
        this.leaseDuration = Duration.ofSeconds(Math.max(1, properties.getJobLeaseSeconds()));
        this.transactions = transactionManager == null ? null : new TransactionTemplate(transactionManager);
    }

    /** Вызывается планировщиком системных задач; расписание — SystemJobs.USER_ACTIVITY_CLEANUP. */
    public void cleanup() {
        cleanup(clock.now());
    }

    int cleanup(Instant now) {
        if (lease != null && !lease.acquire(UserActivityJobLease.CLEANUP, leaseDuration)) {
            // аренду держит другой экземпляр — он и чистит
            log.debug("user_activity_cleanup_skipped reason=lease_held_by_another_instance");
            return 0;
        }
        try {
            return cleanupLeased(now);
        } finally {
            if (lease != null) {
                lease.release(UserActivityJobLease.CLEANUP);
            }
        }
    }

    private int cleanupLeased(Instant now) {
        int deletedTotal = 0;
        for (ActivityCategory category : ActivityCategory.values()) {
            List<UserActivityType> types = Arrays.stream(UserActivityType.values())
                    .filter(type -> type.category() == category).toList();
            try {
                Instant cutoff = now.minus(Duration.ofDays(properties.retentionFloorDays(settings.retentionDays(category))));
                int deleted;
                do {
                    if (!stillLeased()) {
                        return deletedTotal;
                    }
                    List<UUID> ids = repository.findExpiredIds(types, cutoff, CHUNK_SIZE);
                    if (ids.isEmpty()) {
                        break;
                    }
                    deleted = purge(ids, category, "retention");
                    deletedTotal += deleted;
                } while (deleted == CHUNK_SIZE);
            } catch (RuntimeException ex) {
                log.error("user_activity_cleanup_failed category={}", category, ex);
            }
        }
        deletedTotal += enforceQuota(now);
        if (deletedTotal > 0) {
            log.info("user_activity_cleanup_completed deleted={}", deletedTotal);
        }
        return deletedTotal;
    }

    /**
     * Удаляет порцию: сначала архив, затем удаление, затем события архивации и очистки.
     * Исключение архива останавливает порцию — строки остаются в журнале; событие «заархивировано»
     * пишется только после удаления — не удалившаяся порция не считается архивированной.
     */
    private int purge(List<UUID> ids, ActivityCategory category, String reason) {
        // удаление и события о нём — одна транзакция: хранилище, разделяющее её, принимает события
        // вместе с удалением, а не принявшее — откатывает их вместе с удалением
        return transactions == null
                ? purgeAndJournal(ids, category, reason)
                : transactions.execute(status -> purgeAndJournal(ids, category, reason));
    }

    private int purgeAndJournal(List<UUID> ids, ActivityCategory category, String reason) {
        Map<String, Object> archivedEvent = null;
        if (archive != null) {
            List<UserActivityEventEntity> rows = repository.findAllById(ids);
            UserActivityArchivePort.ArchiveResult result = archive.archive(rows);
            Map<String, Object> details = period(category, PurgedRows.of(rows));
            details.put("batch_id", result.batchId());
            details.put("checksum", result.checksum());
            details.put("bytes", result.bytes());
            archivedEvent = details;
        }
        // число и границы периода — у самого удаления: событие очистки говорит, что удалено, и без архива
        PurgedRows purged = repository.deleteByIdIn(ids);
        // событие «заархивировано» пишется только после удаления: не удалившаяся порция не считается архивированной
        if (archivedEvent != null) {
            record(UserActivityType.JOURNAL_ARCHIVED, "journal.archived", archivedEvent);
        }
        Map<String, Object> details = period(category, purged);
        details.put("reason", reason);
        record(UserActivityType.JOURNAL_PURGED, "journal.purged", details);
        return purged.rows();
    }

    /** Два порога квоты: предупреждение и принудительная очистка старейших строк до первого порога. */
    private int enforceQuota(Instant now) {
        long maxRows = properties.getStorageMaxRows();
        if (maxRows <= 0) {
            return 0;
        }
        long total = repository.countAll();
        int force = Math.max(1, Math.min(properties.getStorageForcePercent(), 100));
        int warn = Math.max(1, Math.min(properties.getStorageWarnPercent(), force));
        if (total >= maxRows * force / 100) {
            return purgeOverflow(now, total, maxRows * warn / 100);
        }
        if (total >= maxRows * warn / 100) {
            log.warn("user_activity_storage_almost_full rows={} warn_percent={} force_percent={}", total, warn, force);
        }
        return 0;
    }

    private int purgeOverflow(Instant now, long total, long target) {
        Instant floor = now.minus(Duration.ofDays(overflowFloorDays()));
        int deleted = 0;
        try {
            while (total - deleted > target) {
                if (!stillLeased()) {
                    break;
                }
                int chunk = (int) Math.min(CHUNK_SIZE, total - deleted - target);
                List<UUID> ids = repository.findOldestIds(floor, chunk);
                if (ids.isEmpty()) {
                    log.warn("user_activity_storage_overflow_blocked rows={} target={} floor_days={} reason=retention_floor",
                            total - deleted, target, overflowFloorDays());
                    break;
                }
                deleted += purge(ids, null, "overflow");
            }
        } catch (RuntimeException ex) {
            log.error("user_activity_overflow_cleanup_failed deleted={}", deleted, ex);
        }
        if (deleted > 0) {
            log.warn("user_activity_storage_overflow_purged rows={} target={}", deleted, target);
        }
        return deleted;
    }

    /** Аренда ещё у этого экземпляра; потерявший её останавливается — работу продолжает новый держатель. */
    private boolean stillLeased() {
        if (lease == null || lease.renew(UserActivityJobLease.CLEANUP, leaseDuration)) {
            return true;
        }
        log.warn("user_activity_cleanup_stopped reason=lease_lost");
        return false;
    }

    /** Переполнение не удаляет строки обязательных категорий моложе их собственного срока. */
    private int overflowFloorDays() {
        int floor = Math.max(0, properties.getMinRetentionDays());
        for (ActivityCategory category : ActivityCategory.values()) {
            if (properties.isMandatory(category)) {
                floor = Math.max(floor, properties.retentionFloorDays(settings.retentionDays(category)));
            }
        }
        return floor;
    }

    private static Map<String, Object> period(ActivityCategory category, PurgedRows purged) {
        Map<String, Object> details = new LinkedHashMap<>();
        if (category != null) {
            details.put("category", category.key());
        }
        details.put("rows", purged.rows());
        if (purged.oldest() != null) {
            details.put("oldest", purged.oldest().toString());
            details.put("newest", purged.newest().toString());
        }
        return details;
    }

    private void record(UserActivityType type, String action, Map<String, Object> details) {
        if (recorder != null) {
            recorder.record(UserActivityRecord.builder()
                    .type(type)
                    .action(action)
                    .userId(SYSTEM_ACTOR)
                    .displayName(SYSTEM_ACTOR)
                    .onBehalfOf(SYSTEM_ACTOR)
                    .entityType("user_activity")
                    .details(details)
                    .build());
        }
    }
}
