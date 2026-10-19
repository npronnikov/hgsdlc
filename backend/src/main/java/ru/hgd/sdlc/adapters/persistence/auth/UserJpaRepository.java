package ru.hgd.sdlc.adapters.persistence.auth;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import ru.hgd.sdlc.domain.auth.User;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserJpaRepository extends JpaRepository<User, UUID> {
    Optional<User> findByUsername(String username);
    List<User> findAllByOrderByCreatedAtAsc();
    List<User> findByTeamIdAndEnabledTrueOrderByCreatedAtAsc(UUID teamId);
    boolean existsByUsernameAndIdNot(String username, UUID id);

    @Query(value = "select exists(select 1 from users)", nativeQuery = true)
    boolean existsAny();
}
