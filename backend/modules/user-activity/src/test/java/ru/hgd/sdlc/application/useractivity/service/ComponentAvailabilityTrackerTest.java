package ru.hgd.sdlc.application.useractivity.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronizationUtils;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.ComponentAvailabilityTracker.ComponentKind;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class ComponentAvailabilityTrackerTest {

    private static final String AGENT = "claude-code";
    private static final String ADAPTER = "jenkins-build";
    private static final UUID PROJECT = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID OTHER_PROJECT = UUID.fromString("33333333-3333-3333-3333-333333333333");

    private final UserActivityRecorder recorder = mock(UserActivityRecorder.class);
    private final UserActivityWriter writer = mock(UserActivityWriter.class);
    private final AuditUserActivityProperties properties = new AuditUserActivityProperties();
    private Instant now = Instant.parse("2026-12-17T10:00:00Z");
    private final DefaultComponentAvailabilityTracker tracker = new DefaultComponentAvailabilityTracker(recorder, writer, () -> now,
            properties);

    @AfterEach
    void noTransactionLeft() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void firstFailureOpensOneEventAndFurtherFailuresAreOnlyCounted() {
        tracker.failed(ComponentKind.CODING_AGENT, AGENT, PROJECT, "ACP_TIMEOUT", "ACP call timed out");
        now = now.plusSeconds(30);
        tracker.failed(ComponentKind.CODING_AGENT, AGENT, PROJECT, "ACP_TIMEOUT", "ACP call timed out again");
        tracker.failed(ComponentKind.CODING_AGENT, AGENT, null, "ACP_PROCESS_TERMINATED", "gone");

        List<UserActivityRecord> events = recorded(1);
        UserActivityRecord unavailable = events.get(0);
        assertThat(unavailable.getType()).isEqualTo(UserActivityType.COMPONENT_UNAVAILABLE);
        assertThat(unavailable.getType().category()).isEqualTo(ActivityCategory.SYSTEM);
        assertThat(unavailable.getAction()).isEqualTo("component.unavailable");
        assertThat(unavailable.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(unavailable.getUserId()).isEqualTo("system");
        assertThat(unavailable.getOnBehalfOf()).isEqualTo("system");
        // сущность события — сам компонент
        assertThat(unavailable.getEntityType()).isEqualTo("coding_agent");
        assertThat(unavailable.getEntityId()).isEqualTo(AGENT);
        assertThat(unavailable.getEntityTitle()).isEqualTo(AGENT);
        assertThat(unavailable.getProjectId()).isEqualTo(PROJECT);
        assertThat(unavailable.getErrorCode()).isEqualTo("ACP_TIMEOUT");
        assertThat(unavailable.getErrorMessage()).isEqualTo("ACP call timed out");
        assertThat(unavailable.getDetails()).containsEntry("component_kind", "coding_agent")
                .containsEntry("component", AGENT)
                .containsEntry("project_id", PROJECT.toString())
                .containsEntry("error_code", "ACP_TIMEOUT")
                .containsEntry("error_message", "ACP call timed out");

        now = now.plusSeconds(90);
        tracker.succeeded(ComponentKind.CODING_AGENT, AGENT, PROJECT);

        UserActivityRecord recovered = recorded(2).get(1);
        assertThat(recovered.getAction()).isEqualTo("component.recovered");
        assertThat(recovered.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(recovered.getErrorCode()).isNull();
        assertThat(recovered.getErrorMessage()).isNull();
        assertThat(recovered.getDetails()).containsEntry("component_kind", "coding_agent")
                .containsEntry("component", AGENT)
                .containsEntry("unavailable_seconds", 120L)
                .containsEntry("failed_calls", 3)
                .doesNotContainKeys("error_code", "error_message");
    }

    @Test
    void successOfAnAvailableComponentWritesNothing() {
        tracker.succeeded(ComponentKind.SCM_PROVIDER, "gitlab", PROJECT);

        verifyNoInteractions(recorder);
    }

    @Test
    void failuresBelowTheThresholdAreForgivenByTheNextSuccess() {
        properties.setComponentFailureThreshold(3);

        tracker.failed(ComponentKind.SCM_PROVIDER, "gitlab", PROJECT, "transport_error", "boom");
        tracker.failed(ComponentKind.SCM_PROVIDER, "gitlab", PROJECT, "transport_error", "boom");
        tracker.succeeded(ComponentKind.SCM_PROVIDER, "gitlab", PROJECT);
        verifyNoInteractions(recorder);

        now = now.plusSeconds(10);
        tracker.failed(ComponentKind.SCM_PROVIDER, "gitlab", PROJECT, "transport_error", "first");
        now = now.plusSeconds(10);
        tracker.failed(ComponentKind.SCM_PROVIDER, "gitlab", PROJECT, "http_503", "second");
        now = now.plusSeconds(10);
        tracker.failed(ComponentKind.SCM_PROVIDER, "gitlab", PROJECT, "http_503", "third");
        now = now.plusSeconds(5);
        tracker.succeeded(ComponentKind.SCM_PROVIDER, "gitlab", PROJECT);

        List<UserActivityRecord> events = recorded(2);
        assertThat(events.get(0).getAction()).isEqualTo("component.unavailable");
        // событие называет отказ, которым серия открылась
        assertThat(events.get(0).getErrorCode()).isEqualTo("http_503");
        assertThat(events.get(0).getDetails()).containsEntry("error_message", "third");
        // серия длится с первого отказа серии, а не с того, что перевалил порог
        assertThat(events.get(1).getDetails()).containsEntry("unavailable_seconds", 25L).containsEntry("failed_calls", 3);
    }

    @Test
    void zeroThresholdStillNeedsAFailure() {
        properties.setComponentFailureThreshold(0);

        tracker.succeeded(ComponentKind.CODING_AGENT, AGENT, PROJECT);
        verifyNoInteractions(recorder);

        tracker.failed(ComponentKind.CODING_AGENT, AGENT, PROJECT, "ACP_TIMEOUT", "timed out");
        recorded(1);
    }

    @Test
    void webhookTargetOfOneNameInTwoProjectsIsTwoComponents() {
        tracker.failed(ComponentKind.WEBHOOK_TARGET, "release-hook", PROJECT, "transport_error", "refused");
        // цель с тем же именем в другом проекте отвечает — она другой компонент
        tracker.succeeded(ComponentKind.WEBHOOK_TARGET, "release-hook", OTHER_PROJECT);
        tracker.succeeded(ComponentKind.WEBHOOK_TARGET, "release-hook", PROJECT);

        List<UserActivityRecord> events = recorded(2);
        assertThat(events.get(1).getAction()).isEqualTo("component.recovered");
        assertThat(events.get(1).getEntityId()).isEqualTo("release-hook");
        assertThat(events.get(1).getDetails()).containsEntry("component_kind", "webhook_target");
    }

    @Test
    void sameNameOfDifferentKindsIsNotTheSameComponent() {
        tracker.failed(ComponentKind.CODING_AGENT, "gitlab", null, "ACP_TIMEOUT", "timed out");
        tracker.succeeded(ComponentKind.SCM_PROVIDER, "gitlab", null);

        recorded(1);
    }

    @Test
    void storeFailureAndRecoveryAreJournaledForTheStoreItself() {
        ArgumentCaptor<UserActivityWriter.StoreListener> listener = ArgumentCaptor.forClass(UserActivityWriter.StoreListener.class);
        tracker.subscribe();
        verify(writer).addStoreListener(listener.capture());
        properties.setSink(AuditUserActivityProperties.Sink.KAFKA);

        listener.getValue().storeFailed(new IllegalStateException("journal store is down"));
        listener.getValue().storeFailed(new IllegalStateException((String) null));
        listener.getValue().storeRecovered();

        List<UserActivityRecord> events = recorded(2);
        assertThat(events.get(0).getAction()).isEqualTo("component.unavailable");
        assertThat(events.get(0).getEntityType()).isEqualTo("journal_store");
        assertThat(events.get(0).getEntityId()).isEqualTo("kafka");
        assertThat(events.get(0).getProjectId()).isNull();
        assertThat(events.get(0).getErrorCode()).isEqualTo("store_unavailable");
        assertThat(events.get(0).getErrorMessage()).isEqualTo("journal store is down");
        assertThat(events.get(0).getDetails()).containsEntry("component_kind", "journal_store")
                .containsEntry("component", "kafka")
                .doesNotContainKey("project_id");
        assertThat(events.get(1).getAction()).isEqualTo("component.recovered");
        assertThat(events.get(1).getDetails()).containsEntry("failed_calls", 2);
    }

    @Test
    void longErrorMessageReachesTheColumnCutOnlyAfterMasking() {
        // секрет начинается до границы колонки и заканчивается после неё
        String jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ2aWN0aW0ifQ.SIGNATURECANARY";
        tracker.failed(ComponentKind.SCM_PROVIDER, "gitlab", null, "transport_error",
                "upstream said: " + "x".repeat(468) + " " + jwt + " end");

        // запись точки захвата несёт полный текст: усечение раньше маскировки оставляло обрывок секрета
        assertThat(recorded(1).get(0).getErrorMessage()).hasSizeGreaterThan(500);
        UserActivityEventEntity event = UserActivityEventFactory.create(recorded(1).get(0), null,
                new DefaultActivityDetailsSanitizer(new ObjectMapper()), Instant.EPOCH, "node-1");
        assertThat(event.getErrorMessage()).hasSize(500).contains("[REDACTED:jwt]").doesNotContain("eyJhbGciOiJIUzI1");
    }

    @Test
    void transitionInsideATransactionFollowsTheCommit() {
        TransactionSynchronizationManager.initSynchronization();

        tracker.failed(ComponentKind.CODING_AGENT, AGENT, PROJECT, "ACP_TIMEOUT", "timed out");
        // исход записан в транзакции: пока она не закоммичена, серии нет
        verifyNoInteractions(recorder);

        TransactionSynchronizationUtils.triggerAfterCommit();

        recorded(1);
    }

    @Test
    void rolledBackOutcomeLeavesNoEpisodeBehind() {
        TransactionSynchronizationManager.initSynchronization();
        tracker.failed(ComponentKind.CODING_AGENT, AGENT, PROJECT, "ACP_TIMEOUT", "timed out");
        TransactionSynchronizationManager.clearSynchronization();

        // отменённый исход не открывал серию — успех после него ничего не закрывает
        tracker.succeeded(ComponentKind.CODING_AGENT, AGENT, PROJECT);
        verifyNoInteractions(recorder);
    }

    @Test
    void journalStoreOutageIsNotSwitchedOffWithTheSystemCategory() {
        tracker.failed(ComponentKind.JOURNAL_STORE, "jdbc", null, "store_unavailable", "down");
        tracker.failed(ComponentKind.CODING_AGENT, AGENT, PROJECT, "ACP_TIMEOUT", "timed out");
        List<UserActivityRecord> events = recorded(2);

        assertThat(DefaultUserActivityRecorder.isJournalSelfEvent(events.get(0))).isTrue();
        assertThat(DefaultUserActivityRecorder.isJournalSelfEvent(events.get(1))).isFalse();
    }

    @Test
    void journalFailureNeverReachesTheCaller() {
        doThrow(new IllegalStateException("journal down")).when(recorder).record(any());

        assertThatCode(() -> tracker.failed(ComponentKind.CODING_AGENT, AGENT, PROJECT, "ACP_TIMEOUT", "timed out"))
                .doesNotThrowAnyException();
        // серия всё равно открыта: повторный отказ не пытается записать второе событие
        assertThatCode(() -> tracker.failed(ComponentKind.CODING_AGENT, AGENT, PROJECT, "ACP_TIMEOUT", "timed out"))
                .doesNotThrowAnyException();
        verify(recorder).record(any());
    }

    private List<UserActivityRecord> recorded(int count) {
        ArgumentCaptor<UserActivityRecord> captor = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, org.mockito.Mockito.times(count)).record(captor.capture());
        return captor.getAllValues();
    }
}
