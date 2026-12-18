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

    private String apiToken;

    private Instant createdAt;

    private Instant updatedAt;

    private long resourceVersion;
}
