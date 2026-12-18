package ru.hgd.sdlc.application.auth;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import ru.hgd.sdlc.application.auth.port.out.AuthSessionRepository;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.auth.AuthSession;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.useractivity.JournalUnavailableException;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AuthServiceSessionExpiryTest {
    private final AuthSessionRepository sessions = mock(AuthSessionRepository.class);
    private final UserActivityRecorder recorder = mock(UserActivityRecorder.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final AuthService service = new AuthService(mock(UserRepository.class), sessions,
            mock(PasswordEncoder.class), new AuthProperties(), recorder, transactions);

    @Test
    void sweepJournalsEveryExpiredSessionItClaimsAndOnlyThose() {
        AuthSession first = expired("alice", null);
        AuthSession alreadyReported = expired("bob", Instant.now());
        AuthSession claimedElsewhere = expired("carol", null);
        when(sessions.findExpiredUnreported(any(), anyInt()))
                .thenReturn(List.of(first, alreadyReported, claimedElsewhere));
        when(sessions.markExpiredReported(eq(first.getId()), any())).thenReturn(true);
        // другой узел или запрос записал истечение первым
        when(sessions.markExpiredReported(eq(claimedElsewhere.getId()), any())).thenReturn(false);

        assertThat(service.reportExpiredSessions()).isEqualTo(3);

        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(1)).record(events.capture());
        assertThat(events.getValue().getType()).isEqualTo(UserActivityType.SESSION_EXPIRED);
        assertThat(events.getValue().getUserId()).isEqualTo("alice");
        assertThat(events.getValue().getEntityId()).isEqualTo(first.getId().toString());
        assertThat(events.getValue().getDetails()).containsEntry("reported_by", "sweep");
        verify(sessions).findExpiredUnreported(any(), eq(AuthService.EXPIRED_SESSION_SWEEP_BATCH));
        verify(sessions, never()).markExpiredReported(eq(alreadyReported.getId()), any());
    }

    @Test
    void requestWithAnExpiredTokenClaimsTheSessionInItsOwnTransactionAndJournalsIt() {
        AuthSession session = expired("alice", null);
        when(sessions.findByTokenWithUser("token")).thenReturn(Optional.of(session));
        when(sessions.markExpiredReported(eq(session.getId()), any())).thenReturn(true);

        assertThat(service.authenticateSession("token")).isNull();

        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder).record(events.capture());
        assertThat(events.getValue().getDetails()).containsEntry("reported_by", "request");
        // запрос читает базу только для чтения: отметка не может поехать в его транзакции
        ArgumentCaptor<TransactionDefinition> definitions = ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(transactions).getTransaction(definitions.capture());
        assertThat(definitions.getValue().getPropagationBehavior())
                .isEqualTo(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        // отметка и событие — в одной транзакции: сессия не остаётся отмеченной без события
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(sessions, recorder, transactions);
        order.verify(sessions).markExpiredReported(eq(session.getId()), any());
        order.verify(recorder).record(any());
        order.verify(transactions).commit(any());
    }

    // событие не принято: отметка откатывается вместе с ним, запрос об этом не узнаёт
    @Test
    void rejectedExpiryEventRollsTheMarkBackAndTheRequestStillSeesTheSessionExpired() {
        AuthSession session = expired("alice", null);
        when(sessions.findByTokenWithUser("token")).thenReturn(Optional.of(session));
        when(sessions.markExpiredReported(eq(session.getId()), any())).thenReturn(true);
        org.mockito.Mockito.doThrow(new JournalUnavailableException()).when(recorder).record(any());

        assertThat(service.authenticateSession("token")).isNull();

        verify(transactions).rollback(any());
        verify(transactions, never()).commit(any());
    }

    // проверка не обрабатывает остаток партии против отказавшего хранилища: его запишет следующий проход
    @Test
    void sweepStopsAtTheFirstSessionTheJournalRefusesToRecord() {
        AuthSession first = expired("alice", null);
        AuthSession second = expired("bob", null);
        when(sessions.findExpiredUnreported(any(), anyInt())).thenReturn(List.of(first, second));
        when(sessions.markExpiredReported(any(), any())).thenReturn(true);
        org.mockito.Mockito.doThrow(new JournalUnavailableException()).when(recorder).record(any());

        assertThat(service.reportExpiredSessions()).isZero();

        verify(sessions, times(1)).markExpiredReported(any(), any());
        verify(sessions, never()).markExpiredReported(eq(second.getId()), any());
    }

    @Test
    void expiredTokenOfAnAlreadyReportedSessionCostsNeitherATransactionNorAnEvent() {
        when(sessions.findByTokenWithUser("token")).thenReturn(Optional.of(expired("alice", Instant.now())));

        assertThat(service.authenticateSession("token")).isNull();

        verifyNoInteractions(recorder, transactions);
    }

    @Test
    void requestWithAnExpiredTokenClaimedByAnotherNodeIsNotJournaled() {
        AuthSession session = expired("alice", null);
        when(sessions.findByTokenWithUser("token")).thenReturn(Optional.of(session));
        when(sessions.markExpiredReported(eq(session.getId()), any())).thenReturn(false);

        assertThat(service.authenticateSession("token")).isNull();

        verifyNoInteractions(recorder);
    }

    private static AuthSession expired(String username, Instant reportedAt) {
        return AuthSession.builder().id(UUID.randomUUID()).token(UUID.randomUUID().toString())
                .user(User.builder().username(username).displayName(username).build())
                .createdAt(Instant.now().minusSeconds(3600)).expiresAt(Instant.now().minusSeconds(60))
                .expiredReportedAt(reportedAt).build();
    }
}
