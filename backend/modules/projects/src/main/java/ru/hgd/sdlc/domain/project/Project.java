package ru.hgd.sdlc.domain.project;

import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Project {
    public static final UUID DEFAULT_TEAM_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private UUID id;

    private String name;

    private String description;

    private String rulesBootstrapMarkdown;

    private UUID teamId;

    private UUID scmProviderId;

    private ProjectStatus status;

    @Builder.Default
    private GateCommitIdentityMode gateCommitIdentityMode = GateCommitIdentityMode.TECHNICAL;

    private UUID lastRunId;

    @Builder.Default
    private boolean outboundWebhooksEnabled = false;


    private Instant createdAt;

    private Instant updatedAt;

    private long resourceVersion;

}
