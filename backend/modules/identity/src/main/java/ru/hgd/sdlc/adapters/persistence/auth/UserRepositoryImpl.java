package ru.hgd.sdlc.adapters.persistence.auth;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.domain.auth.User;

import java.util.List;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;
@Transactional
public class UserRepositoryImpl implements UserRepository {
    private final UserJpaRepository repository;
    public UserRepositoryImpl(UserJpaRepository repository) {
        this.repository = repository;
    }
    @Override
    public Optional<User> findByUsername(String username) {
        return repository.findByUsername(username).map(UserPersistenceEntity::toDomain);
    }
    @Override
    public Optional<User> findByIdentityLink(String issuer, String subject) {
        return repository.findByIdentityLink(issuer, subject).map(UserPersistenceEntity::toDomain);
    }
    @Override
    public Optional<User> findById(UUID id) {
        return repository.findById(id).map(UserPersistenceEntity::toDomain);
    }
    @Override
    public List<User> findAllById(Collection<UUID> ids) {
        return repository.findAllById(ids).stream().map(UserPersistenceEntity::toDomain).toList();
    }
    @Override
    public List<User> findAllByOrderByCreatedAtAsc() {
        return repository.findAllByOrderByCreatedAtAsc().stream().map(UserPersistenceEntity::toDomain).toList();
    }
    @Override
    public List<User> findByTeamIdAndEnabledTrueOrderByCreatedAtAsc(UUID teamId) {
        return repository.findByTeamIdAndEnabledTrueOrderByCreatedAtAsc(teamId).stream().map(UserPersistenceEntity::toDomain).toList();
    }
    @Override
    public boolean existsAny() {
        return repository.existsAny();
    }
    @Override
    public User save(User user) {
        return repository.save(UserPersistenceEntity.fromDomain(user)).toDomain();
    }
    @Override
    public List<User> saveAll(List<User> users) {
        return repository.saveAll(users.stream().map(UserPersistenceEntity::fromDomain).toList())
                .stream().map(UserPersistenceEntity::toDomain).toList();
    }
    @Override
    public void delete(User user) {
        repository.deleteById(user.getId());
    }
}
