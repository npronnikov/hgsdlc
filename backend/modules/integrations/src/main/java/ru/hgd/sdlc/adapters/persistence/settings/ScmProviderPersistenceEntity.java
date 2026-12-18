package ru.hgd.sdlc.adapters.persistence.settings;

import ru.hgd.sdlc.domain.settings.*;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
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
@Entity(name = "ScmProviderConfig")
@Table(name = "scm_providers")
public class ScmProviderPersistenceEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(nullable = false, length = 255)
    private String name;

    @Column(name = "scm_provider", nullable = false, length = 64)
    private String scmProvider;

    @Column(name = "api_base_url", nullable = false, length = 1024)
    private String apiBaseUrl;

    @Column(nullable = false, length = 255)
    private String username;

    @Column(name = "api_token", nullable = false, columnDefinition = "TEXT")
    private String apiToken;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "resource_version", nullable = false)
    private long resourceVersion;

    @PrePersist
    @PreUpdate
    void ensureDefaults() {
        if (apiBaseUrl == null) {
            apiBaseUrl = "";
        }
        if (username == null) {
            username = "";
        }
        if (apiToken == null) {
            apiToken = "";
        }
    }

    public static ScmProviderPersistenceEntity fromDomain(ScmProviderConfig value) {
        return ScmProviderPersistenceEntity.builder()
                .id(value.getId())
                .name(value.getName())
                .scmProvider(value.getScmProvider())
                .apiBaseUrl(value.getApiBaseUrl())
                .username(value.getUsername())
                .apiToken(value.getApiToken())
                .createdAt(value.getCreatedAt())
                .updatedAt(value.getUpdatedAt())
                .resourceVersion(value.getResourceVersion())
                .build();
    }

    public ScmProviderConfig toDomain() {
        return ScmProviderConfig.builder()
                .id(id)
                .name(name)
                .scmProvider(scmProvider)
                .apiBaseUrl(apiBaseUrl)
                .username(username)
                .apiToken(apiToken)
                .createdAt(createdAt)
                .updatedAt(updatedAt)
                .resourceVersion(resourceVersion)
                .build();
    }
}
