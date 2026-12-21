package ru.hgd.sdlc.application.auth;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyAuthentication;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyQueryUseCase;
import ru.hgd.sdlc.application.auth.port.in.AuthQueryUseCase;
import ru.hgd.sdlc.application.auth.port.out.ApiKeyRepository;
import ru.hgd.sdlc.application.auth.port.out.AuthSessionRepository;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;
import ru.hgd.sdlc.domain.auth.User;

import java.util.List;
import java.util.Optional;

/** Worker authentication reads identity state without provisioning identities, issuing sessions or updating usage telemetry. */
public class WorkerIdentityQueries implements AuthQueryUseCase, ApiKeyQueryUseCase {
    private final AuthSessionRepository sessionRepository;
    private final ApiKeyRepository apiKeyRepository;
    private final PasswordEncoder passwordEncoder;

    public WorkerIdentityQueries(AuthSessionRepository sessionRepository, ApiKeyRepository apiKeyRepository,
                                 PasswordEncoder passwordEncoder) {
        this.sessionRepository = sessionRepository;
        this.apiKeyRepository = apiKeyRepository;
        this.passwordEncoder = passwordEncoder;
    }

    @Override
    @Transactional(readOnly = true)
    public User authenticate(String token) {
        return IdentityAuthentication.authenticateSession(sessionRepository, token);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ApiKeyEntity> listApiKeys() {
        return apiKeyRepository.findAll();
    }

    @Override
    public Optional<ApiKeyEntity> authenticateApiKey(String rawToken) {
        return IdentityAuthentication.accepted(checkApiKey(rawToken));
    }

    @Override
    public ApiKeyAuthentication checkApiKey(String rawToken) {
        return IdentityAuthentication.checkApiKey(apiKeyRepository, passwordEncoder, rawToken);
    }

}
