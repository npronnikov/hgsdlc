package ru.hgd.sdlc.domain.publication;

import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PublicationApproval {
    private UUID id;

    private UUID requestId;

    private String approver;

    private PublicationDecision decision;

    private String comment;

    private Instant createdAt;
}
