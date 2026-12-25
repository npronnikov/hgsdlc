package ru.hgd.sdlc.application.useractivity.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityJobLease;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.CategorySettings;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityArchivePort;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.DeleteRefused;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.PurgedRows;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityStoreTransactions;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;

/**
 * Очистка журнала — единственное место, где строки журнала удаляются. Срок хранения считают от момента
 * записи строки ({@code stored_at}): он не короче заданной границы, у каждого типа свой; удаление идёт
 * порциями, чтобы не держать длинную транзакцию. Удаляет роль очистки (отдельные учётные данные хранилища);
 * без неё удаление идёт ролью приложения, которой база может отказать — тогда запуск пишет одно
 * предупреждение с кодом {@link #PURGE_WITHOUT_MAINTENANCE_ROLE} и ничего не удаляет.
 * <p>
 * На нескольких экземплярах очистку за раз ведёт один: он берёт аренду в базе и продлевает её
 * перед каждой порцией; экземпляр, не получивший аренду, пропускает запуск, а потерявший —
 * останавливается. Экземпляр без аренды в контексте (ручная сборка) чистит без согласования.
 * <p>
 * Каждое удаление протоколируется: перед порцией строки уходят в архив (если он задан), затем
 * удаляются, а после коммита удаления в журнал уходят события архивации и очистки с числом строк,
 * периодом и причиной — отдельной транзакцией писателя, как и все события; событие очистки называет
 * и то, есть ли копия удалённых строк. Если архив
 * не принял пакет, порция не удаляется. При переполнении журнала действуют два порога: на первом
 * поднимается предупреждение, на втором старейшие строки уходят в архив и удаляются.
 * <p>
 * Будет ли у порции копия, решает одно место — {@link #purge}: доступность архива проверяется
 * один раз на непустую порцию. Архив, признанный доступным, обязан принять пакет — не принявший
 * оставляет порцию в журнале; архив, признанный недоступным, копией не считается, и удалять без
 * копии разрешает только настройка удаления без архива. Второй проверки на порцию быть не должно:
 * между двумя проверками архив мог изменить ответ, и строки уходили без копии там, где она обязательна.
 * <p>
 * Сроки хранения очистка читает из базы перед каждым запуском, одним запросом, а не из кеша:
 * экземпляр мог не узнать об увеличении срока, а удаление необратимо. Не прочитав сроки, запуск
 * пропускается.
 * <p>
 * Без архива истёкшие строки удаляются только там, где это явно разрешено ({@code purge-without-archive})
 * или по умолчанию вне профиля {@code prod}: в {@code prod} удаление без копии не выполняется — строки
 * остаются, а в журнале приложения пишется предупреждение, как при переполнении, которое нечем лечить.
 */
@Component
public class UserActivityCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(UserActivityCleanupJob.class);
    private static final String SYSTEM_ACTOR = "system";
    private static final String JOURNAL = "user_activity";
    /** События о работе задачи пишутся от имени расписания: задачу запускает только планировщик. */
    private static final String SCHEDULE_TRIGGER = "schedule";
    /** Копия удалённых строк в событии очистки: есть (пакет архива) или нет. */
    static final String ARCHIVE_FILE = "file";
    static final String ARCHIVE_NONE = "none";
    /** Код отказа удаления, когда очистка идёт ролью приложения: строкам нужна роль очистки. */
    static final String PURGE_WITHOUT_MAINTENANCE_ROLE = "purge_without_maintenance_role";
    private static final String MAINTENANCE_ROLE_HINT = "set USER_AUDIT_DB_MAINTENANCE_URL, USER_AUDIT_DB_MAINTENANCE_USERNAME and"
            + " USER_AUDIT_DB_MAINTENANCE_PASSWORD to a role with DELETE on audit.user_activity_events (deploy/sql/app-role.sh)";

    private final UserActivityRepository repository;
    private final UserActivitySettingsCache settings;
    private final ClockPort clock;
    private final AuditUserActivityProperties properties;
    /** null — архив не задан: без копии строки удаляются только там, где это разрешено (см. purgeWithoutArchiveAllowed). */
    private final UserActivityArchivePort archive;
    /** null — очистка не протоколируется (ручная сборка в тестах). */
    private final UserActivityRecorder recorder;
    /** null — аренды в контексте нет (ручная сборка): очистка не согласуется между экземплярами. */
    private final UserActivityJobLease lease;
    private final Duration leaseDuration;
    /** null — транзакции хранилища нет (ручная сборка): удаление и событие о нём идут подряд. */
    private final UserActivityStoreTransactions transactions;
    /** Действует ли профиль {@code prod}: в нём удаление без архива по умолчанию запрещено. */
    private final boolean production;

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
                                  @Qualifier(UserActivityStoreTransactions.MAINTENANCE)
                                  ObjectProvider<UserActivityStoreTransactions> transactions,
                                  Environment environment) {
        this(repository, settings, clock, properties, archive.getIfAvailable(), recorder.getIfAvailable(),
                lease.getIfAvailable(), transactions.getIfAvailable(), production(environment));
    }

    private static boolean production(Environment environment) {
        return environment != null && environment.acceptsProfiles(Profiles.of("prod"));
    }

    UserActivityCleanupJob(UserActivityRepository repository,
                           UserActivitySettingsCache settings,
                           ClockPort clock,
                           AuditUserActivityProperties properties,
                           UserActivityArchivePort archive,
                           UserActivityRecorder recorder) {
        this(repository, settings, clock, properties, archive, recorder, null, null, false);
    }

    UserActivityCleanupJob(UserActivityRepository repository,
                           UserActivitySettingsCache settings,
                           ClockPort clock,
                           AuditUserActivityProperties properties,
                           UserActivityArchivePort archive,
                           UserActivityRecorder recorder,
                           UserActivityJobLease lease,
                           UserActivityStoreTransactions transactions) {
        this(repository, settings, clock, properties, archive, recorder, lease, transactions, false);
    }

    UserActivityCleanupJob(UserActivityRepository repository,
                           UserActivitySettingsCache settings,
                           ClockPort clock,
                           AuditUserActivityProperties properties,
                           UserActivityArchivePort archive,
                           UserActivityRecorder recorder,
                           UserActivityJobLease lease,
                           UserActivityStoreTransactions transactions,
                           boolean production) {
        this.repository = repository;
        this.settings = settings;
        this.clock = clock;
        this.properties = properties;
        this.archive = archive;
        this.recorder = recorder;
        this.lease = lease;
        this.leaseDuration = Duration.ofSeconds(Math.max(1, properties.getJobLeaseSeconds()));
        this.transactions = transactions;
        this.production = production;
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
        Map<ActivityCategory, CategorySettings> policy;
        try {
            policy = settings.current();
        } catch (RuntimeException unreadable) {
            // в кеше срок хранения мог остаться прежним после увеличения: по нему строки ушли бы раньше срока
            log.warn("user_activity_cleanup_skipped reason=settings_unreadable error={}", LogFailures.code(unreadable));
            return 0;
        }
        int deletedTotal = 0;
        List<String> blockedCategories = new ArrayList<>();
        int expiredRows = 0;
        // роли приложения база не даёт удалять строки: отказ виден только при попытке, поэтому запуски без роли очистки
        // заканчиваются одной записью о нём, а остальные категории ждут следующего запуска уже с ролью
        boolean purgeRole = purgesWithMaintenanceRole();
        ActivityCategory refused = null;
        for (ActivityCategory category : ActivityCategory.values()) {
            List<UserActivityType> types = Arrays.stream(UserActivityType.values())
                    .filter(type -> type.category() == category).toList();
            try {
                Instant cutoff = now.minus(Duration.ofDays(
                        properties.retentionFloorDays(policy.get(category).retentionDays())));
                int deleted;
                do {
                    if (!stillLeased()) {
                        return deletedTotal;
                    }
                    List<UUID> ids = repository.findExpiredIds(types, cutoff, AuditJournalDefaults.Archive.CLEANUP_CHUNK_SIZE);
                    if (ids.isEmpty()) {
                        break;
                    }
                    Purged purged = purge(ids, category, "retention");
                    if (purged.blocked()) {
                        expiredRows += ids.size();
                        blockedCategories.add(category.key());
                        break;
                    }
                    deleted = purged.rows();
                    deletedTotal += deleted;
                } while (deleted == AuditJournalDefaults.Archive.CLEANUP_CHUNK_SIZE);
            } catch (DeleteRefused deleteRefused) {
                // база отказала удалять роли, под которой идёт очистка
                if (purgeRole) {
                    log.error("user_activity_cleanup_failed category={}", category, deleteRefused);
                    continue;
                }
                refused = category;
                break;
            } catch (RuntimeException ex) {
                log.error("user_activity_cleanup_failed category={}", category, ex);
            }
        }
        if (!blockedCategories.isEmpty()) {
            // одно предупреждение на запуск: expired_rows — не меньше найденного, порция ограничена
            log.warn("user_activity_purge_blocked categories={} expired_rows={} reason={} profile={}",
                    blockedCategories, expiredRows, noArchiveReason(), production ? "prod" : "non-prod");
        }
        if (refused != null) {
            // одно предупреждение на запуск: квота удаляла бы той же ролью и тем же отказом
            log.warn("user_activity_purge_refused reason={} category={} hint={}", PURGE_WITHOUT_MAINTENANCE_ROLE,
                    refused.key(), MAINTENANCE_ROLE_HINT);
            return deletedTotal;
        }
        deletedTotal += enforceQuota(now, policy);
        if (deletedTotal > 0) {
            log.info("user_activity_cleanup_completed deleted={}", deletedTotal);
        }
        return deletedTotal;
    }

    /** Удаление идёт ролью очистки (отдельные учётные данные хранилища) — или ролью приложения, которой база может отказать. */
    private boolean purgesWithMaintenanceRole() {
        return transactions != null && transactions.purgesWithMaintenanceRole();
    }

    /**
     * Удаляет порцию: сначала архив, затем удаление, затем события архивации и очистки. Будет ли
     * у порции копия, решается здесь — одно на непустую порцию: архив спрашивается о доступности
     * один раз. Признанный доступным архив обязан принять пакет: не принявший оставляет порцию в
     * журнале (исключение архива откатывает её). Признанный недоступным — не копия, и удалять без
     * копии разрешает только настройка удаления без архива. Событие «заархивировано» пишется только
     * после удаления: не удалившаяся порция не считается архивированной.
     */
    private Purged purge(List<UUID> ids, ActivityCategory category, String reason) {
        Optional<String> unavailable = UserActivityArchivePort.unavailable(archive);
        if (unavailable.isPresent() && !properties.effectivePurgeWithoutArchive(production)) {
            return Purged.BLOCKED;
        }
        boolean copy = unavailable.isEmpty();
        // удаление и события о нём — одна работа: события ставятся в очередь только после коммита
        // транзакции удаления, откат не оставляет записи об удалении, которого не было
        List<UserActivityRecord> journal = new ArrayList<>(2);
        int deleted = transactions == null
                ? purgeAndJournal(ids, category, reason, copy, journal)
                : transactions.inTransaction(() -> purgeAndJournal(ids, category, reason, copy, journal));
        if (recorder != null) {
            journal.forEach(recorder::record);
        }
        return new Purged(deleted, false);
    }

    private int purgeAndJournal(List<UUID> ids, ActivityCategory category, String reason, boolean copy,
                                List<UserActivityRecord> journal) {
        Map<String, Object> archivedEvent = null;
        String batchId = null;
        // решение о копии уже принято одним вопросом архиву: доступный архив обязан принять пакет
        if (copy) {
            List<UserActivityEventEntity> rows = repository.findAllById(ids);
            UserActivityArchivePort.ArchiveResult result = archive.archive(rows);
            Map<String, Object> details = period(category, PurgedRows.of(rows));
            details.put("batch_id", result.batchId());
            details.put("checksum", result.checksum());
            details.put("bytes", result.bytes());
            archivedEvent = details;
            batchId = result.batchId();
        }
        // число и границы периода — у самого удаления: событие очистки говорит, что удалено, и без архива
        PurgedRows purged = repository.deleteByIdIn(ids);
        // событие «заархивировано» пишется только после удаления: не удалившаяся порция не считается архивированной
        if (archivedEvent != null) {
            journal.add(journalEvent(UserActivityType.JOURNAL_ARCHIVED, "journal.archived", archivedEvent));
        }
        Map<String, Object> details = period(category, purged);
        details.put("reason", reason);
        // есть ли копия удалённых строк — факт события очистки: отсутствие рядом события архивации ничего не доказывает
        details.put("archive", batchId == null ? ARCHIVE_NONE : ARCHIVE_FILE);
        if (batchId != null) {
            details.put("batch_id", batchId);
        }
        journal.add(journalEvent(UserActivityType.JOURNAL_PURGED, "journal.purged", details));
        return purged.rows();
    }

    /** Почему очистка без копии не идёт: архива нет либо заданный архив не принимает запись. */
    private String noArchiveReason() {
        return archive == null ? "no_archive" : "archive_unavailable";
    }

    /** Два порога квоты: предупреждение и принудительная очистка старейших строк до первого порога. */
    private int enforceQuota(Instant now, Map<ActivityCategory, CategorySettings> policy) {
        long maxRows = properties.getStorageMaxRows();
        if (maxRows <= 0) {
            return 0;
        }
        long total;
        try {
            // подсчёт идёт по всей таблице: не сосчитав, очистка по квоте не начинается — и об этом сказано
            total = repository.countAll();
        } catch (RuntimeException unreadable) {
            log.warn("user_activity_storage_quota_unchecked error={}", unreadable.toString());
            return 0;
        }
        int force = Math.max(1, Math.min(properties.getStorageForcePercent(), 100));
        int warn = Math.max(1, Math.min(properties.getStorageWarnPercent(), force));
        if (total >= maxRows * force / 100) {
            return purgeOverflow(now, total, maxRows * warn / 100, policy);
        }
        if (total >= maxRows * warn / 100) {
            log.warn("user_activity_storage_almost_full rows={} warn_percent={} force_percent={}", total, warn, force);
        }
        return 0;
    }

    private int purgeOverflow(Instant now, long total, long target, Map<ActivityCategory, CategorySettings> policy) {
        Instant floor = now.minus(Duration.ofDays(overflowFloorDays(policy)));
        int deleted = 0;
        try {
            while (total - deleted > target) {
                if (!stillLeased()) {
                    break;
                }
                int chunk = (int) Math.min(AuditJournalDefaults.Archive.CLEANUP_CHUNK_SIZE, total - deleted - target);
                List<UUID> ids = repository.findOldestIds(floor, chunk);
                if (ids.isEmpty()) {
                    log.warn("user_activity_storage_overflow_blocked rows={} target={} floor_days={} reason=retention_floor",
                            total - deleted, target, overflowFloorDays(policy));
                    break;
                }
                Purged purged = purge(ids, null, "overflow");
                if (purged.blocked()) {
                    log.warn("user_activity_storage_overflow_blocked rows={} target={} reason={}",
                            total - deleted, target, noArchiveReason());
                    break;
                }
                deleted += purged.rows();
            }
        } catch (DeleteRefused deleteRefused) {
            if (purgesWithMaintenanceRole()) {
                log.error("user_activity_overflow_cleanup_failed deleted={}", deleted, deleteRefused);
            } else {
                // одно предупреждение на запуск — то же, что у очистки по сроку
                log.warn("user_activity_purge_refused reason={} category=overflow hint={}", PURGE_WITHOUT_MAINTENANCE_ROLE,
                        MAINTENANCE_ROLE_HINT);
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
    private int overflowFloorDays(Map<ActivityCategory, CategorySettings> policy) {
        int floor = Math.max(0, properties.getMinRetentionDays());
        for (ActivityCategory category : ActivityCategory.values()) {
            if (properties.isMandatory(category)) {
                floor = Math.max(floor, properties.retentionFloorDays(policy.get(category).retentionDays()));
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

    /** Событие журнала о самом себе, записываемое по расписанию. */
    private static UserActivityRecord journalEvent(UserActivityType type, String action, Map<String, Object> details) {
        details.put("trigger", SCHEDULE_TRIGGER);
        return UserActivityRecord.builder()
                .type(type)
                .action(action)
                .userId(SYSTEM_ACTOR)
                .displayName(SYSTEM_ACTOR)
                .onBehalfOf(SYSTEM_ACTOR)
                .entityType(JOURNAL)
                .entityId(JOURNAL)
                .scheduled(true)
                .details(details)
                .build();
    }

    /**
     * Итог порции: сколько строк удалено. Заблокированная порция осталась в журнале целиком:
     * копии нет, а удалять без копии настройка не разрешает.
     */
    private record Purged(int rows, boolean blocked) {
        private static final Purged BLOCKED = new Purged(0, true);
    }
}
