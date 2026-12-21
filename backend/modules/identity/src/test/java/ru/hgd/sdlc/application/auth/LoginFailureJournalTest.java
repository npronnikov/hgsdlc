package ru.hgd.sdlc.application.auth;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.mockito.ArgumentCaptor;
import ru.hgd.sdlc.application.auth.command.LoginCommand;
import ru.hgd.sdlc.application.auth.exception.AuthException;
import ru.hgd.sdlc.application.auth.port.out.AuthSessionRepository;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.AttemptedLogin;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.auth.User;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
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

    @Test
    void typedLoginThatNamesNoAccountIsNotPassedToTheJournalInFull() {
        UserActivityRecorder recorder = mock(UserActivityRecorder.class);
        AuthService service = new AuthService(users, mock(AuthSessionRepository.class), mock(PasswordEncoder.class),
                new AuthProperties(), recorder, mock(PlatformTransactionManager.class));
        when(users.findByUsername("bob")).thenReturn(Optional.of(
                User.builder().username("bob").passwordHash("hash").enabled(true).build()));
        String secret = "Hunter2!SuperSecret-CANARY";

        assertThatThrownBy(() -> service.login(new LoginCommand(secret, "x"))).hasMessage("Invalid credentials");
        assertThatThrownBy(() -> service.login(new LoginCommand(secret, secret))).hasMessage("Invalid credentials");
        assertThatThrownBy(() -> service.login(new LoginCommand("bob", secret))).hasMessage("Invalid credentials");

        ArgumentCaptor<UserActivityRecord> records = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(3)).recordIndependent(records.capture());
        // логин без учётной записи — первая буква и длина; совпавший с паролем — отметка; счёт — как есть
        assertThat(records.getAllValues()).extracting(UserActivityRecord::getUserId)
                .containsExactly("H•••• (26)", AttemptedLogin.PASSWORD_MARKER, "bob");
        assertThat(records.getAllValues()).allSatisfy(record -> {
            assertThat(record.getUserId()).doesNotContain("SuperSecret").doesNotContain("CANARY");
            assertThat(record.getDetails()).containsEntry("attempted_username", record.getUserId());
        });
    }

    @Test
    void typedLoginThatNamesNoAccountIsNotPrintedToTheApplicationLog() {
        Logger logger = (Logger) LoggerFactory.getLogger(AuthService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            AuthService service = new AuthService(users, mock(AuthSessionRepository.class), mock(PasswordEncoder.class),
                    new AuthProperties(), mock(UserActivityRecorder.class), mock(PlatformTransactionManager.class));
            String secret = "Hunter2!SuperSecret-CANARY";

            assertThatThrownBy(() -> service.login(new LoginCommand(secret, "x"))).hasMessage("Invalid credentials");

            List<String> messages = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertThat(messages).anySatisfy(message -> assertThat(message)
                    .contains("Login failed").contains("username=H•••• (26)"));
            assertThat(messages).allSatisfy(message -> assertThat(message)
                    .doesNotContain("SuperSecret").doesNotContain("Hunter").doesNotContain("CANARY"));
        } finally {
            logger.detachAppender(appender);
        }
    }

    private Void endTransaction() {
        transactionOpen.set(false);
        return null;
    }
}
