package ru.hgd.sdlc.adapters.persistence.externalgate;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterStatus;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExternalAdapterConfigJpaRepository extends JpaRepository<ExternalAdapterConfigEntity, String> {
    List<ExternalAdapterConfigEntity> findAllByOrderByDisplayNameAsc();

    List<ExternalAdapterConfigEntity> findByProviderTypeOrderByDisplayNameAsc(String providerType);

    List<ExternalAdapterConfigEntity> findByStatusAndProviderType(ExternalAdapterStatus status, String providerType);

    List<ExternalAdapterConfigEntity> findByProjectIdOrderByDisplayNameAsc(UUID projectId);

    List<ExternalAdapterConfigEntity> findByProjectIdAndStatusAndProviderType(UUID projectId, ExternalAdapterStatus status, String providerType);

    Optional<ExternalAdapterConfigEntity> findByProviderTypeAndDisplayName(String providerType, String displayName);

    List<ExternalAdapterConfigEntity> findByDeletedAtIsNotNullAndSecretDeletedAtIsNull();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from ExternalAdapterConfigEntity a where a.id = :id")
    Optional<ExternalAdapterConfigEntity> lockById(@Param("id") String id);
}
