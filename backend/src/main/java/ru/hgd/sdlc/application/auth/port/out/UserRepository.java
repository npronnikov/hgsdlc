package ru.hgd.sdlc.application.auth.port.out;

import ru.hgd.sdlc.domain.auth.User;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserRepository {
    Optional<User> findByUsername(String username);

    Optional<User> findById(UUID id);

    List<User> findAllByOrderByCreatedAtAsc();

    boolean existsAny();

    User save(User user);

    List<User> saveAll(List<User> users);

    void delete(User user);
}
