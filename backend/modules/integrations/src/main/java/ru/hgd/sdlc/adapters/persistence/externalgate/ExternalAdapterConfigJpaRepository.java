package ru.hgd.sdlc.adapters.persistence.externalgate;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterStatus;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExternalAdapterConfigJpaRepository extends JpaRepository<ExternalAdapterPersistenceEntity, String> {
    List<ExternalAdapterPersistenceEntity> findAllByOrderByDisplayNameAsc();

    List<ExternalAdapterPersistenceEntity> findByProviderTypeOrderByDisplayNameAsc(String providerType);

    List<ExternalAdapterPersistenceEntity> findByStatusAndProviderType(ExternalAdapterStatus status, String providerType);

    List<ExternalAdapterPersistenceEntity> findByProjectIdOrderByDisplayNameAsc(UUID projectId);

    List<ExternalAdapterPersistenceEntity> findByProjectIdAndStatusAndProviderType(UUID projectId, ExternalAdapterStatus status, String providerType);

    Optional<ExternalAdapterPersistenceEntity> findByProviderTypeAndDisplayName(String providerType, String displayName);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from ExternalAdapterConfigEntity a where a.id = :id")
    Optional<ExternalAdapterPersistenceEntity> lockById(@Param("id") String id);
}
