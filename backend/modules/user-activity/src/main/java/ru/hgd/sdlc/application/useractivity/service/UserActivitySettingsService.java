package ru.hgd.sdlc.application.useractivity.service;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.useractivity.model.CategorySettings;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;
import org.springframework.beans.factory.annotation.Autowired;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Рантайм-переключатели журнала: включение и срок хранения на каждый тип.
 * Хранятся в system_settings поверх YAML-дефолтов; каждое изменение само попадает в журнал.
 */
@Service
public class UserActivitySettingsService {

    private final UserActivitySettingsResolver resolver;
    private final SystemSettingStore settingStore;
    private final ApplicationEventPublisher eventPublisher;
    private final UserActivityRecorder recorder;
    private final AuditUserActivityProperties properties;

    public UserActivitySettingsService(UserActivitySettingsResolver resolver,
                                       SystemSettingStore settingStore,
                                       ApplicationEventPublisher eventPublisher,
                                       UserActivityRecorder recorder) {
        this(resolver, settingStore, eventPublisher, recorder, new AuditUserActivityProperties());
    }

    @Autowired
    public UserActivitySettingsService(UserActivitySettingsResolver resolver,
                                       SystemSettingStore settingStore,
                                       ApplicationEventPublisher eventPublisher,
                                       UserActivityRecorder recorder,
                                       AuditUserActivityProperties properties) {
        this.resolver = resolver;
        this.settingStore = settingStore;
        this.eventPublisher = eventPublisher;
        this.recorder = recorder;
        this.properties = properties;
    }

    public List<CategorySettings> view() {
        return resolver.all();
    }

    @Transactional
    public CategorySettings update(String categoryKey, Boolean enabled, Integer retentionDays, String actor) {
        ActivityCategory category = ActivityCategory.fromKey(categoryKey);
        if (category == null) {
            throw new ValidationException("Unknown activity category: " + categoryKey);
        }
        if (enabled == null && retentionDays == null) {
            throw new ValidationException("Nothing to update: enabled or retention_days is required");
        }
        if (Boolean.TRUE.equals(enabled) && !category.captureImplemented()) {
            throw new ValidationException("Recording of this event type is not implemented yet: " + category.key());
        }
        // политика развёртывания: обязательный тип не выключить и не менять его срок, срок любого
        // типа не опустить ниже границы; попытка обхода через интерфейс сама попадает в журнал
        CategorySettings before = resolver.resolve(category);
        if (Boolean.FALSE.equals(enabled) && properties.isMandatory(category)) {
            reject(actor, category, "enabled", enabled, "policy_violation", "Category is mandatory and cannot be disabled: " + category.key());
        }
        if (retentionDays != null && properties.isMandatory(category) && retentionDays != before.retentionDays()) {
            reject(actor, category, "retention_days", retentionDays, "policy_violation",
                    "Retention of a mandatory category is set by configuration: " + category.key());
        }
        if (retentionDays != null && (retentionDays < UserActivitySettingsResolver.MIN_RETENTION_DAYS
                || retentionDays > UserActivitySettingsResolver.MAX_RETENTION_DAYS)) {
            reject(actor, category, "retention_days", retentionDays, "invalid_value", "retention_days must be between "
                    + UserActivitySettingsResolver.MIN_RETENTION_DAYS + " and "
                    + UserActivitySettingsResolver.MAX_RETENTION_DAYS);
        }
        if (retentionDays != null && retentionDays < properties.getMinRetentionDays()) {
            reject(actor, category, "retention_days", retentionDays, "policy_violation",
                    "retention_days cannot be less than " + properties.getMinRetentionDays());
        }
        String actorId = actor == null || actor.isBlank() ? "system" : actor;

        Map<String, Object> changes = new LinkedHashMap<>();
        if (enabled != null && enabled != before.enabled()) {
            settingStore.upsert(UserActivitySettingsResolver.enabledKey(category), enabled.toString(), actorId);
            changes.put("enabled", Map.of("old", before.enabled(), "new", enabled));
        }
        if (retentionDays != null && retentionDays != before.retentionDays()) {
            settingStore.upsert(UserActivitySettingsResolver.retentionKey(category), retentionDays.toString(), actorId);
            changes.put("retention_days", Map.of("old", before.retentionDays(), "new", retentionDays));
        }

        eventPublisher.publishEvent(new UserActivitySettingsChangedEvent());
        if (!changes.isEmpty()) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("category", category.key());
            details.put("changes", changes);
            recorder.record(UserActivityRecord.builder()
                    .type(UserActivityType.ADMIN_AUDIT_TOGGLED)
                    .action("audit.category.updated")
                    .userId(actorId)
                    .entityType("activity_category")
                    .entityId(category.key())
                    .entityTitle(category.key())
                    .details(details)
                    .build());
        }
        return resolver.resolve(category);
    }

    /**
     * Отклонённая попытка меняет политику ведения журнала, поэтому пишется не в откатываемую
     * транзакцию запроса, а независимо от неё — иначе строка исчезает вместе с откатом.
     */
    private void reject(String actor, ActivityCategory category, String setting, Object requested,
                        String errorCode, String reason) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("category", category.key());
        details.put("requested", Map.of(setting, String.valueOf(requested)));
        details.put("reason", reason);
        recorder.recordIndependent(UserActivityRecord.builder()
                .type(UserActivityType.ADMIN_AUDIT_TOGGLED)
                .action("audit.category.rejected")
                .userId(actor == null || actor.isBlank() ? "system" : actor)
                .entityType("activity_category")
                .entityId(category.key())
                .result(ActivityResult.FAILURE)
                .errorCode(errorCode)
                .errorMessage(reason)
                .details(details)
                .build());
        throw new ValidationException(reason);
    }
}
