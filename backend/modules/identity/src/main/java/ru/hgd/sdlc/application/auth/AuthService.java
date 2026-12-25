package ru.hgd.sdlc.application.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Conditional;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.auth.command.LoginCommand;
import ru.hgd.sdlc.application.auth.command.LogoutCommand;
import ru.hgd.sdlc.application.auth.event.LoginRejected;
import ru.hgd.sdlc.application.auth.exception.AuthException;
import ru.hgd.sdlc.application.auth.port.in.AuthCommandUseCase;
import ru.hgd.sdlc.application.auth.port.in.AuthQueryUseCase;
import ru.hgd.sdlc.application.auth.port.in.AuthSessionCleanup;
import ru.hgd.sdlc.application.auth.port.out.AuthSessionRepository;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.auth.result.LoginResult;
import ru.hgd.sdlc.domain.auth.SystemActorIdentity;
import ru.hgd.sdlc.domain.auth.AuthSession;
import ru.hgd.sdlc.domain.auth.User;

import java.time.Instant;
import java.util.UUID;

@Conditional(IdentityCommandRoleCondition.class)
@Service("authService")
public class AuthService implements AuthCommandUseCase, AuthQueryUseCase, AuthSessionCleanup {
    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    private final UserRepository userRepository;
    private final AuthSessionRepository sessionRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthProperties properties;
    private final ApplicationEventPublisher events;

    public AuthService(
            UserRepository userRepository,
            AuthSessionRepository sessionRepository,
            PasswordEncoder passwordEncoder,
            AuthProperties properties,
            ApplicationEventPublisher events
    ) {
        this.userRepository = userRepository;
        this.sessionRepository = sessionRepository;
        this.passwordEncoder = passwordEncoder;
        this.properties = properties;
        this.events = events;
    }

    @Transactional
    public LoginResult login(LoginCommand command) {
        String username = command.username();
        String password = command.password();
        // benchmark-system — суррогатный актор диспетчера бенчмарка; реальная сессия под ним
        // неотличима в аудите от авто-аппрува — имя зарезервировано и логину недоступно
        if (SystemActorIdentity.reservedUsername(username == null ? "" : username.trim())) {
            log.warn("Login denied: reserved system username={}", LoginLogForm.safe(username, password, null));
            throw rejected("reserved_username", null, username,
                    "Username 'benchmark-system' is reserved for the benchmark dispatcher");
        }
        User user = userRepository.findByUsername(username).orElse(null);
        if (user == null) {
            log.warn("Login failed: user not found for username={}", LoginLogForm.safe(username, password, null));
            throw rejected("user_not_found", null, username, "Invalid credentials");
        }

        if (!user.isEnabled()) {
            log.warn("Login failed: user disabled for username={}", LoginLogForm.safe(username, password, user.getUsername()));
            throw rejected("account_disabled", user.getUsername(), username, "User is disabled");
        }

        // JIT-пользователи OIDC без password_hash: пароль не совпадёт никогда
        if (user.getPasswordHash() == null) {
            log.warn("Login failed: passwordless account for username={}", LoginLogForm.safe(username, password, user.getUsername()));
            throw rejected("password_not_set", user.getUsername(), username, "Invalid credentials");
        }

        if (!passwordEncoder.matches(password, user.getPasswordHash())) {
            log.warn("Login failed: password mismatch for username={}", LoginLogForm.safe(username, password, user.getUsername()));
            throw rejected("wrong_password", user.getUsername(), username, "Invalid credentials");
        }

        String rawToken = UUID.randomUUID().toString();
        Instant now = Instant.now();
        AuthSession session = AuthSession.builder()
                .id(UUID.randomUUID())
                .user(user)
                .createdAt(now)
                .expiresAt(now.plusSeconds(properties.getSessionTtlSeconds()))
                .build();

        return new LoginResult(sessionRepository.save(session, rawToken), rawToken);
    }

    @Transactional(readOnly = true)
    public User authenticate(String token) {
        return IdentityAuthentication.authenticateSession(sessionRepository, token);
    }

    @Override
    @Transactional(readOnly = true)
    public AuthenticatedSession authenticateSession(String token) {
        AuthSession session = IdentityAuthentication.session(sessionRepository, token);
        return session == null ? null : new AuthenticatedSession(session.getUser(), session.getId());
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
        sessionRepository.findByToken(token).ifPresent(sessionRepository::delete);
    }

    /** Отказ входа публикуется фактом с кодом причины; клиенту виден только общий текст отказа. */
    private AuthException rejected(String reason, String accountLogin, String typedLogin, String message) {
        events.publishEvent(new LoginRejected(typedLogin, accountLogin, reason));
        return new AuthException(message);
    }
}
