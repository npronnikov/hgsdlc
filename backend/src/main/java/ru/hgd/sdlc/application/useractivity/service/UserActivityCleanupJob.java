package ru.hgd.sdlc.application.useractivity.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityArchivePort;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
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
 * Каждое удаление протоколируется: перед порцией строки уходят в архив (если он задан), затем
 * пишутся события архивации и очистки с числом строк, периодом и причиной. Если архив не
 * принял пакет, порция не удаляется. При переполнении журнала действуют два порога: на первом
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

    public UserActivityCleanupJob(UserActivityRepository repository, UserActivitySettingsCache settings, ClockPort clock) {
        this(repository, settings, clock, new AuditUserActivityProperties(), (UserActivityArchivePort) null, null);
    }

    @Autowired
    public UserActivityCleanupJob(UserActivityRepository repository,
                                  UserActivitySettingsCache settings,
                                  ClockPort clock,
                                  AuditUserActivityProperties properties,
                                  ObjectProvider<UserActivityArchivePort> archive,
                                  ObjectProvider<UserActivityRecorder> recorder) {
        this(repository, settings, clock, properties, archive.getIfAvailable(), recorder.getIfAvailable());
    }

    UserActivityCleanupJob(UserActivityRepository repository,
                           UserActivitySettingsCache settings,
                           ClockPort clock,
                           AuditUserActivityProperties properties,
                           UserActivityArchivePort archive,
                           UserActivityRecorder recorder) {
        this.repository = repository;
        this.settings = settings;
        this.clock = clock;
        this.properties = properties;
        this.archive = archive;
        this.recorder = recorder;
    }

    @Scheduled(cron = "${audit.user-activity.cleanup-cron:0 17 3 * * *}")
    public void cleanup() {
        cleanup(clock.now());
    }

    int cleanup(Instant now) {
        int deletedTotal = 0;
        for (ActivityCategory category : ActivityCategory.values()) {
            List<UserActivityType> types = Arrays.stream(UserActivityType.values())
                    .filter(type -> type.category() == category).toList();
            try {
                Instant cutoff = now.minus(Duration.ofDays(properties.retentionFloorDays(settings.retentionDays(category))));
                int deleted;
                do {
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
     * Исключение архива останавливает порцию — строки остаются в журнале.
     */
    private int purge(List<UUID> ids, ActivityCategory category, String reason) {
        List<UserActivityEventEntity> rows = archive == null ? List.of() : repository.findAllById(ids);
        if (archive != null) {
            UserActivityArchivePort.ArchiveResult result = archive.archive(rows);
            Map<String, Object> details = period(category, rows);
            details.put("batch_id", result.batchId());
            details.put("checksum", result.checksum());
            details.put("bytes", result.bytes());
            record(UserActivityType.JOURNAL_ARCHIVED, "journal.archived", details);
        }
        repository.deleteByIdIn(ids);
        Map<String, Object> details = period(category, rows);
        details.put("reason", reason);
        record(UserActivityType.JOURNAL_PURGED, "journal.purged", details);
        return ids.size();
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

    private static Map<String, Object> period(ActivityCategory category, List<UserActivityEventEntity> rows) {
        Map<String, Object> details = new LinkedHashMap<>();
        if (category != null) {
            details.put("category", category.key());
        }
        details.put("rows", rows.isEmpty() ? null : rows.size());
        if (!rows.isEmpty()) {
            Instant oldest = rows.stream().map(UserActivityEventEntity::getOccurredAt).min(Instant::compareTo).orElseThrow();
            Instant newest = rows.stream().map(UserActivityEventEntity::getOccurredAt).max(Instant::compareTo).orElseThrow();
            details.put("oldest", oldest.toString());
            details.put("newest", newest.toString());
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
