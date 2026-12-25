package ru.hgd.sdlc.application.useractivity.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.CategorySettings;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivitySettingsChangeNotifier;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class UserActivitySettingsServiceTest {

    private final UserActivitySettingsResolver resolver = mock(UserActivitySettingsResolver.class);
    private final SystemSettingStore settingStore = mock(SystemSettingStore.class);
    private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    private final UserActivityRecorder recorder = mock(UserActivityRecorder.class);
    /** Переключатели проверяются на пустой политике; политику по умолчанию — свои тесты ниже. */
    private final UserActivitySettingsService service = new UserActivitySettingsService(
            resolver, settingStore, publisher, recorder, loosePolicy());

    @BeforeEach
    void defaults() {
        for (ActivityCategory category : ActivityCategory.values()) {
            when(resolver.resolve(category)).thenAnswer(invocation ->
                    new CategorySettings(category, category.captureImplemented(), 90, false, false, true, 90,
                            category.captureImplemented()));
        }
    }

    @Test
    void updatePersistsBothValuesAndAuditsTheChangeWithOldAndNew() {
        when(resolver.resolve(ActivityCategory.ASSISTANT)).thenReturn(
                new CategorySettings(ActivityCategory.ASSISTANT, false, 90, false, false, false, 90, true),
                new CategorySettings(ActivityCategory.ASSISTANT, true, 30, true, true, false, 90, true));

        CategorySettings updated = service.update("assistant", true, 30, "admin");

        verify(settingStore).upsert("audit.user_activity.events.assistant.enabled", "true", "admin");
        verify(settingStore).upsert("audit.user_activity.events.assistant.retention_days", "30", "admin");
        verify(publisher).publishEvent(any(UserActivitySettingsChangedEvent.class));
        ArgumentCaptor<UserActivityRecord> event = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder).record(event.capture());
        assertThat(event.getValue().getType()).isEqualTo(UserActivityType.ADMIN_AUDIT_TOGGLED);
        assertThat(event.getValue().getUserId()).isEqualTo("admin");
        assertThat(event.getValue().getEntityId()).isEqualTo("assistant");
        assertThat(event.getValue().getDetails().get("changes")).isEqualTo(Map.of(
                "enabled", Map.of("old", false, "new", true),
                "retention_days", Map.of("old", 90, "new", 30)));
        assertThat(updated.enabled()).isTrue();
        assertThat(updated.enabledOverridden()).isTrue();
    }

    /** Событие публикуется внутри транзакции, а коммита ждёт уже слушатель: до него перечитывать нечего. */
    @Test
    void changeIsPublishedOnceAndTheOtherInstancesAreNotified() {
        UserActivitySettingsChangeNotifier notifier = mock(UserActivitySettingsChangeNotifier.class);
        service.clusterNotifier(notifier);

        service.update("assistant", false, null, "admin");

        verify(publisher).publishEvent(any(UserActivitySettingsChangedEvent.class));
        verify(notifier).settingsChanged();
    }

    /** Отклонённая попытка ничего не меняет: ни события, ни уведомления другим экземплярам. */
    @Test
    void rejectedChangeIsNeitherPublishedNorNotified() {
        UserActivitySettingsChangeNotifier notifier = mock(UserActivitySettingsChangeNotifier.class);
        service.clusterNotifier(notifier);

        assertThatThrownBy(() -> service.update("no-such-type", true, null, "admin")).isInstanceOf(ValidationException.class);

        verify(publisher, never()).publishEvent(any(UserActivitySettingsChangedEvent.class));
        verify(notifier, never()).settingsChanged();
    }

    @Test
    void unchangedValuesAreNotPersistedButStillRefreshTheCache() {
        service.update("auth", true, null, "admin");

        verify(settingStore, never()).upsert(anyString(), anyString(), anyString());
        verify(publisher).publishEvent(any(UserActivitySettingsChangedEvent.class));
        verify(recorder, never()).record(any());
    }

    @Test
    void blankActorFallsBackToSystem() {
        service.update("auth", false, null, "  ");

        verify(settingStore).upsert("audit.user_activity.events.auth.enabled", "false", "system");
    }

    // отклонённая попытка по неизвестному имени — тоже попытка изменить политику журнала, и она видна в журнале
    @ParameterizedTest
    @ValueSource(strings = {"no-such-category", "", "   "})
    void unknownCategoryIsRejectedAndTheAttemptIsJournalled(String category) {
        assertThatThrownBy(() -> service.update(category, true, null, "admin"))
                .isInstanceOf(ValidationException.class);

        verify(settingStore, never()).upsert(anyString(), anyString(), anyString());
        ArgumentCaptor<UserActivityRecord> event = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder).recordIndependent(event.capture());
        assertThat(event.getValue().getAction()).isEqualTo("audit.category.rejected");
        assertThat(event.getValue().getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getValue().getErrorCode()).isEqualTo("unknown_category");
        assertThat(event.getValue().getUserId()).isEqualTo("admin");
        // объект отклонённой попытки — само введённое имя
        assertThat(event.getValue().getEntityId()).isEqualTo(category.strip());
        assertThat(event.getValue().getEntityTitle()).isEqualTo(category.strip());
        assertThat(event.getValue().getDetails()).containsEntry("category", category.strip())
                .containsEntry("requested", java.util.Map.of("category", category.strip()));
    }

    @Test
    void requestWithoutFieldsIsRejectedAndTheAttemptIsJournalled() {
        assertThatThrownBy(() -> service.update("auth", null, null, "admin"))
                .isInstanceOf(ValidationException.class);

        verify(settingStore, never()).upsert(anyString(), anyString(), anyString());
        ArgumentCaptor<UserActivityRecord> event = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder).recordIndependent(event.capture());
        assertThat(event.getValue().getAction()).isEqualTo("audit.category.rejected");
        assertThat(event.getValue().getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getValue().getErrorCode()).isEqualTo("invalid_value");
        assertThat(event.getValue().getUserId()).isEqualTo("admin");
        assertThat(event.getValue().getEntityId()).isEqualTo("auth");
        assertThat(event.getValue().getEntityTitle()).isEqualTo("auth");
        assertThat(event.getValue().getErrorMessage()).isNull();
        assertThat(event.getValue().getDetails()).containsEntry("category", "auth").containsEntry("requested", java.util.Map.of());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, 3651})
    void retentionDaysAreBounded(int days) {
        assertThatThrownBy(() -> service.update("auth", null, days, "admin"))
                .isInstanceOf(ValidationException.class);
    }

    @Test
    void pageViewsCanBeSwitchedOnNowThatTheirCaptureExists() {
        when(resolver.resolve(ActivityCategory.USER_VIEW)).thenReturn(
                new CategorySettings(ActivityCategory.USER_VIEW, false, 90, false, false, false, 90, true),
                new CategorySettings(ActivityCategory.USER_VIEW, true, 90, true, false, false, 90, true));

        CategorySettings updated = service.update("user-view", true, null, "admin");

        assertThat(updated.enabled()).isTrue();
        verify(settingStore).upsert("audit.user_activity.events.user_view.enabled", "true", "admin");
        assertThat(resolver.resolve(ActivityCategory.USER_VIEW).captureAvailable()).isTrue();
    }

    @Test
    void aStoredEnableOfPageViewsIsHonoured() {
        when(settingStore.findSetting("audit.user_activity.events.user_view.enabled"))
                .thenReturn(java.util.Optional.of(setting("true")));

        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.getEvents().put("user-view", defaults(true, 90));

        CategorySettings resolved = new UserActivitySettingsResolver(properties, settingStore).resolve(ActivityCategory.USER_VIEW);

        assertThat(resolved.enabled()).isTrue();
        assertThat(resolved.enabledOverridden()).isTrue();
        assertThat(resolved.captureAvailable()).isTrue();
    }

    @Test
    void categoryKeyAcceptsKebabAndSnakeCase() {
        service.update("USER_VIEW", false, null, "admin");

        verify(settingStore).upsert("audit.user_activity.events.user_view.enabled", "false", "admin");
    }

    @Test
    void yamlDefaultsCoverEveryCategoryAndYamlValueReplacesDefault() {
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.getEvents().put("api-key-used", defaults(true, 42));

        assertThat(properties.getEvents()).hasSize(ActivityCategory.values().length);
        assertThat(properties.defaultsFor(ActivityCategory.API_KEY_USED).getRetentionDays()).isEqualTo(42);
        assertThat(properties.defaultsFor(ActivityCategory.USER_VIEW).isEnabled()).isTrue();
        assertThat(properties.defaultsFor(ActivityCategory.AUTH).getRetentionDays()).isEqualTo(365);
        assertThat(properties.getQueueCapacity()).isEqualTo(10_000);
    }

    @Test
    void defaultsBindFromYamlWithKebabCaseKeys() {
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        org.springframework.boot.context.properties.bind.Binder binder =
                new org.springframework.boot.context.properties.bind.Binder(
                        new org.springframework.boot.context.properties.source.MapConfigurationPropertySource(Map.of(
                                "user-audit.queue-capacity", "500",
                                "user-audit.events.auth.retention-days", "180",
                                "user-audit.events.user-view.enabled", "true")));
        binder.bind("user-audit", org.springframework.boot.context.properties.bind.Bindable.ofInstance(properties));

        assertThat(properties.getQueueCapacity()).isEqualTo(500);
        assertThat(properties.defaultsFor(ActivityCategory.AUTH).getRetentionDays()).isEqualTo(180);
        assertThat(properties.defaultsFor(ActivityCategory.AUTH).isEnabled()).isTrue();
        assertThat(properties.defaultsFor(ActivityCategory.USER_VIEW).isEnabled()).isTrue();
        assertThat(properties.defaultsFor(ActivityCategory.USER_MUTATION).getRetentionDays()).isEqualTo(365);
    }

    @Test
    void mandatoryCategoryCannotBeDisabledAndTheAttemptIsJournaled() {
        AuditUserActivityProperties properties = loosePolicy();
        properties.setMandatoryCategories(java.util.List.of(ActivityCategory.AUTH));
        UserActivitySettingsService strict =
                new UserActivitySettingsService(resolver, settingStore, publisher, recorder, properties);

        assertThatThrownBy(() -> strict.update("auth", false, null, "admin"))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("mandatory");
        // срок обязательной категории задан конфигурацией — менять его тоже нельзя
        assertThatThrownBy(() -> strict.update("auth", null, 400, "admin"))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("mandatory");
        // тот же срок, что уже стоит, — не изменение: ничего не пишется и не меняется
        strict.update("auth", null, resolver.resolve(ActivityCategory.AUTH).retentionDays(), "admin");
        verify(settingStore, never()).upsert(anyString(), anyString(), anyString());

        // отказ пишется независимо от транзакции запроса: иначе он откатывается вместе с ней
        verify(recorder, never()).record(any());
        ArgumentCaptor<UserActivityRecord> event = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(2)).recordIndependent(event.capture());
        UserActivityRecord rejected = event.getAllValues().get(0);
        assertThat(rejected.getAction()).isEqualTo("audit.category.rejected");
        assertThat(rejected.getErrorCode()).isEqualTo("policy_violation");
        assertThat(rejected.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(rejected.getUserId()).isEqualTo("admin");
        // объект отклонённой попытки назван: отбор по сущности находит и отказы
        assertThat(rejected.getEntityTitle()).isEqualTo("auth");
        assertThat(rejected.getDetails()).containsEntry("category", "auth")
                .containsEntry("requested", java.util.Map.of("enabled", "false"));
        assertThat(rejected.getErrorMessage()).isNull();
        UserActivityRecord retention = event.getAllValues().get(1);
        assertThat(retention.getAction()).isEqualTo("audit.category.rejected");
        assertThat(retention.getDetails()).containsEntry("requested", java.util.Map.of("retention_days", "400"));
    }

    @Test
    void retentionOutsideTheAllowedRangeIsRejectedAndJournalled() {
        assertThatThrownBy(() -> service.update("assistant", null, 3651, "admin"))
                .isInstanceOf(ValidationException.class);

        verify(settingStore, never()).upsert(anyString(), anyString(), anyString());
        ArgumentCaptor<UserActivityRecord> event = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder).recordIndependent(event.capture());
        assertThat(event.getValue().getAction()).isEqualTo("audit.category.rejected");
        assertThat(event.getValue().getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getValue().getErrorCode()).isEqualTo("invalid_value");
        assertThat(event.getValue().getUserId()).isEqualTo("admin");
        assertThat(event.getValue().getDetails())
                .containsEntry("category", "assistant")
                .containsEntry("requested", java.util.Map.of("retention_days", "3651"));
    }

    @Test
    void retentionBelowTheConfiguredFloorIsRejected() {
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.setMinRetentionDays(180);
        UserActivitySettingsService strict =
                new UserActivitySettingsService(resolver, settingStore, publisher, recorder, properties);

        assertThatThrownBy(() -> strict.update("assistant", null, 90, "admin"))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("less than 180");
        strict.update("assistant", null, 365, "admin");
        verify(settingStore).upsert("audit.user_activity.events.assistant.retention_days", "365", "admin");
    }

    @Test
    void valuesStoredBeforeTheCategoryBecameMandatoryDoNotSwitchItOffOrShortenItsRetention() {
        when(settingStore.findSetting("audit.user_activity.events.auth.enabled"))
                .thenReturn(java.util.Optional.of(setting("false")));
        when(settingStore.findSetting("audit.user_activity.events.auth.retention_days"))
                .thenReturn(java.util.Optional.of(setting("5")));
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.setMandatoryCategories(java.util.List.of(ActivityCategory.AUTH));

        CategorySettings resolved = new UserActivitySettingsResolver(properties, settingStore).resolve(ActivityCategory.AUTH);

        assertThat(resolved.enabled()).isTrue();
        assertThat(resolved.retentionDays()).isEqualTo(365);
        assertThat(resolved.enabledOverridden()).isFalse();
        assertThat(resolved.retentionOverridden()).isFalse();
    }

    // обязательную категорию не выключает и конфигурация: events.<категория>.enabled=false в YAML или окружении
    @Test
    void mandatoryCategoryStaysEnabledWhenTheConfigurationSwitchesItOff() {
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.setMandatoryCategories(java.util.List.of(ActivityCategory.AUTH));
        properties.defaultsFor(ActivityCategory.AUTH).setEnabled(false);
        properties.defaultsFor(ActivityCategory.ASSISTANT).setEnabled(false);
        UserActivitySettingsResolver real = new UserActivitySettingsResolver(properties, settingStore);

        CategorySettings auth = real.resolve(ActivityCategory.AUTH);
        CategorySettings assistant = real.resolve(ActivityCategory.ASSISTANT);

        assertThat(auth.enabled()).isTrue();
        assertThat(auth.defaultEnabled()).isTrue();
        assertThat(auth.enabledOverridden()).isFalse();
        assertThat(auth.mandatory()).isTrue();
        // необязательная категория следует конфигурации
        assertThat(assistant.enabled()).isFalse();
        assertThat(assistant.defaultEnabled()).isFalse();
    }

    @Test
    void valueIgnoredBecauseTheCategoryIsMandatoryIsReportedOncePerKey() {
        when(settingStore.findSetting("audit.user_activity.events.auth.enabled"))
                .thenReturn(java.util.Optional.of(setting("false")));
        when(settingStore.findSetting("audit.user_activity.events.auth.retention_days"))
                .thenReturn(java.util.Optional.of(setting("5")));
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.setMandatoryCategories(java.util.List.of(ActivityCategory.AUTH));
        UserActivitySettingsResolver real = new UserActivitySettingsResolver(properties, settingStore);
        ch.qos.logback.classic.Logger logger =
                (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(UserActivitySettingsResolver.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> warnings =
                new ch.qos.logback.core.read.ListAppender<>();
        warnings.start();
        logger.addAppender(warnings);
        try {
            // кэш настроек перечитывает значения по истечении срока — каждые 30 секунд
            for (int refresh = 0; refresh < 3; refresh++) {
                real.resolve(ActivityCategory.AUTH);
            }

            assertThat(warnings.list).extracting(ch.qos.logback.classic.spi.ILoggingEvent::getFormattedMessage)
                    .containsExactlyInAnyOrder(
                            "user_activity_setting_ignored key=audit.user_activity.events.auth.enabled reason=mandatory_category",
                            "user_activity_setting_ignored key=audit.user_activity.events.auth.retention_days reason=mandatory_category");
        } finally {
            logger.detachAppender(warnings);
            warnings.stop();
        }
    }

    @Test
    void resolverNeverReturnsRetentionBelowTheFloorAndMarksMandatoryCategories() {
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.setMinRetentionDays(400);
        properties.setMandatoryCategories(java.util.List.of(ActivityCategory.AUTH));

        CategorySettings assistant = new UserActivitySettingsResolver(properties, settingStore).resolve(ActivityCategory.ASSISTANT);
        CategorySettings auth = new UserActivitySettingsResolver(properties, settingStore).resolve(ActivityCategory.AUTH);

        assertThat(assistant.retentionDays()).isEqualTo(400);
        assertThat(assistant.mandatory()).isFalse();
        assertThat(auth.mandatory()).isTrue();
    }

    @Test
    void withoutDeploymentOverridesEveryCategoryButTheAssistantIsLockedAndRetentionStartsAtAYear() {
        UserActivitySettingsService byDefault = new UserActivitySettingsService(
                resolver, settingStore, publisher, recorder, new AuditUserActivityProperties());

        for (ActivityCategory category : ActivityCategory.values()) {
            if (category == ActivityCategory.ASSISTANT) {
                continue;
            }
            assertThatThrownBy(() -> byDefault.update(category.key(), false, null, "admin"))
                    .as(category.key()).isInstanceOf(ValidationException.class).hasMessageContaining("mandatory");
        }
        assertThatThrownBy(() -> byDefault.update("assistant", null, 364, "admin"))
                .isInstanceOf(ValidationException.class).hasMessageContaining("less than 365");

        // ассистент не обязателен: его можно выключить, а срок менять — только от года
        byDefault.update("assistant", false, 400, "admin");
        verify(settingStore).upsert("audit.user_activity.events.assistant.enabled", "false", "admin");
        verify(settingStore).upsert("audit.user_activity.events.assistant.retention_days", "400", "admin");
        // отказы видны в журнале
        verify(recorder, times(ActivityCategory.values().length)).recordIndependent(any());
    }

    private static SystemSetting setting(String value) {
        return SystemSetting.builder().settingValue(value).build();
    }

    private static AuditUserActivityProperties loosePolicy() {
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.setMandatoryCategories(java.util.List.of());
        properties.setMinRetentionDays(0);
        return properties;
    }

    private static AuditUserActivityProperties.CategoryDefaults defaults(boolean enabled, int days) {
        AuditUserActivityProperties.CategoryDefaults defaults = new AuditUserActivityProperties.CategoryDefaults();
        defaults.setEnabled(enabled);
        defaults.setRetentionDays(days);
        return defaults;
    }
}
