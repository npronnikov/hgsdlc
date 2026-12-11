package ru.hgd.sdlc.application.auth;

import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import ru.hgd.sdlc.application.auth.command.LoginCommand;
import ru.hgd.sdlc.application.auth.exception.AuthException;
import ru.hgd.sdlc.application.auth.port.out.AuthSessionRepository;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LoginFailureJournalTest {

    /** true, пока открыта транзакция входа: её соединение занято и не возвращено в пул. */
    private final AtomicBoolean transactionOpen = new AtomicBoolean();
    private final AtomicBoolean journaledInsideTransaction = new AtomicBoolean();
    private final UserRepository users = mock(UserRepository.class);

    @Test
    void failedLoginIsJournaledOnlyAfterTheLoginTransactionHasEnded() {
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenAnswer(call -> {
            transactionOpen.set(true);
            return mock(TransactionStatus.class);
        });
        doAnswer(call -> endTransaction()).when(transactions).commit(any());
        doAnswer(call -> endTransaction()).when(transactions).rollback(any());
        UserActivityRecorder recorder = mock(UserActivityRecorder.class);
        doAnswer(call -> {
            journaledInsideTransaction.set(transactionOpen.get());
            return null;
        }).when(recorder).recordIndependent(any());
        AuthService service = new AuthService(users, mock(AuthSessionRepository.class), mock(PasswordEncoder.class),
                new AuthProperties(), recorder, transactions);
        when(users.findByUsername("nobody")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.login(new LoginCommand("nobody", "wrong")))
                .isInstanceOf(AuthException.class).hasMessage("Invalid credentials");

        assertThat(journaledInsideTransaction).isFalse();
        assertThat(transactionOpen).isFalse();
    }

    private Void endTransaction() {
        transactionOpen.set(false);
        return null;
    }
}
