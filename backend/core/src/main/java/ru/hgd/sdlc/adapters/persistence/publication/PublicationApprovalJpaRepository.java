package ru.hgd.sdlc.adapters.persistence.publication;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.publication.PublicationApproval;

import java.util.List;
import java.util.UUID;

public interface PublicationApprovalJpaRepository extends JpaRepository<PublicationApproval, UUID> {
    List<PublicationApproval> findByRequestIdOrderByCreatedAtDesc(UUID requestId);
}
