package ru.hgd.sdlc.domain.assistant;

import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AssistantProposalEntity {

    private UUID id;

    private UUID conversationId;

    // FEAT-1: owner snapshot at emit time; decide/list are scoped to it (foreign reads as 404/empty).
    private UUID ownerUserId;

    private ProposalKind type;

    private String title;

    private String description;

    private String payloadJson;

    private ProposalStatus status;

    private Instant createdAt;

    private Instant decidedAt;
}
