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
    private final ru.hgd.sdlc.application.shared.conflict.ConcurrentInsertConflictClassifier conflictClassifier;
    public UserRepositoryImpl(UserJpaRepository repository,
            ru.hgd.sdlc.application.shared.conflict.ConcurrentInsertConflictClassifier conflictClassifier) {
        this.repository = repository;
        this.conflictClassifier = conflictClassifier;
    }
    @Override
    public Optional<User> findByUsername(String username) {
        return repository.findByUsername(username);
    }
    @Override
    public Optional<User> findById(UUID id) {
        return repository.findById(id);
    }
    @Override
    public List<User> findAllById(Collection<UUID> ids) {
        return repository.findAllById(ids);
    }
    @Override
    public List<User> findAllByOrderByCreatedAtAsc() {
        return repository.findAllByOrderByCreatedAtAsc();
    }
    @Override
    public List<User> findByTeamIdAndEnabledTrueOrderByCreatedAtAsc(UUID teamId) {
        return repository.findByTeamIdAndEnabledTrueOrderByCreatedAtAsc(teamId);
    }
    @Override
    public boolean existsAny() {
        return repository.existsAny();
    }
    @Override
    public User save(User user) {
        try {
            return repository.saveAndFlush(user);
        } catch (org.springframework.dao.DataIntegrityViolationException ex) {
            // P01: конкурентный create того же username — известный conflict 409;
            // неизвестные integrity-сбои не маскируются.
            ru.hgd.sdlc.domain.shared.ConflictException conflict =
                    conflictClassifier.asConflictIfConcurrentlyCreated(
                            () -> repository.findByUsername(user.getUsername())
                                    .filter(found -> !found.getId().equals(user.getId())),
                            "Username '" + user.getUsername() + "' is already taken");
            if (conflict != null) {
                throw conflict;
            }
            throw ex;
        }
    }
    @Override
    public List<User> saveAll(List<User> users) {
        return repository.saveAll(users);
    }
    @Override
    public void delete(User user) {
        repository.delete(user);
    }
}
