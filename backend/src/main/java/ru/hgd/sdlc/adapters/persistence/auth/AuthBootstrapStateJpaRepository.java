package ru.hgd.sdlc.adapters.persistence.auth;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import ru.hgd.sdlc.domain.auth.AuthBootstrapState;

import java.util.Optional;

public interface AuthBootstrapStateJpaRepository extends JpaRepository<AuthBootstrapState, Short> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select state from AuthBootstrapState state where state.id = 1")
    Optional<AuthBootstrapState> findSingletonForUpdate();
}
