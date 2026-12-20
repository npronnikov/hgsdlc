package ru.hgd.sdlc.application.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Conditional;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.auth.command.LoginCommand;
import ru.hgd.sdlc.application.auth.command.LogoutCommand;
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

    public AuthService(
            UserRepository userRepository,
            AuthSessionRepository sessionRepository,
            PasswordEncoder passwordEncoder,
            AuthProperties properties
    ) {
        this.userRepository = userRepository;
        this.sessionRepository = sessionRepository;
        this.passwordEncoder = passwordEncoder;
        this.properties = properties;
    }

    @Transactional
    public LoginResult login(LoginCommand command) {
        String username = command.username();
        String password = command.password();
        // benchmark-system — суррогатный актор диспетчера бенчмарка; реальная сессия под ним
        // неотличима в аудите от авто-аппрува — имя зарезервировано и логину недоступно
        if (SystemActorIdentity.reservedUsername(username == null ? "" : username.trim())) {
            log.warn("Login denied: reserved system username={}", username);
            throw new AuthException("Username 'benchmark-system' is reserved for the benchmark dispatcher");
        }
        User user = userRepository.findByUsername(username).orElse(null);
        if (user == null) {
            log.warn("Login failed: user not found for username={}", username);
            throw new AuthException("Invalid credentials");
        }

        if (!user.isEnabled()) {
            log.warn("Login failed: user disabled for username={}", username);
            throw new AuthException("User is disabled");
        }

        // JIT-пользователи OIDC без password_hash: пароль не совпадёт никогда
        if (user.getPasswordHash() == null) {
            log.warn("Login failed: passwordless account for username={}", username);
            throw new AuthException("Invalid credentials");
        }

        if (!passwordEncoder.matches(password, user.getPasswordHash())) {
            log.warn("Login failed: password mismatch for username={}", username);
            throw new AuthException("Invalid credentials");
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
}
