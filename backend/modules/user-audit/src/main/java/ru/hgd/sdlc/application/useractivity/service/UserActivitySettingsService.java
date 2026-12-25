package ru.hgd.sdlc.application.useractivity.service;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.useractivity.model.CategorySettings;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import lombok.RequiredArgsConstructor;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Рантайм-переключатели журнала: включение и срок хранения на каждый тип.
 * Хранятся в system_settings поверх YAML-дефолтов; каждое изменение само попадает в журнал —
 * и каждая отклонённая попытка: по неизвестной категории, без полей или с включением типа без записи.
 */
@Service
@RequiredArgsConstructor
public class UserActivitySettingsService {

    private final UserActivitySettingsResolver resolver;
    private final SystemSettingStore settingStore;
    private final ApplicationEventPublisher eventPublisher;
    private final UserActivityRecorder recorder;
    private final AuditUserActivityProperties properties;

    public List<CategorySettings> view() {
        return resolver.all();
    }

    @Transactional
    public CategorySettings update(String categoryKey, Boolean enabled, Integer retentionDays, String actor) {
        ActivityCategory category = ActivityCategory.fromKey(categoryKey);
        if (category == null) {
            // попытка сделать что-то с настройками журнала по неизвестному имени — тоже попытка, и она видна в журнале
            rejectUnknownCategory(actor, categoryKey);
        }
        if (enabled == null && retentionDays == null) {
            reject(actor, category, null, null, "invalid_value", "Nothing to update: enabled or retention_days is required");
        }
        if (Boolean.TRUE.equals(enabled) && !category.captureImplemented()) {
            reject(actor, category, "enabled", enabled, "not_implemented",
                    "Recording of this event type is not implemented yet: " + category.key());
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

        invalidateCachesAfterCommit();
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
     * Сбой кэшей настроек — после коммита. Сброшенный до коммита кэш параллельный читатель наполняет
     * ещё старым значением и держит его до конца срока: выключенная категория продолжала бы записываться.
     */
    private void invalidateCachesAfterCommit() {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            eventPublisher.publishEvent(new UserActivitySettingsChangedEvent());
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                eventPublisher.publishEvent(new UserActivitySettingsChangedEvent());
            }
        });
    }

    /**
     * Отклонённая попытка меняет политику ведения журнала, поэтому пишется не в откатываемую
     * транзакцию запроса, а независимо от неё — иначе строка исчезает вместе с откатом.
     */
    private void reject(String actor, ActivityCategory category, String setting, Object requested,
                        String errorCode, String reason) {
        Map<String, Object> requestedValues = new LinkedHashMap<>();
        if (setting != null) {
            requestedValues.put(setting, String.valueOf(requested));
        }
        reject(actor, category.key(), requestedValues, errorCode, reason);
    }

    /** Имя категории не назвало ни одну: объектом события становится само введённое имя. */
    private void rejectUnknownCategory(String actor, String categoryKey) {
        Map<String, Object> requestedValues = new LinkedHashMap<>();
        requestedValues.put("category", categoryKey == null ? "" : categoryKey.strip());
        reject(actor, categoryKey == null ? "" : categoryKey.strip(), requestedValues, "unknown_category",
                "Unknown activity category: " + categoryKey);
    }

    private void reject(String actor, String categoryKey, Map<String, Object> requestedValues,
                        String errorCode, String reason) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("category", categoryKey);
        details.put("requested", requestedValues);
        details.put("reason", reason);
        recorder.recordIndependent(UserActivityRecord.builder()
                .type(UserActivityType.ADMIN_AUDIT_TOGGLED)
                .action("audit.category.rejected")
                .userId(actor == null || actor.isBlank() ? "system" : actor)
                .entityType("activity_category")
                .entityId(categoryKey)
                .entityTitle(categoryKey)
                .result(ActivityResult.FAILURE)
                .errorCode(errorCode)
                .details(details)
                .build());
        throw new ValidationException(reason);
    }
}
