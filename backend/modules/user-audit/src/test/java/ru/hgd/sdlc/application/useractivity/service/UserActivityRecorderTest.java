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
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestContextPort;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;

class UserActivityRecorderTest {

    private static final Instant NOW = Instant.parse("2026-11-23T10:15:30Z");

    private final UserActivitySettingsCache settings = mock(UserActivitySettingsCache.class);
    private final ActivityRequestContextPort requestContext = mock(ActivityRequestContextPort.class);
    private final UserActivityWriter writer = mock(UserActivityWriter.class);
    private final ClockPort clock = mock(ClockPort.class);
    private final UserActivityRecorder recorder = new DefaultUserActivityRecorder(settings,
            new DefaultActivityDetailsSanitizer(new ObjectMapper()), requestContext, writer, clock,
            new AuditUserActivityProperties());

    @BeforeEach
    void setUp() {
        when(settings.isEnabled(any(ActivityCategory.class))).thenReturn(true);
        when(clock.now()).thenReturn(NOW);
        when(requestContext.current()).thenReturn(Optional.empty());
        when(requestContext.currentActor()).thenReturn(Optional.empty());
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

        verifyNoInteractions(writer);
    }

    // вход прежде чем-либо доказывался записью в транзакции входа: теперь событие, как и все прочие,
    // уходит писателю — вход не ждёт журнала и не зависит от него
    @Test
    void loginEventIsEnqueuedWithTheCollectedFields() {
        recorder.record(UserActivityRecord.builder()
                .type(UserActivityType.LOGIN).action("auth.login").userId("alice").displayName("Alice A.")
                .details(Map.of("password", "never-written", "session", "s-1")).build());

        UserActivityEventEntity saved = enqueuedEvent();
        assertThat(saved.getEventType()).isEqualTo(UserActivityType.LOGIN);
        assertThat(saved.getUserId()).isEqualTo("alice");
        assertThat(saved.getUsernameSnapshot()).isEqualTo("Alice A.");
        assertThat(saved.getOccurredAt()).isEqualTo(NOW);
        // пароль в событии не остаётся даже в замаскированном виде
        assertThat(saved.getDetailsJson()).contains("\"session\":\"s-1\"").contains("\"password\":\"[redacted]\"");
    }

    @Test
    void loginEventWaitsForTheCommitOfTheLoginTransaction() {
        TransactionSynchronizationManager.initSynchronization();

        recorder.record(UserActivityRecord.builder()
                .type(UserActivityType.LOGIN).action("auth.login").userId("alice").build());

        verify(writer, never()).enqueue(any());
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        verify(writer).enqueue(any(UserActivityEventEntity.class));
    }

    @Test
    void failedLoginIsEnqueuedWithoutWaitingForTheCommit() {
        // транзакция входа вот-вот откатится: событие должно уйти в очередь до того
        TransactionSynchronizationManager.initSynchronization();

        recorder.recordIndependent(record(UserActivityType.LOGIN_FAILED));

        verify(writer).enqueue(any(UserActivityEventEntity.class));
    }

    // чтение ничего не меняет — ждать коммита нечего
    @Test
    void viewEventIsEnqueuedWithoutWaitingForTheCommit() {
        TransactionSynchronizationManager.initSynchronization();

        recorder.record(record(UserActivityType.USER_VIEW));

        verify(writer).enqueue(any(UserActivityEventEntity.class));
    }

    @Test
    void deliveryReportIsNotSwitchedOffWithItsCategory() {
        // иначе выключенная категория system скрывала бы и потерю событий
        when(settings.isEnabled(ActivityCategory.SYSTEM)).thenReturn(false);

        recorder.record(UserActivityRecord.builder().type(UserActivityType.AUDIT_DELIVERY_FAILED)
                .action("audit.delivery_lost").userId("system").build());

        // запись о самом журнале идёт общей очередью: нить вызова к хранилищу не обращается
        verify(writer).enqueue(any(UserActivityEventEntity.class));
    }

    // ---------- запись журнала о самом себе, изменения администратора и выгрузки ----------

    @Test
    void journalSelfEventsAdminChangesAndExportsGoThroughTheSameQueue() {
        recorder.record(UserActivityRecord.builder().type(UserActivityType.JOURNAL_PURGED)
                .action("journal.purged").userId("system").build());
        recorder.record(UserActivityRecord.builder().type(UserActivityType.ADMIN_SETTINGS_CHANGED)
                .action("settings.api_keys.create").userId("alice").build());
        recorder.record(UserActivityRecord.builder().type(UserActivityType.EXPORT)
                .action("runs.exported").userId("alice").build());

        verify(writer, times(3)).enqueue(any(UserActivityEventEntity.class));
    }

    /** Обычные действия остаются на очереди: цена их записи для вызывающего не изменилась. */
    @Test
    void ordinaryActionsStayOnTheWriterQueue() {
        recorder.record(record(UserActivityType.USER_MUTATION));
        recorder.record(record(UserActivityType.USER_VIEW));
        recorder.record(record(UserActivityType.ADMIN_SETTINGS_CHANGED));
        recorder.record(record(UserActivityType.API_KEY_USED));

        verify(writer, times(4)).enqueue(any(UserActivityEventEntity.class));
    }

    /** Запись журнала о самом себе подчиняется тому же правилу времени: действие, отменившееся с транзакцией, в журнале не остаётся. */
    @Test
    void journalSelfEventInsideATransactionIsEnqueuedAfterItsCommit() {
        TransactionSynchronizationManager.initSynchronization();

        recorder.record(UserActivityRecord.builder().type(UserActivityType.JOURNAL_ARCHIVED)
                .action("journal.archived").userId("system").build());

        verify(writer, never()).enqueue(any());
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        verify(writer).enqueue(any(UserActivityEventEntity.class));
    }

    // ---------- событие, не дошедшее до очереди ----------

    /** Отказ чтения настроек не выключает журнал задним числом: пока неизвестно, категория считается включённой. */
    @Test
    void settingsReadFailureDoesNotDropTheEvent() {
        when(settings.isEnabled(ActivityCategory.USER_MUTATION)).thenThrow(new IllegalStateException("settings store down"));

        recorder.record(record(UserActivityType.USER_MUTATION));

        verify(writer).enqueue(any(UserActivityEventEntity.class));
        verify(writer, never()).countDropped();
    }

    /** Последнее известное значение действует и при отказе: выключенная категория не включается сама собой. */
    @Test
    void settingsReadFailureFallsBackToTheLastKnownValue() {
        doReturn(false).when(settings).isEnabled(ActivityCategory.USER_MUTATION);
        recorder.record(record(UserActivityType.USER_MUTATION));
        verify(writer, never()).enqueue(any());

        doThrow(new IllegalStateException("settings store down")).when(settings).isEnabled(ActivityCategory.USER_MUTATION);
        recorder.record(record(UserActivityType.USER_MUTATION));
        verify(writer, never()).enqueue(any());
        verify(writer, never()).countDropped();

        doReturn(true).when(settings).isEnabled(ActivityCategory.USER_MUTATION);
        recorder.record(record(UserActivityType.USER_MUTATION));
        verify(writer).enqueue(any(UserActivityEventEntity.class));

        doThrow(new IllegalStateException("settings store down")).when(settings).isEnabled(ActivityCategory.USER_MUTATION);
        recorder.record(record(UserActivityType.USER_MUTATION));
        recorder.record(record(UserActivityType.USER_MUTATION));
        verify(writer, times(3)).enqueue(any(UserActivityEventEntity.class));
        verify(writer, never()).countDropped();
    }

    /** Событие, которое не удалось собрать, не дошло до очереди: сосчитано отдельно от потерянных. */
    @Test
    void eventThatCannotBeAssembledIsCountedAsDropped() {
        when(clock.now()).thenThrow(new IllegalStateException("clock is broken"));

        recorder.record(record(UserActivityType.USER_MUTATION));

        verify(writer, never()).enqueue(any());
        verify(writer).countDropped();
    }

    @Test
    void eventTheWriterRefusesIsCountedAsDroppedAndNeverBreaksTheCaller() {
        doThrow(new IllegalStateException("writer is stopped")).when(writer).enqueue(any());

        assertThatCode(() -> recorder.record(UserActivityRecord.builder()
                .type(UserActivityType.JOURNAL_PURGED).action("journal.purged").userId("system").build()))
                .doesNotThrowAnyException();

        verify(writer).countDropped();
    }

    @Test
    void mutationIsEnqueuedOnlyAfterCommit() {
        TransactionSynchronizationManager.initSynchronization();

        recorder.record(record(UserActivityType.USER_MUTATION));

        verify(writer, never()).enqueue(any());
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        verify(writer).enqueue(any(UserActivityEventEntity.class));
    }

    // Обработчик «после коммита» (отправка вебхука) пишет событие изнутри чужой синхронизации:
    // новая синхронизация в этот момент уже не вызовется — событие должно уйти в очередь сразу.
    @Test
    void mutationFromInsideAnAfterCommitCallbackIsEnqueuedImmediately() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                recorder.record(UserActivityRecord.builder().type(UserActivityType.USER_MUTATION)
                        .action("runs.cancel").userId("alice").displayName("Alice A.").build());
            }
        });

        TransactionSynchronizationUtils.triggerAfterCommit();

        verify(writer).enqueue(any(UserActivityEventEntity.class));
    }

    @Test
    void deniedAccessFromInsideAnAfterCommitCallbackIsEnqueuedImmediately() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                recorder.record(record(UserActivityType.ACCESS_DENIED));
            }
        });

        TransactionSynchronizationUtils.triggerAfterCommit();

        verify(writer).enqueue(any(UserActivityEventEntity.class));
    }

    @Test
    void mutationWithoutTransactionIsEnqueuedImmediately() {
        recorder.record(record(UserActivityType.USER_MUTATION));

        verify(writer).enqueue(any(UserActivityEventEntity.class));
    }

    @Test
    void interceptorRecordIsEnqueuedEvenForAdminCategory() {
        recorder.recordAfterRequest(record(UserActivityType.ADMIN_SETTINGS_CHANGED));

        verify(writer).enqueue(any(UserActivityEventEntity.class));
    }

    // отказ очереди писателя — не отказ операции; исключение из afterCommit дошло бы до клиента
    // уже после коммита, поэтому не выходит и оттуда
    @Test
    void journalFailureNeverBreaksTheCaller() {
        doThrow(new IllegalStateException("writer is stopped")).when(writer).enqueue(any());

        assertThatCode(() -> {
            recorder.recordAfterRequest(record(UserActivityType.USER_MUTATION));
            recorder.recordIndependent(record(UserActivityType.LOGIN_FAILED));
            recorder.record(UserActivityRecord.builder().type(UserActivityType.LOGIN).userId("alice").build());
        }).doesNotThrowAnyException();

        TransactionSynchronizationManager.initSynchronization();
        assertThatCode(() -> recorder.record(record(UserActivityType.USER_MUTATION))).doesNotThrowAnyException();
        verify(writer, times(3)).enqueue(any());
        assertThatCode(TransactionSynchronizationUtils::triggerAfterCommit).doesNotThrowAnyException();
        verify(writer, times(4)).enqueue(any());
    }

    // ---------- повтор события с заданным идентификатором ----------

    /**
     * Событие с идентификатором журнал узнаёт много раз — от каждой точки, предлагающей тот же факт;
     * в очередь ему достаточно уйти один раз: хранилище повтор и так отбрасывает.
     */
    @Test
    void eventOfferedAgainWithTheSameIdIsNotEnqueuedTwice() {
        UUID event = UUID.randomUUID();

        recorder.recordIndependent(identified(event));
        recorder.recordIndependent(identified(event));
        // тот же факт, предложенный второй раз тем же идентификатором, в очередь не идёт

        verify(writer, times(1)).enqueue(any(UserActivityEventEntity.class));
        // иной факт — иное событие: оно идёт в очередь
        recorder.recordIndependent(identified(UUID.randomUUID()));
        verify(writer, times(2)).enqueue(any(UserActivityEventEntity.class));
    }

    /** Запомненный идентификатор живёт срок жизни и не дольше: по истечении срока повтор проходит. */
    @Test
    void repeatedOfferPassesAgainOnceTheRememberedIdHasExpired() {
        UUID session = UUID.randomUUID();
        recorder.recordIndependent(identified(session));

        when(clock.now()).thenReturn(NOW.plus(AuditJournalDefaults.Recorder.EVENT_ID_LIFETIME.minusSeconds(1)));
        recorder.recordIndependent(identified(session));
        verify(writer, times(1)).enqueue(any(UserActivityEventEntity.class));

        when(clock.now()).thenReturn(NOW.plus(AuditJournalDefaults.Recorder.EVENT_ID_LIFETIME));
        recorder.recordIndependent(identified(session));
        verify(writer, times(2)).enqueue(any(UserActivityEventEntity.class));
    }

    /** Писатель отказал — событие не записано: его повтор проходит сразу, не дожидаясь срока жизни кеша. */
    @Test
    void repeatedOfferPassesRightAfterTheWriterRejectedTheEvent() {
        UUID session = UUID.randomUUID();
        doThrow(new IllegalStateException("writer is stopped")).doNothing().when(writer).enqueue(any());

        recorder.recordIndependent(identified(session));
        verify(writer).countDropped();
        recorder.recordIndependent(identified(session));

        // второй вызов писатель принял: событие в очереди, и теперь его повтор журнал отсекает
        recorder.recordIndependent(identified(session));
        verify(writer, times(2)).enqueue(any(UserActivityEventEntity.class));
        verify(writer, times(1)).countDropped();
    }

    /** Запись журнала о самом себе идёт писателю всегда: кеш повторов её не отсекает. */
    @Test
    void journalSelfEventIsNeverHeldBackAsARepeat() {
        UserActivityRecord report = UserActivityRecord.builder().id(UUID.randomUUID())
                .type(UserActivityType.AUDIT_DELIVERY_FAILED).action("audit.delivery_lost").userId("system").build();

        recorder.record(report);
        recorder.record(report);

        verify(writer, times(2)).enqueue(any(UserActivityEventEntity.class));
    }

    /** Событие без заданного идентификатора повтором не бывает: каждое предложение идёт в очередь. */
    @Test
    void eventWithoutAGivenIdIsNeverHeldBack() {
        recorder.recordIndependent(record(UserActivityType.LOGIN_FAILED));
        recorder.recordIndependent(record(UserActivityType.LOGIN_FAILED));

        verify(writer, times(2)).enqueue(any(UserActivityEventEntity.class));
    }

    /** Часы не ответили: кеш в сторону — событие с заданным идентификатором доходит до писателя и не считается потерянным. */
    @Test
    void eventWithAGivenIdReachesTheWriterEvenWhenTheClockIsUnknown() {
        when(clock.now()).thenReturn(null);

        recorder.recordIndependent(identified(UUID.randomUUID()));
        recorder.recordIndependent(identified(UUID.randomUUID()));

        verify(writer, times(2)).enqueue(any(UserActivityEventEntity.class));
        verify(writer, never()).countDropped();
    }

    /** Событие, отменённое вместе с транзакцией, до писателя не дошло: его идентификатор не запоминается. */
    @Test
    void idIsRememberedOnlyOnceTheEventReachesTheWriter() {
        UserActivityRecord login = UserActivityRecord.builder().id(UUID.randomUUID()).type(UserActivityType.LOGIN)
                .action("auth.login").userId("alice").build();
        TransactionSynchronizationManager.initSynchronization();

        recorder.record(login);
        verify(writer, never()).enqueue(any());

        // транзакция откатилась: повтор в новой идёт в очередь
        TransactionSynchronizationManager.clearSynchronization();
        recorder.record(login);
        verify(writer).enqueue(any(UserActivityEventEntity.class));
    }

    /** Событие с заданным идентификатором, как его предлагает точка захвата: неудачный вход. */
    private static UserActivityRecord identified(UUID eventId) {
        return UserActivityRecord.builder().id(eventId).type(UserActivityType.LOGIN_FAILED)
                .action("auth.login").userId("alice").result(ActivityResult.DENIED).errorCode("wrong_password").build();
    }

    // ---------- сам кеш идентификаторов ----------

    /** Кеш ограничен: сверх предела забывается самый старый идентификатор, пусть и с неистёкшим сроком. */
    @Test
    void recentIdsForgetTheOldestOnceTheLimitIsReached() {
        DefaultUserActivityRecorder.RecentEventIds recent =
                new DefaultUserActivityRecorder.RecentEventIds(2, Duration.ofMinutes(10), clock);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID third = UUID.randomUUID();
        recent.remember(first);
        recent.remember(second);

        recent.remember(third);

        assertThat(recent.size()).isEqualTo(2);
        assertThat(recent.seen(first)).isFalse();
        assertThat(recent.seen(second)).isTrue();
        assertThat(recent.seen(third)).isTrue();
    }

    /** Просроченные записи уходят раньше, чем вытесняются свежие: место находится и без потерь. */
    @Test
    void expiredIdsLeaveTheCacheBeforeFreshOnesAreEvicted() {
        DefaultUserActivityRecorder.RecentEventIds recent =
                new DefaultUserActivityRecorder.RecentEventIds(2, Duration.ofMinutes(10), clock);
        UUID expired = UUID.randomUUID();
        UUID fresh = UUID.randomUUID();
        recent.remember(expired);
        when(clock.now()).thenReturn(NOW.plus(Duration.ofMinutes(5)));
        recent.remember(fresh);
        when(clock.now()).thenReturn(NOW.plus(Duration.ofMinutes(11)));
        UUID latecomer = UUID.randomUUID();

        recent.remember(latecomer);

        assertThat(recent.seen(expired)).isFalse();
        assertThat(recent.seen(fresh)).isTrue();
        assertThat(recent.seen(latecomer)).isTrue();
        assertThat(recent.size()).isEqualTo(2);
    }

    /** Повтор не продлевает срок записи: потерянное писателем после приёма событие записывается повторным предложением по истечении срока. */
    @Test
    void repeatDoesNotProlongTheRememberedId() {
        DefaultUserActivityRecorder.RecentEventIds recent =
                new DefaultUserActivityRecorder.RecentEventIds(10, Duration.ofMinutes(10), clock);
        UUID id = UUID.randomUUID();
        recent.remember(id);
        when(clock.now()).thenReturn(NOW.plus(Duration.ofMinutes(9)));
        assertThat(recent.seen(id)).isTrue();

        when(clock.now()).thenReturn(NOW.plus(Duration.ofMinutes(10)));

        assertThat(recent.seen(id)).isFalse();
    }

    /** Сборочный предел кеша — десять тысяч идентификаторов: одиннадцатитысячный вытесняет первый. */
    @Test
    void assembledCacheHoldsTenThousandIds() {
        DefaultUserActivityRecorder.RecentEventIds recent = new DefaultUserActivityRecorder.RecentEventIds(clock);
        UUID first = UUID.randomUUID();
        recent.remember(first);
        for (int i = 1; i < AuditJournalDefaults.Recorder.MAX_REMEMBERED_EVENT_IDS; i++) {
            recent.remember(UUID.randomUUID());
        }
        assertThat(recent.seen(first)).isTrue();

        recent.remember(UUID.randomUUID());

        assertThat(recent.size()).isEqualTo(AuditJournalDefaults.Recorder.MAX_REMEMBERED_EVENT_IDS);
        assertThat(recent.seen(first)).isFalse();
    }

    /** Часы не ответили: кеш ничего не помнит и не мешает — повтор идёт писателю. */
    @Test
    void recentIdsStayAsideWhenTheClockIsUnknown() {
        when(clock.now()).thenReturn(null);
        DefaultUserActivityRecorder.RecentEventIds recent = new DefaultUserActivityRecorder.RecentEventIds(clock);
        UUID id = UUID.randomUUID();

        recent.remember(id);

        assertThat(recent.size()).isZero();
        assertThat(recent.seen(id)).isFalse();
    }

    @Test
    void actorAndContextAreTakenFromTheCurrentRequestWhenNotGiven() {
        when(requestContext.currentActor()).thenReturn(Optional.of(new ActivityActor("bob", "Bob B.")));
        when(requestContext.current()).thenReturn(Optional.of(
                new ActivityRequestContext("203.0.113.42", "UA/1", "PATCH", "/api/x", "req-1", 204)));

        recorder.record(UserActivityRecord.builder().type(UserActivityType.ADMIN_USER_CHANGED)
                .action("admin.user.updated").entityTitle("bob").build());

        UserActivityEventEntity saved = enqueuedEvent();
        assertThat(saved.getUserId()).isEqualTo("bob");
        assertThat(saved.getUsernameSnapshot()).isEqualTo("Bob B.");
        assertThat(saved.getIp()).isEqualTo("203.0.113.42");
        assertThat(saved.getUserAgent()).isEqualTo("UA/1");
        assertThat(saved.getHttpPath()).isEqualTo("/api/x");
        assertThat(saved.getRequestId()).isEqualTo("req-1");
        assertThat(saved.getStatusCode()).isEqualTo(204);
    }

    // изменение учётной записи сделал администратор: актёр события — из его запроса, а не «аноним»
    @Test
    void accountChangeWithoutAnActorTakesTheActorFromTheAdministratorsRequest() {
        when(requestContext.currentActor()).thenReturn(Optional.of(new ActivityActor("bob", "Bob B.")));

        recorder.record(UserActivityRecord.builder().type(UserActivityType.ADMIN_USER_CHANGED)
                .action("admin.user.disabled")
                .entityType("user").entityId("u-1").entityTitle("carol").build());

        UserActivityEventEntity saved = enqueuedEvent();
        assertThat(saved.getUserId()).isEqualTo("bob");
        assertThat(saved.getUsernameSnapshot()).isEqualTo("Bob B.");
        assertThat(saved.getEntityId()).isEqualTo("u-1");
    }

    @Test
    void recordWithoutActorBecomesAnonymousWithDefaults() {
        recorder.recordIndependent(UserActivityRecord.builder()
                .type(UserActivityType.LOGIN_FAILED).userId("  ").result(ActivityResult.DENIED).errorCode("invalid_credentials").build());

        UserActivityEventEntity saved = enqueuedEvent();
        assertThat(saved.getUserId()).isEqualTo("anonymous");
        assertThat(saved.getAction()).isEqualTo("login_failed");
        assertThat(saved.getResult()).isEqualTo(ActivityResult.DENIED);
        assertThat(saved.getErrorCode()).isEqualTo("invalid_credentials");
        assertThat(saved.getCoalesceCount()).isEqualTo(1);
    }

    @Test
    void fieldsAreCutToColumnSizes() {
        recorder.recordAfterRequest(UserActivityRecord.builder().type(UserActivityType.USER_MUTATION)
                .action("a".repeat(500)).userId("u".repeat(500)).entityTitle("t".repeat(500)).build());

        UserActivityEventEntity saved = enqueuedEvent();
        assertThat(saved.getAction()).hasSize(128);
        assertThat(saved.getUserId()).hasSize(128);
        assertThat(saved.getUsernameSnapshot()).hasSize(128);
        assertThat(saved.getEntityTitleSnapshot()).hasSize(255);
    }

    private static UserActivityRecord record(UserActivityType type) {
        return UserActivityRecord.builder().type(type).userId("alice").action("test.action").build();
    }

    // отображаемое имя учётной записи журнал не дочитывает: событию остаётся логин, с которым оно пришло
    @Test
    void eventWithoutADisplayNameStaysWithItsLogin() {
        recorder.record(UserActivityRecord.builder().type(UserActivityType.API_KEY_USED)
                .action("api_key.authenticated").userId("admin").build());

        assertThat(enqueuedEvent().getUserId()).isEqualTo("admin");
        assertThat(enqueuedEvent().getUsernameSnapshot()).isEqualTo("admin");
    }

    @Test
    void failedLoginIsNotAttributedToTheOneWhoAuthenticatedTheRequest() {
        // запрос неудачного входа принёс чужой действующий токен
        when(requestContext.currentActor()).thenReturn(Optional.of(new ActivityActor("alice", "Alice A.")));

        recorder.recordIndependent(UserActivityRecord.builder().type(UserActivityType.LOGIN_FAILED)
                .userId("bob").result(ActivityResult.DENIED).build());

        UserActivityEventEntity saved = enqueuedEvent();
        assertThat(saved.getUserId()).isEqualTo("bob");
        assertThat(saved.getUsernameSnapshot()).isEqualTo("bob");
    }

    /** Единственное событие, которое рекордер отдал писателю. */
    private UserActivityEventEntity enqueuedEvent() {
        ArgumentCaptor<UserActivityEventEntity> enqueued = ArgumentCaptor.forClass(UserActivityEventEntity.class);
        verify(writer).enqueue(enqueued.capture());
        return enqueued.getValue();
    }
}
