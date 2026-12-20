package ru.hgd.sdlc.domain.settings;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ScmProviderConfig {
    private UUID id;

    private String name;

    private String scmProvider;

    private String apiBaseUrl;

    private String username;

    private String secretRef;

    /** Resolved runtime credential, never mapped to persistence. */
    @Builder.Default
    private String apiToken = "";

    private Instant createdAt;

    private Instant updatedAt;

    private long resourceVersion;

    public ScmProviderConfig(UUID id, String name, String scmProvider, String apiBaseUrl, String username,
            String secretRef, Instant createdAt, Instant updatedAt, long resourceVersion) {
        this(id, name, scmProvider, apiBaseUrl, username, secretRef, "", createdAt, updatedAt, resourceVersion);
    }
}
