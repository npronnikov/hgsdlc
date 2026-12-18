package ru.hgd.sdlc.adapters.persistence.project;

import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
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
@Entity(name = "ProjectRepositoryEntity")
@Table(name = "project_repositories")
public class ProjectRepositoryRefPersistenceEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(nullable = false, length = 64)
    private String alias;

    @Column(name = "repo_url", nullable = false, length = 512)
    private String repoUrl;

    @Column(name = "default_branch", nullable = false, length = 255)
    private String defaultBranch;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "resource_version", nullable = false)
    private long resourceVersion;

    static ProjectRepositoryRefPersistenceEntity fromDomain(ProjectRepositoryEntity repository) {
        return ProjectRepositoryRefPersistenceEntity.builder().id(repository.getId()).projectId(repository.getProjectId())
                .alias(repository.getAlias()).repoUrl(repository.getRepoUrl()).defaultBranch(repository.getDefaultBranch())
                .createdAt(repository.getCreatedAt()).updatedAt(repository.getUpdatedAt())
                .resourceVersion(repository.getResourceVersion()).build();
    }

    public ProjectRepositoryEntity toDomain() {
        return ProjectRepositoryEntity.builder().id(id).projectId(projectId).alias(alias).repoUrl(repoUrl)
                .defaultBranch(defaultBranch).createdAt(createdAt).updatedAt(updatedAt)
                .resourceVersion(resourceVersion).build();
    }
}
