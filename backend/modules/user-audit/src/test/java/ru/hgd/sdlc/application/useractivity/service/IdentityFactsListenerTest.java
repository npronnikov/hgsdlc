package ru.hgd.sdlc.application.useractivity.service;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.event.TransactionalEventListenerFactory;
import ru.hgd.sdlc.application.auth.event.LoginRejected;
import ru.hgd.sdlc.application.useractivity.model.ActivityRequestContext;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestContextPort;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Единственный факт модуля identity, который читает журнал, — отклонённый вход: событие прежнего
 * состава (тип, действие, сведения), а служба входа журнал не знает. Отказ пишется независимо
 * от транзакции входа и переживает её откат.
 */
class IdentityFactsListenerTest {

    private final UserActivityRecorder recorder = mock(UserActivityRecorder.class);
    private final ActivityRequestContextPort requestContext = mock(ActivityRequestContextPort.class);
    private final IdentityFactsListener listener = new IdentityFactsListener(recorder, requestContext);

    @Test
    void rejectedLoginIsRecordedIndependentlyWithItsReason() {
        listener.on(new LoginRejected("admin", "admin", "wrong_password"));

        ArgumentCaptor<UserActivityRecord> event = ArgumentCaptor.forClass(UserActivityRecord.class);
        // отказ обязан пережить откат транзакции входа — пишется, не дожидаясь коммита
        verify(recorder).recordIndependent(event.capture());
        assertThat(event.getValue().getType()).isEqualTo(UserActivityType.LOGIN_FAILED);
        assertThat(event.getValue().getUserId()).isEqualTo("admin");
        assertThat(event.getValue().getErrorCode()).isEqualTo("wrong_password");
        assertThat(event.getValue().getDetails()).containsEntry("reason", "wrong_password")
                .containsEntry("attempted_username", "admin");
    }

    // в поле логина по ошибке вводят пароль: текст без учётной записи хранится сокращённо
    @Test
    void rejectedLoginOfAnUnknownAccountKeepsOnlyALengthRange() {
        listener.on(new LoginRejected("ghost", null, "user_not_found"));

        ArgumentCaptor<UserActivityRecord> event = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder).recordIndependent(event.capture());
        assertThat(event.getValue().getUserId()).isEqualTo("[unrecognized login, 5-8 chars]");
        assertThat(event.getValue().getUserId().toString()).doesNotContain("ghost");
    }

    // отказ без проверки пароля ничего не стоит отправителю: поток таких входов с одного адреса сливается в окно
    @Test
    void cheapRejectionsFromOneAddressAreCoalescedAndTheRepeatsNeedNoExplicitFlush() {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-23T10:00:00Z"));
        when(requestContext.current()).thenReturn(Optional.of(context("10.0.0.1")));
        IdentityFactsListener timed = new IdentityFactsListener(recorder, requestContext, now::get);

        timed.on(unknownLogin("ghost"));
        timed.on(unknownLogin("ghost"));
        timed.on(unknownLogin("ghost"));

        // первое событие окна пишется сразу, повторы только считаются
        assertThat(independent()).hasSize(1);

        // окно закрылось, и пришёл новый отказ: повторы дописываются одним событием с их числом — без
        // явного вызова очистки, — а новый отказ открывает своё окно и пишется сразу
        now.set(Instant.parse("2026-12-23T10:02:00Z"));
        timed.on(unknownLogin("ghost"));

        assertThat(independent()).hasSize(3);
        UserActivityRecord trailing = independent().get(1);
        assertThat(trailing.getDetails()).containsEntry("repeats", true).containsEntry("requests_in_window", 2);
        assertThat(independent().getLast().getDetails()).doesNotContainKey("repeats");
        verify(recorder, never()).record(any());
    }

    /** Последний поток повторов записывается и без нового отказа: окно закрывается — его дописывает таймер. */
    @Test
    void repeatsOfAClosedWindowAreWrittenByTheTimerWithoutANewRejection() throws Exception {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-23T10:00:00Z"));
        when(requestContext.current()).thenReturn(Optional.of(context("10.0.0.1")));
        IdentityFactsListener timed = new IdentityFactsListener(recorder, requestContext, now::get);
        timed.start();
        try {
            timed.on(unknownLogin("ghost"));
            timed.on(unknownLogin("ghost"));
            assertThat(independent()).hasSize(1);

            now.set(Instant.parse("2026-12-23T10:02:00Z"));
            // окно закрылось, новых отказов нет
            timed.flushQuietlyForTest();
            assertThat(independent()).hasSize(2);
            assertThat(independent().getLast().getDetails()).containsEntry("repeats", true).containsEntry("requests_in_window", 1);
        } finally {
            timed.stop();
        }
    }

    /** Остановка экземпляра дописывает не записанные повторы — пока писатель журнала ещё принимает. */
    @Test
    void stopWritesTheRepeatsOfOpenWindows() {
        when(requestContext.current()).thenReturn(Optional.of(context("10.0.0.1")));
        listener.start();
        listener.on(unknownLogin("ghost"));
        listener.on(unknownLogin("ghost"));
        assertThat(independent()).hasSize(1);

        listener.stop();

        assertThat(independent()).hasSize(2);
        assertThat(independent().getLast().getDetails()).containsEntry("repeats", true).containsEntry("requests_in_window", 1);
    }

    @Test
    void rejectionWithoutRequestContextIsWrittenEveryTime() {
        IdentityFactsListener noContext = new IdentityFactsListener(recorder, (ActivityRequestContextPort) null);

        noContext.on(unknownLogin("ghost"));
        noContext.on(unknownLogin("ghost"));

        assertThat(independent()).hasSize(2);
    }

    // журнал не мешает операции, факт о которой не смог записать
    @Test
    void writerFailureDoesNotReachThePublisher() {
        doThrow(new IllegalStateException("journal store is down")).when(recorder).record(any());

        listener.on(new LoginRejected("admin", "admin", "wrong_password"));

        verify(recorder).recordIndependent(any());
    }

    // журнал не работает в транзакции издателя: отказ обрабатывается после её конца и переживает откат
    @Test
    void rejectionSurvivesRollbackAndIsWrittenOnlyAfterTheTransactionEnds() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(UserActivityRecorder.class, () -> recorder);
            context.registerBean(IdentityFactsListener.class);
            // в приложении её даёт TransactionAutoConfiguration: без неё транзакционная подписка не действует
            context.registerBean(TransactionalEventListenerFactory.class);
            context.refresh();
            TransactionTemplate transactions = new TransactionTemplate(new DataSourceTransactionManager(
                    new DriverManagerDataSource("jdbc:h2:mem:identity-facts", "sa", "")));

            assertThatThrownBy(() -> transactions.executeWithoutResult(status -> {
                context.publishEvent(new LoginRejected("admin", "admin", "wrong_password"));
                // в транзакции ещё ничего не записано
                verify(recorder, never()).recordIndependent(any());
                throw new IllegalStateException("business operation failed");
            })).isInstanceOf(IllegalStateException.class);
            // отказ, обязанный пережить откат, записан после него
            assertThat(independent()).extracting(UserActivityRecord::getErrorCode).containsExactly("wrong_password");
        }
    }

    private static LoginRejected unknownLogin(String typed) {
        return new LoginRejected(typed, null, "user_not_found");
    }

    private static ActivityRequestContext context(String ip) {
        return new ActivityRequestContext(ip, null, "POST", "/api/v1/auth/login", null, 401);
    }

    private List<UserActivityRecord> independent() {
        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, atLeastOnce()).recordIndependent(events.capture());
        return events.getAllValues();
    }
}
