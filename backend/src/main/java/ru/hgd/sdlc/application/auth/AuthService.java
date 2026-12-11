package ru.hgd.sdlc.application.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.auth.command.LoginCommand;
import ru.hgd.sdlc.application.auth.command.LogoutCommand;
import ru.hgd.sdlc.application.auth.exception.LoginFailedException;
import ru.hgd.sdlc.application.auth.port.in.AuthCommandUseCase;
import ru.hgd.sdlc.application.auth.port.in.AuthQueryUseCase;
import ru.hgd.sdlc.application.auth.port.out.AuthSessionRepository;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.auth.result.LoginResult;
import ru.hgd.sdlc.application.benchmark.BenchGatePolicyService;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.auth.AuthSession;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.JournalUnavailableException;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Service
public class AuthService implements AuthCommandUseCase, AuthQueryUseCase {
    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    /** Сколько секунд один и тот же истёкший токен считается уже записанным в журнал. */
    static final Duration SESSION_EXPIRED_REPORT_INTERVAL = Duration.ofMinutes(10);
    private static final int SESSION_EXPIRED_REPORT_LIMIT = 4096;

    private final UserRepository userRepository;
    private final AuthSessionRepository sessionRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthProperties properties;
    private final UserActivityRecorder activityRecorder;
    private final TransactionOperations transactions;
    private final Map<UUID, Instant> reportedExpiredSessions =
            Collections.synchronizedMap(new LinkedHashMap<>(128, 0.75f, false) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<UUID, Instant> eldest) {
                    return size() > SESSION_EXPIRED_REPORT_LIMIT;
                }
            });

    public AuthService(
            UserRepository userRepository,
            AuthSessionRepository sessionRepository,
            PasswordEncoder passwordEncoder,
            AuthProperties properties,
            UserActivityRecorder activityRecorder,
            PlatformTransactionManager transactionManager
    ) {
        this.userRepository = userRepository;
        this.sessionRepository = sessionRepository;
        this.passwordEncoder = passwordEncoder;
        this.properties = properties;
        this.activityRecorder = activityRecorder;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    @Override
    public LoginResult login(LoginCommand command) {
        try {
            return transactions.execute(status -> authenticatePassword(command));
        } catch (LoginFailedException failure) {
            // после конца транзакции входа: её соединение уже возвращено в пул
            recordFailedLogin(failure);
            throw failure;
        }
    }

    private LoginResult authenticatePassword(LoginCommand command) {
        String username = command.username();
        String password = command.password();
        // benchmark-system — суррогатный актор диспетчера бенчмарка; реальная сессия под ним
        // неотличима в аудите от авто-аппрува — имя зарезервировано и логину недоступно
        if (BenchGatePolicyService.SYSTEM_USERNAME
                .equalsIgnoreCase(username == null ? "" : username.trim())) {
            log.warn("Login denied: reserved system username={}", username);
            throw loginFailed(username, "reserved_username");
        }
        User user = userRepository.findByUsername(username).orElse(null);
        if (user == null) {
            log.warn("Login failed: user not found for username={}", username);
            throw loginFailed(username, "invalid_credentials");
        }

        if (!user.isEnabled()) {
            log.warn("Login failed: user disabled for username={}", username);
            throw loginFailed(username, "user_disabled");
        }

        // JIT-пользователи OIDC без password_hash: пароль не совпадёт никогда
        if (user.getPasswordHash() == null) {
            log.warn("Login failed: passwordless account for username={}", username);
            throw loginFailed(username, "invalid_credentials");
        }

        if (!passwordEncoder.matches(password, user.getPasswordHash())) {
            log.warn("Login failed: password mismatch for username={}", username);
            throw loginFailed(username, "invalid_credentials");
        }

        Instant now = Instant.now();
        AuthSession session = AuthSession.builder()
                .id(UUID.randomUUID())
                .user(user)
                .token(UUID.randomUUID().toString())
                .createdAt(now)
                .expiresAt(now.plusSeconds(properties.getSessionTtlSeconds()))
                .build();

        LoginResult result = new LoginResult(sessionRepository.save(session));
        // В той же транзакции, что и создание сессии: без записи в журнал входа нет
        try {
            activityRecorder.record(UserActivityRecord.builder()
                    .type(UserActivityType.LOGIN)
                    .action("auth.login")
                    .userId(user.getUsername())
                    .displayName(user.getDisplayName())
                    .entityType("auth_session")
                    .entityId(session.getId().toString())
                    .build());
        } catch (RuntimeException journalFailure) {
            log.error("Login rejected: the activity journal did not accept the login event user={}",
                    username, journalFailure);
            throw new JournalUnavailableException();
        }
        return result;
    }

    @Transactional(readOnly = true)
    public User authenticate(String token) {
        AuthenticatedSession session = authenticateSession(token);
        return session == null ? null : session.user();
    }

    @Override
    @Transactional(readOnly = true)
    public AuthenticatedSession authenticateSession(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        AuthSession session = sessionRepository.findByTokenWithUser(token).orElse(null);
        if (session == null) {
            return null;
        }
        if (session.getExpiresAt().isBefore(Instant.now())) {
            reportExpiredSession(session);
            return null;
        }
        return new AuthenticatedSession(session.getUser(), session.getId());
    }

    @Transactional
    public void logout(LogoutCommand command) {
        String token = command.token();
        if (token == null || token.isBlank()) {
            return;
        }
        sessionRepository.findByToken(token).ifPresent(session -> {
            sessionRepository.delete(session);
            activityRecorder.record(UserActivityRecord.builder()
                    .type(UserActivityType.LOGOUT)
                    .action("auth.logout")
                    .userId(session.getUser().getUsername())
                    .displayName(session.getUser().getDisplayName())
                    .entityType("auth_session")
                    .entityId(session.getId().toString())
                    .build());
        });
    }

    private static LoginFailedException loginFailed(String username, String reason) {
        String message = switch (reason) {
            case "reserved_username" -> "Username 'benchmark-system' is reserved for the benchmark dispatcher";
            case "user_disabled" -> "User is disabled";
            default -> "Invalid credentials";
        };
        return new LoginFailedException(message, username, reason);
    }

    /**
     * Неудачный вход пишется синхронно и независимо от транзакции входа. Вызванный внутри неё,
     * такой запрос ждёт второе соединение, пока первое держит транзакция входа: при числе
     * параллельных неудачных входов не меньше размера пула ждут все. Пароль в событии нет —
     * только имя учётной записи и причина.
     */
    private void recordFailedLogin(LoginFailedException failure) {
        String username = failure.username();
        activityRecorder.recordIndependent(UserActivityRecord.builder()
                .type(UserActivityType.LOGIN_FAILED)
                .action("auth.login")
                .userId(username)
                .result(ActivityResult.DENIED)
                .errorCode(failure.reason())
                .errorMessage(failure.getMessage())
                .details(Map.of("attempted_username", String.valueOf(username == null ? "" : username.strip())))
                .build());
    }

    /** Один клиент с истёкшим токеном может долбить API — событие пишется не чаще раза в интервал. */
    private void reportExpiredSession(AuthSession session) {
        Instant now = Instant.now();
        Instant lastReported = reportedExpiredSessions.get(session.getId());
        if (lastReported != null && lastReported.plus(SESSION_EXPIRED_REPORT_INTERVAL).isAfter(now)) {
            return;
        }
        reportedExpiredSessions.put(session.getId(), now);
        activityRecorder.recordIndependent(UserActivityRecord.builder()
                .type(UserActivityType.SESSION_EXPIRED)
                .action("auth.session.expired")
                .userId(session.getUser().getUsername())
                .displayName(session.getUser().getDisplayName())
                .result(ActivityResult.DENIED)
                .errorCode("session_expired")
                .entityType("auth_session")
                .entityId(session.getId().toString())
                .details(Map.of("expired_at", String.valueOf(session.getExpiresAt())))
                .build());
    }
}
