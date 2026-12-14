package ru.hgd.sdlc.application.auth.port.out;

import ru.hgd.sdlc.domain.auth.User;

import java.util.List;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

public interface UserRepository {
    Optional<User> findByUsername(String username);

    /** Пользователь по линку внешней identity (issuer + subject из JWT). */
    Optional<User> findByIdentityLink(String issuer, String subject);

    Optional<User> findById(UUID id);

    List<User> findAllById(Collection<UUID> ids);

    List<User> findAllByOrderByCreatedAtAsc();

    List<User> findByTeamIdAndEnabledTrueOrderByCreatedAtAsc(UUID teamId);

    boolean existsAny();

    User save(User user);

    List<User> saveAll(List<User> users);

    void delete(User user);
}
