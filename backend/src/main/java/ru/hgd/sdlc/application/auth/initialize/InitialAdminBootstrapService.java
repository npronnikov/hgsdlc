package ru.hgd.sdlc.application.auth.initialize;

import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.auth.UserAccountPolicy;
import ru.hgd.sdlc.application.auth.port.out.AuthBootstrapStateRepository;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

@Service
@Slf4j
public class InitialAdminBootstrapService {
    private final AuthBootstrapStateRepository stateRepository;
    private final UserRepository userRepository;
    private final UserAccountPolicy userAccountPolicy;
    private final PasswordEncoder passwordEncoder;

    public InitialAdminBootstrapService(
            AuthBootstrapStateRepository stateRepository,
            UserRepository userRepository,
            UserAccountPolicy userAccountPolicy,
            PasswordEncoder passwordEncoder
    ) {
        this.stateRepository = stateRepository;
        this.userRepository = userRepository;
        this.userAccountPolicy = userAccountPolicy;
        this.passwordEncoder = passwordEncoder;
    }

    @Transactional
    public void bootstrap(String rawUsername, Supplier<String> passwordSupplier) {
        var state = stateRepository.lockSingleton()
                .orElseThrow(() -> new IllegalStateException("Auth bootstrap state is missing"));
        if (state.isComplete()) {
            log.info("Auth bootstrap already completed: status={}", state.getStatus());
            return;
        }

        Instant now = Instant.now();
        if (userRepository.existsAny()) {
            state.markAdoptedExisting(now);
            stateRepository.save(state);
            log.info("Auth bootstrap adopted an existing installation");
            return;
        }

        String username = userAccountPolicy.normalizeUsername(rawUsername);
        String password = passwordSupplier.get();
        userAccountPolicy.validatePassword(password);
        User admin = User.builder()
                .id(UUID.randomUUID())
                .username(username)
                .displayName(username)
                .globalRole(GlobalRole.ADMIN)
                .teamRole(null)
                .teamId(null)
                .role(Role.ADMIN)
                .roles(Set.of(Role.ADMIN))
                .passwordHash(passwordEncoder.encode(password))
                .enabled(true)
                .createdAt(now)
                .build();
        userRepository.save(admin);
        state.markCreated(admin.getId(), now);
        stateRepository.save(state);
        log.info("Created initial administrator: username={}", username);
    }
}
