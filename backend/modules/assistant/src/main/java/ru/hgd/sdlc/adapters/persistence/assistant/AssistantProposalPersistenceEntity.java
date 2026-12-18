package ru.hgd.sdlc.adapters.persistence.assistant;

import ru.hgd.sdlc.domain.assistant.AssistantProposalEntity;
import ru.hgd.sdlc.domain.assistant.ProposalKind;
import ru.hgd.sdlc.domain.assistant.ProposalStatus;
import ru.hgd.sdlc.domain.assistant.ProposalKindConverter;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity(name = "AssistantProposalEntity")
@Table(name = "assistant_proposals")
public class AssistantProposalPersistenceEntity {

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "conversation_id", nullable = false, updatable = false)
    private UUID conversationId;

    // FEAT-1: owner snapshot at emit time; decide/list are scoped to it (foreign reads as 404/empty).
    @Column(name = "owner_user_id", nullable = false, updatable = false)
    private UUID ownerUserId;

    @Convert(converter = ProposalKindConverter.class)
    @Column(nullable = false, length = 64)
    private ProposalKind type;

    @Column(nullable = false, length = 200)
    private String title;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(name = "payload_json", nullable = false, columnDefinition = "TEXT")
    private String payloadJson;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private ProposalStatus status;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "decided_at")
    private Instant decidedAt;

    static AssistantProposalPersistenceEntity fromDomain(AssistantProposalEntity value) {
        return AssistantProposalPersistenceEntity.builder()
                .id(value.getId()).conversationId(value.getConversationId()).ownerUserId(value.getOwnerUserId()).type(value.getType())
                .title(value.getTitle()).description(value.getDescription()).payloadJson(value.getPayloadJson()).status(value.getStatus())
                .createdAt(value.getCreatedAt()).decidedAt(value.getDecidedAt()).build();
    }

    public AssistantProposalEntity toDomain() {
        return AssistantProposalEntity.builder()
                .id(id).conversationId(conversationId).ownerUserId(ownerUserId).type(type)
                .title(title).description(description).payloadJson(payloadJson).status(status)
                .createdAt(createdAt).decidedAt(decidedAt).build();
    }
}
