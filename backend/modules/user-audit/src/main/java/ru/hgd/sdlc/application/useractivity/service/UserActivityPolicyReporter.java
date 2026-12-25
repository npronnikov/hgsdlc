package ru.hgd.sdlc.application.useractivity.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityArchivePort;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Политика ведения журнала задаётся конфигурацией, а не интерфейсом, поэтому её изменение через
 * окружение не оставляло следа в самом журнале. При старте экземпляр один раз записывает действующую
 * политику событием {@code audit.policy.applied}: по нему видно, на каком экземпляре и когда список
 * обязательных категорий, граница срока, квота или архив стали другими. Событие — журнал о самом

 * <p>
 * С профилем {@code prod} пустой список обязательных категорий не принимается: с ним экземпляр не
 * стартует, пока это не разрешено явно ({@code allow-empty-mandatory-categories}) — иначе вся политика
 * снималась бы одной переменной окружения.
 */
@Component
public class UserActivityPolicyReporter implements SmartInitializingSingleton, ApplicationListener<ApplicationReadyEvent> {

    private static final Logger log = LoggerFactory.getLogger(UserActivityPolicyReporter.class);
    private static final String SYSTEM_ACTOR = "system";
    /** Журнал — объект события, как у остальных событий журнала о самом себе. */
    private static final String JOURNAL = "user_activity";
    private static final String JOURNAL_TITLE = "Activity journal";
    /** Профиль в событии: {@code prod} или {@code other}. */
    private static final String PROFILE_PROD = "prod";
    private static final String PROFILE_OTHER = "other";

    /** Действие события о действующей политике журнала. */
    public static final String ACTION = "audit.policy.applied";
    /** Откуда событие: экземпляр стартовал. */
    public static final String TRIGGER_STARTUP = "startup";

    private final AuditUserActivityProperties properties;
    private final UserActivityRecorder recorder;
    private final boolean archiveEnabled;
    private final boolean archiveConfigured;
    /** Почему заданный архив не работает; null — архив не задан либо готов писать. */
    private final String archiveUnavailableReason;
    private final boolean production;

    @Autowired
    public UserActivityPolicyReporter(AuditUserActivityProperties properties,
                                      UserActivityRecorder recorder,
                                      ObjectProvider<UserActivityArchivePort> archive,
                                      Environment environment) {
        this(properties, recorder, archiveState(archive.getIfAvailable()), production(environment));
    }

    /** Заданный архив — факт конфигурации; работает ли он — факт файловой системы, а не наличия бина. */
    private static ArchiveState archiveState(UserActivityArchivePort archive) {
        if (archive == null) {
            return new ArchiveState(false, false, null);
        }
        String reason = UserActivityArchivePort.unavailable(archive).orElse(null);
        return new ArchiveState(reason == null, true, reason);
    }

    UserActivityPolicyReporter(AuditUserActivityProperties properties, UserActivityRecorder recorder,
                               boolean archiveEnabled, boolean production) {
        this(properties, recorder, new ArchiveState(archiveEnabled, archiveEnabled, null), production);
    }

    UserActivityPolicyReporter(AuditUserActivityProperties properties, UserActivityRecorder recorder,
                               ArchiveState archive, boolean production) {
        this.properties = properties;
        this.recorder = recorder;
        this.archiveEnabled = archive.enabled();
        this.archiveConfigured = archive.configured();
        this.archiveUnavailableReason = archive.unavailableReason();
        this.production = production;
    }

    /** Состояние архива на момент старта: задан, работает и почему не работает. */
    record ArchiveState(boolean enabled, boolean configured, String unavailableReason) {
    }

    private static boolean production(Environment environment) {
        return environment != null && environment.acceptsProfiles(Profiles.of(PROFILE_PROD));
    }

    /** Проверка политики до старта веб-сервера: с неверной конфигурацией экземпляр не начинает принимать запросы. */
    @Override
    public void afterSingletonsInstantiated() {
        if (properties.getMandatoryCategories().isEmpty() && !properties.effectiveAllowEmptyMandatoryCategories(production)) {
            throw new IllegalStateException("user-audit.mandatory-categories is empty while the prod profile is active: "
                    + "no event category would stay protected. Restore USER_AUDIT_MANDATORY_CATEGORIES or allow the "
                    + "empty list explicitly with USER_AUDIT_ALLOW_EMPTY_MANDATORY_CATEGORIES=true");
        }
    }

    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        reportApplied();
    }

    /** Записывает действующую политику; отказ журнала не касается старта — событие ждёт хранилища в очереди писателя. */
    public void reportApplied() {
        try {
            recorder.record(UserActivityRecord.builder()
                    .type(UserActivityType.ADMIN_AUDIT_TOGGLED)
                    .action(ACTION)
                    .userId(SYSTEM_ACTOR)
                    .displayName(SYSTEM_ACTOR)
                    .onBehalfOf(SYSTEM_ACTOR)
                    .entityType(JOURNAL)
                    .entityId(JOURNAL)
                    .entityTitle(JOURNAL_TITLE)
                    .details(appliedPolicy())
                    .build());
        } catch (RuntimeException failure) {
            log.warn("user_activity_policy_report_failed error={}", failure.getClass().getSimpleName());
        }
    }

    /**
     * Действующая политика — факты: перечни, числа и флаги. {@code purge_without_archive} истинно
     * только там, где истёкшие строки в самом деле удаляются без копии: при работающем архиве копия
     * есть всегда, а в {@code prod} без работающего архива удаление не выполняется.
     */
    Map<String, Object> appliedPolicy() {
        List<String> mandatory = new ArrayList<>(properties.getMandatoryCategories().size());
        for (ActivityCategory category : properties.getMandatoryCategories()) {
            mandatory.add(category.key());
        }
        List<String> captureDisabled = new ArrayList<>();
        Map<String, Object> retentionDays = new LinkedHashMap<>();
        for (ActivityCategory category : ActivityCategory.values()) {
            AuditUserActivityProperties.CategoryDefaults defaults = properties.defaultsFor(category);
            if (!defaults.isEnabled()) {
                captureDisabled.add(category.key());
            }
            retentionDays.put(category.key(), properties.retentionFloorDays(defaults.getRetentionDays()));
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("mandatory_categories", mandatory);
        details.put("mandatory_count", mandatory.size());
        details.put("min_retention_days", Math.max(0, properties.getMinRetentionDays()));
        details.put("storage_max_rows", Math.max(0, properties.getStorageMaxRows()));
        details.put("archive_enabled", archiveEnabled);
        if (!archiveEnabled && archiveConfigured) {
            details.put("archive_unavailable_reason", archiveUnavailableReason);
        }
        details.put("purge_without_archive", !archiveEnabled && properties.effectivePurgeWithoutArchive(production));
        details.put("trusted_proxies_count", properties.getTrustedProxies() == null ? 0 : properties.getTrustedProxies().size());
        details.put("sink", properties.getSink().name());
        details.put("capture_disabled", captureDisabled);
        // срок каждой категории из конфигурации, не короче границы; значения из system_settings сюда не входят
        details.put("default_retention_days", retentionDays);
        details.put("profile", production ? PROFILE_PROD : PROFILE_OTHER);
        details.put("trigger", TRIGGER_STARTUP);
        return details;
    }
}
