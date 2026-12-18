package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.application.execution.port.in.GateConversationLinkCleanup;
import ru.hgd.sdlc.domain.execution.GateConversationLink;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface GateConversationLinkJpaRepository extends JpaRepository<GateConversationLink, UUID>, GateConversationLinkCleanup {
    Optional<GateConversationLink> findByGateId(UUID gateId);

    List<GateConversationLink> findByGateIdIn(Collection<UUID> gateIds);

    @Override
    void deleteByConversationId(UUID conversationId);
}
