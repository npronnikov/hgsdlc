package ru.hgd.sdlc.application.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Conditional;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.auth.command.LoginCommand;
import ru.hgd.sdlc.application.auth.command.LogoutCommand;
import ru.hgd.sdlc.application.auth.exception.LoginFailedException;
import ru.hgd.sdlc.application.auth.port.in.AuthCommandUseCase;
import ru.hgd.sdlc.application.auth.port.in.AuthQueryUseCase;
import ru.hgd.sdlc.application.auth.port.in.AuthSessionCleanup;
import ru.hgd.sdlc.application.auth.port.out.AuthSessionRepository;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.auth.result.LoginResult;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.AttemptedLogin;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.auth.AuthSession;
import ru.hgd.sdlc.domain.auth.SystemActorIdentity;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import ru.hgd.sdlc.domain.useractivity.JournalUnavailableException;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Conditional(IdentityCommandRoleCondition.class)
@Service("authService")
public class AuthService implements AuthCommandUseCase, AuthQueryUseCase, AuthSessionCleanup {
    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    /** Сколько истёкших сессий одна проверка записывает в журнал: поток старых сессий не занимает нить надолго. */
    static final int EXPIRED_SESSION_SWEEP_BATCH = 500;

    private final UserRepository userRepository;
    private final AuthSessionRepository sessionRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthProperties properties;
    private final UserActivityRecorder activityRecorder;
    private final TransactionOperations transactions;
    /** Отметка истёкшей сессии — в своей транзакции: запрос с истёкшим токеном читает базу только для чтения. */
    private final TransactionOperations sessionReport;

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
        TransactionTemplate independent = new TransactionTemplate(transactionManager);
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.sessionReport = independent;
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
        boolean reserved = SystemActorIdentity.reservedUsername(username == null ? "" : username.trim());
        User user = reserved ? null : userRepository.findByUsername(username).orElse(null);
        // в поле логина по ошибке вводят пароль: журнал действий и журнал приложения получают введённый
        // текст целиком, только если он называет учётную запись
        String attempted = AttemptedLogin.journalForm(username, password, reserved || user != null);
        if (reserved) {
            log.warn("Login denied: reserved system username={}", attempted);
            throw loginFailed(attempted, "reserved_username");
        }
        if (user == null) {
            log.warn("Login failed: user not found for username={}", attempted);
            throw loginFailed(attempted, "invalid_credentials");
        }

        if (!user.isEnabled()) {
            log.warn("Login failed: user disabled for username={}", attempted);
            throw loginFailed(attempted, "user_disabled");
        }

        // JIT-пользователи OIDC без password_hash: пароль не совпадёт никогда
        if (user.getPasswordHash() == null) {
            log.warn("Login failed: passwordless account for username={}", attempted);
            throw loginFailed(attempted, "invalid_credentials");
        }

        if (!passwordEncoder.matches(password, user.getPasswordHash())) {
            log.warn("Login failed: password mismatch for username={}", attempted);
            throw loginFailed(attempted, "invalid_credentials");
        }

        String rawToken = UUID.randomUUID().toString();
        Instant now = Instant.now();
        AuthSession session = AuthSession.builder()
                .id(UUID.randomUUID())
                .user(user)
                .createdAt(now)
                .expiresAt(now.plusSeconds(properties.getSessionTtlSeconds()))
                .build();

        LoginResult result = new LoginResult(sessionRepository.save(session, rawToken), rawToken);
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
                    TextUtil.singleLine(username), journalFailure);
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
            reportExpiredSession(session, "request");
            return null;
        }
        return new AuthenticatedSession(session.getUser(), session.getId());
    }

    /**
     * Периодическая проверка системных задач: сессия с истёкшим сроком попадает в журнал, даже если с таким
     * токеном больше не пришли. Возвращает число обработанных сессий.
     */
    public int reportExpiredSessions() {
        List<AuthSession> expired = sessionRepository.findExpiredUnreported(Instant.now(), EXPIRED_SESSION_SWEEP_BATCH);
        int handled = 0;
        for (AuthSession session : expired) {
            // журнал не принимает запись: остаток партии не отмечается — его запишет следующий проход
            if (!reportExpiredSession(session, "sweep")) {
                break;
            }
            handled++;
        }
        return handled;
    }

    @Override
    @Transactional
    public int deleteExpired(Instant cutoff, int limit) {
        return sessionRepository.deleteExpired(cutoff, limit);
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

    /** @param attempted введённый логин в том виде, в каком его хранит журнал — {@link AttemptedLogin#journalForm} */
    private static LoginFailedException loginFailed(String attempted, String reason) {
        String message = switch (reason) {
            case "reserved_username" -> "Username 'benchmark-system' is reserved for the benchmark dispatcher";
            case "user_disabled" -> "User is disabled";
            default -> "Invalid credentials";
        };
        return new LoginFailedException(message, attempted, reason);
    }

    /**
     * Неудачный вход пишется синхронно и независимо от транзакции входа. Вызванный внутри неё,
     * такой запрос ждёт второе соединение, пока первое держит транзакция входа: при числе
     * параллельных неудачных входов не меньше размера пула ждут все. Пароль в событии нет —
     * только логин, который пытались предъявить (не целиком, если он не называет учётную
     * запись), и причина.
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

    /**
     * Одна сессия — одно событие. Отметка в строке сессии ставится атомарно: запрос с истёкшим токеном и
     * проверка на любом узле не записывают истечение дважды. Отметка и событие пишутся одной транзакцией,
     * когда хранилище её разделяет: сессия не остаётся отмеченной без события. Не принявшее событие
     * хранилище откатывает и отметку — истечение запишет следующий проход или запрос с тем же токеном.
     *
     * @return false — хранилище не приняло событие, отметка откатилась
     */
    private boolean reportExpiredSession(AuthSession session, String reportedBy) {
        if (session.getExpiredReportedAt() != null) {
            return true;
        }
        Instant now = Instant.now();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("expired_at", String.valueOf(session.getExpiresAt()));
        // время события — момент записи: у проверки оно позже истечения, и в журнале видно, кто его записал
        details.put("reported_by", reportedBy);
        UserActivityRecord expired = UserActivityRecord.builder()
                .type(UserActivityType.SESSION_EXPIRED)
                .action("auth.session.expired")
                .userId(session.getUser().getUsername())
                .displayName(session.getUser().getDisplayName())
                .result(ActivityResult.DENIED)
                .errorCode("session_expired")
                .errorMessage("Session expired")
                .entityType("auth_session")
                .entityId(session.getId().toString())
                .details(details)
                .build();
        try {
            sessionReport.executeWithoutResult(status -> {
                if (!sessionRepository.markExpiredReported(session.getId(), now)) {
                    return;
                }
                activityRecorder.record(expired);
            });
        } catch (JournalUnavailableException journalFailure) {
            log.warn("Session expiry left unreported, the activity journal did not accept the event: session={}",
                    session.getId());
            return false;
        }
        return true;
    }
}
