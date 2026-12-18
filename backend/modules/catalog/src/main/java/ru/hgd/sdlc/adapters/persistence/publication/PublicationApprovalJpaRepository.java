package ru.hgd.sdlc.adapters.persistence.publication;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface PublicationApprovalJpaRepository extends JpaRepository<PublicationApprovalPersistenceEntity, UUID> {
    List<PublicationApprovalPersistenceEntity> findByRequestIdOrderByCreatedAtDesc(UUID requestId);
}
