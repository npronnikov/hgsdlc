package ru.hgd.sdlc.application.useractivity.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * Политика ведения журнала задаётся конфигурацией: о её изменении через окружение журнал узнаёт
 * из события при старте экземпляра, а в {@code prod} пустой список обязательных категорий
 * не принимается, пока это не разрешено явно.
 */
@ExtendWith(OutputCaptureExtension.class)
class UserActivityPolicyReporterTest {

    private static final String DEFAULT_MANDATORY = "[auth, admin, export, user_mutation, "
            + "api_key_used, system, user_view]";

    private final UserActivityRecorder recorder = mock(UserActivityRecorder.class);

    @Test
    void startupWritesTheEffectivePolicyOnceAsAJournalSelfEvent() {
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.setStorageMaxRows(1_000_000);
        properties.setTrustedProxies(List.of("10.0.0.1", "10.0.0.0/24"));

        new UserActivityPolicyReporter(properties, recorder, true, false).reportApplied();

        ArgumentCaptor<UserActivityRecord> event = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder).record(event.capture());
        assertThat(event.getValue().getType()).isEqualTo(UserActivityType.ADMIN_AUDIT_TOGGLED);
        assertThat(event.getValue().getAction()).isEqualTo("audit.policy.applied");
        assertThat(event.getValue().getUserId()).isEqualTo("system");
        assertThat(event.getValue().getOnBehalfOf()).isEqualTo("system");
        // журнал — объект события, как у остальных событий журнала о самом себе: отбор по нему находит и это
        assertThat(event.getValue().getEntityType()).isEqualTo("user_activity");
        assertThat(event.getValue().getEntityId()).isEqualTo("user_activity");
        assertThat(event.getValue().getEntityTitle()).isEqualTo("Activity journal");
        // старт экземпляра — не расписание планировщика
        assertThat(event.getValue().isScheduled()).isFalse();
        Map<String, Object> details = event.getValue().getDetails();
        assertThat(details.get("mandatory_categories").toString()).isEqualTo(DEFAULT_MANDATORY);
        assertThat(details).containsEntry("mandatory_count", 7)
                .containsEntry("min_retention_days", 365)
                .containsEntry("storage_max_rows", 1_000_000L)
                .containsEntry("archive_enabled", true)
                .containsEntry("purge_without_archive", false)
                .containsEntry("trusted_proxies_count", 2)
                .containsEntry("sink", "JDBC")
                .containsEntry("capture_disabled", List.of())
                .containsEntry("profile", "other")
                .containsEntry("trigger", "startup");
        assertThat(details.get("default_retention_days").toString())
                .isEqualTo("{auth=365, user_mutation=365, assistant=365, user_view=365, "
                        + "admin=365, export=365, api_key_used=365, system=365}");
        // адреса прокси в событии — только количество; сами адреса не записываются
        assertThat(details.toString()).doesNotContain("10.0.0.");
    }

    // вне prod без архива истёкшие строки удаляются без копии — политика говорит это прямо
    @Test
    void nonProdWithoutAnArchivePurgesWithoutACopyAndThePolicySaysSo() {
        Map<String, Object> details = applied(new AuditUserActivityProperties(), false, false);

        assertThat(details).containsEntry("archive_enabled", false)
                .containsEntry("purge_without_archive", true)
                .containsEntry("profile", "other");
    }

    // в prod без архива удаление без копии не выполняется: строки остаются
    @Test
    void prodWithoutAnArchiveKeepsExpiredRows() {
        Map<String, Object> details = applied(new AuditUserActivityProperties(), false, true);

        assertThat(details).containsEntry("archive_enabled", false)
                .containsEntry("purge_without_archive", false)
                .containsEntry("profile", "prod");
    }

    // оператор явно разрешил удаление без копии: и это видно в политике
    @Test
    void explicitPermissionToPurgeWithoutAnArchiveIsPartOfThePolicy() {
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.setPurgeWithoutArchive(true);

        assertThat(applied(properties, false, true)).containsEntry("purge_without_archive", true);
    }

    // категория, выключенная конфигурацией, названа; срок каждой категории — не ниже границы
    @Test
    void captureDisabledByConfigurationAndTheRetentionFloorAreFactsOfThePolicy() {
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.defaultsFor(ActivityCategory.ASSISTANT).setEnabled(false);
        properties.setMinRetentionDays(400);
        properties.defaultsFor(ActivityCategory.USER_VIEW).setRetentionDays(300);

        Map<String, Object> details = applied(properties, false, false);

        assertThat(details).containsEntry("capture_disabled", List.of("assistant"));
        @SuppressWarnings("unchecked")
        Map<String, Object> retention = (Map<String, Object>) details.get("default_retention_days");
        assertThat(retention).containsEntry("user_view", 400).containsEntry("assistant", 400);
        assertThat(details).containsEntry("min_retention_days", 400);
    }

    @Test
    void prodRefusesAnEmptyMandatoryList() {
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.setMandatoryCategories(List.of());
        UserActivityPolicyReporter reporter = new UserActivityPolicyReporter(properties, recorder, true, true);

        assertThatThrownBy(reporter::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("USER_AUDIT_MANDATORY_CATEGORIES")
                .hasMessageContaining("USER_AUDIT_ALLOW_EMPTY_MANDATORY_CATEGORIES=true");
        // экземпляр не стартует — события о политике нет
        verifyNoInteractions(recorder);
    }

    @Test
    void emptyMandatoryListIsAcceptedOutsideProdOrByExplicitPermission() {
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.setMandatoryCategories(List.of());

        assertThatCode(() -> new UserActivityPolicyReporter(properties, recorder, false, false)
                .afterSingletonsInstantiated()).doesNotThrowAnyException();

        AuditUserActivityProperties allowed = new AuditUserActivityProperties();
        allowed.setMandatoryCategories(List.of());
        allowed.setAllowEmptyMandatoryCategories(true);
        assertThatCode(() -> new UserActivityPolicyReporter(allowed, recorder, false, true)
                .afterSingletonsInstantiated()).doesNotThrowAnyException();
    }

    // каталог архива задан, но не принимает запись: архивом политика его не называет и говорит почему,
    // а удаление без копии в prod по-прежнему запрещено
    @Test
    void configuredArchiveThatCannotWriteIsReportedAsDisabledWithAReason() {
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        new UserActivityPolicyReporter(properties, recorder,
                new UserActivityPolicyReporter.ArchiveState(false, true, "not_writable"), true).reportApplied();

        ArgumentCaptor<UserActivityRecord> event = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder).record(event.capture());
        assertThat(event.getValue().getDetails())
                .containsEntry("archive_enabled", false)
                .containsEntry("archive_unavailable_reason", "not_writable")
                .containsEntry("purge_without_archive", false);
    }

    // каталог не задан: причины отключения нет — архив просто не ведётся
    @Test
    void missingArchiveHasNoDisabledReason() {
        assertThat(applied(new AuditUserActivityProperties(), false, true))
                .containsEntry("archive_enabled", false)
                .doesNotContainKey("archive_unavailable_reason");
    }

    // отказ журнала не касается старта
    @Test
    void journalFailureDoesNotStopStartup(CapturedOutput output) {
        doThrow(new IllegalStateException("journal store is down")).when(recorder).record(any());

        assertThatCode(() -> new UserActivityPolicyReporter(new AuditUserActivityProperties(), recorder, false, false)
                .reportApplied()).doesNotThrowAnyException();

        assertThat(output).contains("user_activity_policy_report_failed");
    }

    private Map<String, Object> applied(AuditUserActivityProperties properties, boolean archiveEnabled,
                                        boolean production) {
        new UserActivityPolicyReporter(properties, recorder, archiveEnabled, production).reportApplied();
        ArgumentCaptor<UserActivityRecord> event = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder).record(event.capture());
        return event.getValue().getDetails();
    }
}
