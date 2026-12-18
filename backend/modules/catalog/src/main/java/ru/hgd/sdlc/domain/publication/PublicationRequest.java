package ru.hgd.sdlc.domain.publication;

import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PublicationRequest {
    private UUID id;

    private PublicationEntityType entityType;

    private String entityId;

    private String version;

    private String canonicalName;

    private String author;

    private PublicationStatus status;

    private int approvalCount;

    private int requiredApprovals;

    private Instant createdAt;

    private Instant updatedAt;

    private String lastError;
}
