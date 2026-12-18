package ru.hgd.sdlc.application.auth.port.out;

import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.application.auth.port.in.UserIdentityQueries;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserRepository extends UserIdentityQueries {

    /** Пользователь по линку внешней identity (issuer + subject из JWT). */
    Optional<User> findByIdentityLink(String issuer, String subject);

    boolean existsAny();

    User save(User user);

    List<User> saveAll(List<User> users);

    void delete(User user);
}
