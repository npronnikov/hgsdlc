package ru.hgd.sdlc.application.useractivity.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronizationUtils;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.useractivity.model.ActivityActor;
import ru.hgd.sdlc.application.useractivity.model.ActivityRequestContext;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestContextPort;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class UserActivityRecorderTest {

    private static final Instant NOW = Instant.parse("2026-11-23T10:15:30Z");

    private final UserActivitySettingsCache settings = mock(UserActivitySettingsCache.class);
    private final ActivityRequestContextPort requestContext = mock(ActivityRequestContextPort.class);
    private final UserActivityEventSink sink = mock(UserActivityEventSink.class);
    private final UserActivityWriter writer = mock(UserActivityWriter.class);
    private final ClockPort clock = mock(ClockPort.class);
    private final ru.hgd.sdlc.application.auth.port.out.UserRepository users =
            mock(ru.hgd.sdlc.application.auth.port.out.UserRepository.class);
    private final UserActivityRecorder recorder = new DefaultUserActivityRecorder(settings,
            new DefaultActivityDetailsSanitizer(new ObjectMapper()), requestContext, sink, writer, clock, users,
            new AuditUserActivityProperties());

    @BeforeEach
    void setUp() {
        when(settings.isEnabled(any(ActivityCategory.class))).thenReturn(true);
        when(clock.now()).thenReturn(NOW);
        when(requestContext.current()).thenReturn(Optional.empty());
        when(requestContext.currentActor()).thenReturn(Optional.empty());
        when(sink.joinsTransaction()).thenReturn(true);
    }

    @AfterEach
    void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void disabledCategoryIsNotWritten() {
        when(settings.isEnabled(ActivityCategory.USER_MUTATION)).thenReturn(false);

        recorder.record(record(UserActivityType.USER_MUTATION));

        verifyNoInteractions(sink, writer);
    }

    @Test
    void proofEventIsWrittenInTheCurrentTransaction() {
        recorder.record(UserActivityRecord.builder()
                .type(UserActivityType.LOGIN).action("auth.login").userId("alice").displayName("Alice A.")
                .details(Map.of("password", "never-written", "session", "s-1")).build());

        UserActivityEvent saved = joinedEvent();
        verifyNoInteractions(writer);
        assertThat(saved.eventType()).isEqualTo("LOGIN");
        assertThat(saved.userId()).isEqualTo("alice");
        assertThat(saved.usernameSnapshot()).isEqualTo("Alice A.");
        assertThat(saved.occurredAt()).isEqualTo(NOW);
        assertThat(saved.schemaVersion()).isEqualTo(UserActivityEvent.SCHEMA_VERSION);
        assertThat(saved.details()).containsEntry("session", "s-1").containsEntry("password", "[redacted]");
    }

    @Test
    void proofEventGoesAfterCommitWhenTheStoreDoesNotShareTheTransaction() {
        when(sink.joinsTransaction()).thenReturn(false);
        TransactionSynchronizationManager.initSynchronization();

        recorder.record(UserActivityRecord.builder().type(UserActivityType.LOGIN).action("auth.login").userId("alice").build());

        verify(sink, never()).append(any());
        verify(sink, never()).appendInCallerTransaction(any());
        verify(writer, never()).enqueue(any());
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        verify(writer).enqueue(any(UserActivityEventEntity.class));
        verify(sink, never()).append(any());
        verify(sink, never()).appendInCallerTransaction(any());
    }

    @Test
    void failedLoginIsWrittenInIndependentTransaction() {
        recorder.recordIndependent(record(UserActivityType.LOGIN_FAILED));

        verify(writer).appendNow(any(UserActivityEventEntity.class));
        verify(sink, never()).append(any());
    }

    @Test
    void deliveryReportIsNotSwitchedOffWithItsCategory() {
        // иначе выключенная категория system скрывала бы и потерю событий
        when(settings.isEnabled(ActivityCategory.SYSTEM)).thenReturn(false);

        recorder.record(UserActivityRecord.builder().type(UserActivityType.AUDIT_DELIVERY_FAILED)
                .action("audit.delivery_lost").userId("system").build());

        verify(writer).enqueue(any(UserActivityEventEntity.class));
    }

    @Test
    void integrityFailureIsNotSwitchedOffWithItsCategory() {
        // иначе выключенная категория export скрывала бы и найденное изменение журнала
        when(settings.isEnabled(ActivityCategory.EXPORT)).thenReturn(false);

        recorder.record(UserActivityRecord.builder().type(UserActivityType.JOURNAL_INTEGRITY_FAILED)
                .action("journal.integrity_failed").userId("system").build());

        verify(sink).appendInCallerTransaction(any());
    }

    @Test
    void mutationIsEnqueuedOnlyAfterCommit() {
        TransactionSynchronizationManager.initSynchronization();

        recorder.record(record(UserActivityType.USER_MUTATION));

        verify(writer, never()).enqueue(any());
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        verify(writer).enqueue(any(UserActivityEventEntity.class));
        verify(sink, never()).append(any());
    }

    // Обработчик «после коммита» (отправка вебхука) пишет событие изнутри чужой синхронизации:
    // новая синхронизация в этот момент уже не вызовется — событие должно уйти в очередь сразу.
    @Test
    void mutationFromInsideAnAfterCommitCallbackIsEnqueuedImmediately() {
        when(sink.joinsTransaction()).thenReturn(false);
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                recorder.record(UserActivityRecord.builder().type(UserActivityType.INTEGRATION_CALL)
                        .action("integration.webhook").userId("alice").displayName("Alice A.").build());
            }
        });

        TransactionSynchronizationUtils.triggerAfterCommit();

        verify(writer).enqueue(any(UserActivityEventEntity.class));
    }

    @Test
    void proofEventFromInsideAnAfterCommitCallbackIsNotAppendedToTheFinishedTransaction() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                recorder.record(record(UserActivityType.ACCESS_DENIED));
            }
        });

        TransactionSynchronizationUtils.triggerAfterCommit();

        verify(sink, never()).appendInCallerTransaction(any());
        verify(writer).enqueue(any(UserActivityEventEntity.class));
    }

    @Test
    void mutationWithoutTransactionIsEnqueuedImmediately() {
        recorder.record(record(UserActivityType.USER_MUTATION));

        verify(writer).enqueue(any(UserActivityEventEntity.class));
    }

    @Test
    void interceptorRecordIsEnqueuedEvenForProofCategory() {
        recorder.recordAfterRequest(record(UserActivityType.ADMIN_SETTINGS_CHANGED));

        verify(writer).enqueue(any(UserActivityEventEntity.class));
        verify(sink, never()).append(any());
    }

    @Test
    void asyncFailureNeverBreaksTheCaller() {
        org.mockito.Mockito.doThrow(new IllegalStateException("db down")).when(writer).enqueue(any());
        org.mockito.Mockito.doThrow(new IllegalStateException("db down")).when(writer).appendNow(any());

        recorder.recordAfterRequest(record(UserActivityType.USER_MUTATION));
        recorder.recordIndependent(record(UserActivityType.SESSION_EXPIRED));

        verify(writer).enqueue(any());
        verify(writer).appendNow(any());
    }

    @Test
    void failureOfJoinedEventRollsBackTheBusinessOperation() {
        org.mockito.Mockito.doThrow(new IllegalStateException("db down")).when(sink).appendInCallerTransaction(any());

        // клиенту — понятный отказ журнала, а не внутренняя ошибка хранилища; причина остаётся причиной
        assertThatThrownBy(() -> recorder.record(record(UserActivityType.LOGIN)))
                .isInstanceOf(ru.hgd.sdlc.domain.useractivity.JournalUnavailableException.class)
                .hasCauseInstanceOf(IllegalStateException.class);
    }

    @Test
    void actorAndContextAreTakenFromTheCurrentRequestWhenNotGiven() {
        when(requestContext.currentActor()).thenReturn(Optional.of(new ActivityActor("bob", "Bob B.")));
        when(requestContext.current()).thenReturn(Optional.of(
                new ActivityRequestContext("203.0.113.42", "UA/1", "PATCH", "/api/x", "req-1", 204)));

        recorder.record(UserActivityRecord.builder().type(UserActivityType.ADMIN_USER_CHANGED)
                .action("admin.user.updated").entityTitle("bob").build());

        UserActivityEvent saved = joinedEvent();
        assertThat(saved.userId()).isEqualTo("bob");
        assertThat(saved.usernameSnapshot()).isEqualTo("Bob B.");
        assertThat(saved.ip()).isEqualTo("203.0.113.42");
        assertThat(saved.userAgent()).isEqualTo("UA/1");
        assertThat(saved.httpPath()).isEqualTo("/api/x");
        assertThat(saved.requestId()).isEqualTo("req-1");
        assertThat(saved.statusCode()).isEqualTo(204);
    }

    // принудительное завершение чужих входов сделал администратор: тип события тот же, что у истёкшей сессии,
    // а актёр — из его запроса, а не «аноним»
    @Test
    void forcedSessionTerminationTakesTheActorFromTheAdministratorsRequest() {
        when(requestContext.currentActor()).thenReturn(Optional.of(new ActivityActor("bob", "Bob B.")));

        recorder.record(UserActivityRecord.builder().type(UserActivityType.SESSION_EXPIRED)
                .action(UserActivityEventFactory.SESSION_TERMINATED_ACTION)
                .entityType("user").entityId("u-1").entityTitle("carol").build());

        UserActivityEvent saved = joinedEvent();
        assertThat(saved.userId()).isEqualTo("bob");
        assertThat(saved.usernameSnapshot()).isEqualTo("Bob B.");
        assertThat(saved.entityId()).isEqualTo("u-1");
    }

    @Test
    void recordWithoutActorBecomesAnonymousWithDefaults() {
        recorder.recordIndependent(UserActivityRecord.builder()
                .type(UserActivityType.LOGIN_FAILED).userId("  ").result(ActivityResult.DENIED).errorCode("invalid_credentials").build());

        ArgumentCaptor<UserActivityEventEntity> saved = ArgumentCaptor.forClass(UserActivityEventEntity.class);
        verify(writer).appendNow(saved.capture());
        assertThat(saved.getValue().getUserId()).isEqualTo("anonymous");
        assertThat(saved.getValue().getAction()).isEqualTo("login_failed");
        assertThat(saved.getValue().getResult()).isEqualTo(ActivityResult.DENIED);
        assertThat(saved.getValue().getErrorCode()).isEqualTo("invalid_credentials");
        assertThat(saved.getValue().getCoalesceCount()).isEqualTo(1);
    }

    @Test
    void fieldsAreCutToColumnSizes() {
        recorder.recordAfterRequest(UserActivityRecord.builder().type(UserActivityType.USER_MUTATION)
                .action("a".repeat(500)).userId("u".repeat(500)).entityTitle("t".repeat(500)).build());

        ArgumentCaptor<UserActivityEventEntity> saved = ArgumentCaptor.forClass(UserActivityEventEntity.class);
        verify(writer).enqueue(saved.capture());
        assertThat(saved.getValue().getAction()).hasSize(128);
        assertThat(saved.getValue().getUserId()).hasSize(128);
        assertThat(saved.getValue().getUsernameSnapshot()).hasSize(128);
        assertThat(saved.getValue().getEntityTitleSnapshot()).hasSize(255);
    }

    private static UserActivityRecord record(UserActivityType type) {
        return UserActivityRecord.builder().type(type).userId("alice").action("test.action").build();
    }

    @Test
    void eventWithoutADisplayNameGetsTheUsersCurrentOneByLogin() {
        // запрос по API-ключу и поток планировщика знают только логин
        when(users.findByUsername("admin")).thenReturn(java.util.Optional.of(
                ru.hgd.sdlc.domain.auth.User.builder().username("admin").displayName("Ada Lovelace").build()));

        recorder.record(UserActivityRecord.builder().type(UserActivityType.API_KEY_USED)
                .action("api_key.authenticated").userId("admin").build());

        assertThat(joinedEvent().usernameSnapshot()).isEqualTo("Ada Lovelace");
    }

    @Test
    void failedLoginIsNotAttributedToTheOneWhoAuthenticatedTheRequest() {
        // запрос неудачного входа принёс чужой действующий токен
        when(requestContext.currentActor()).thenReturn(Optional.of(new ActivityActor("alice", "Alice A.")));

        recorder.recordIndependent(UserActivityRecord.builder().type(UserActivityType.LOGIN_FAILED)
                .userId("bob").result(ActivityResult.DENIED).build());

        ArgumentCaptor<UserActivityEventEntity> saved = ArgumentCaptor.forClass(UserActivityEventEntity.class);
        verify(writer).appendNow(saved.capture());
        assertThat(saved.getValue().getUserId()).isEqualTo("bob");
        assertThat(saved.getValue().getUsernameSnapshot()).isEqualTo("bob");
    }

    @Test
    void missingDisplayNameNeverBreaksTheEvent() {
        when(users.findByUsername("ghost")).thenThrow(new IllegalStateException("lookup failed"));

        recorder.record(UserActivityRecord.builder().type(UserActivityType.API_KEY_USED)
                .action("api_key.authenticated").userId("ghost").build());

        assertThat(joinedEvent().usernameSnapshot()).isEqualTo("ghost");
    }

    /** Событие, которое рекордер отдал адаптеру в транзакции операции, — в виде контракта. */
    private UserActivityEvent joinedEvent() {
        ArgumentCaptor<List<UserActivityEvent>> appended = ArgumentCaptor.forClass(List.class);
        verify(sink).appendInCallerTransaction(appended.capture());
        assertThat(appended.getValue()).hasSize(1);
        return appended.getValue().get(0);
    }
}
