package ru.hgd.sdlc.adapters.persistence.auth;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.auth.port.out.IdentityLinkRepository;
import ru.hgd.sdlc.domain.auth.IdentityLinkEntity;

import java.util.Optional;
import java.util.UUID;

@Transactional
public class IdentityLinkRepositoryImpl implements IdentityLinkRepository {
    private final IdentityLinkJpaRepository repository;

    public IdentityLinkRepositoryImpl(IdentityLinkJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public Optional<IdentityLinkEntity> findByUserIdAndIssuer(UUID userId, String issuer) {
        return repository.findByUserIdAndIssuer(userId, issuer);
    }

    @Override
    public IdentityLinkEntity save(IdentityLinkEntity link) {
        return repository.save(link);
    }
}
