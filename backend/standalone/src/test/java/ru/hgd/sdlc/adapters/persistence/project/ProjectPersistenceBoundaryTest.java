package ru.hgd.sdlc.adapters.persistence.project;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.project.GateCommitIdentityMode;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.project.ProjectStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
@Transactional
class ProjectPersistenceBoundaryTest {
    @Autowired ProjectRepository projects;
    @Autowired ProjectRepositoryRefRepository repositoryRefs;

    @Test
    void detachedProjectPreservesDefaultTeamRevisionAndOwnedReferenceUpdates() {
        var now = Instant.now();
        var runId = UUID.randomUUID();
        var project = projects.saveAndFlush(Project.builder().id(UUID.randomUUID()).name("Detached project")
                .status(ProjectStatus.ACTIVE).lastRunId(runId).createdAt(now).updatedAt(now).build());
        assertThat(project.getTeamId()).isEqualTo(Project.DEFAULT_TEAM_ID);
        assertThat(project.getGateCommitIdentityMode()).isEqualTo(GateCommitIdentityMode.TECHNICAL);
        long version = project.getResourceVersion();

        project.setName("New name");
        assertThat(projects.findById(project.getId()).orElseThrow().getName()).isEqualTo("Detached project");
        var saved = projects.saveAndFlush(project);
        assertThat(saved.getResourceVersion()).isGreaterThan(version);
        assertThat(projects.lockById(saved.getId())).isPresent();
        projects.clearLastRunReferences(List.of(runId), now.plusSeconds(5));
        assertThat(projects.findById(saved.getId()).orElseThrow().getLastRunId()).isNull();
        assertThat(projects.setOutboundWebhooksEnabled(saved.getId(), true)).isTrue();
        assertThat(projects.findById(saved.getId()).orElseThrow().isOutboundWebhooksEnabled()).isTrue();
    }

    @Test
    void repositoryAliasMappingPreservesRevisionAndSeparatesMutations() {
        var now = Instant.now();
        var project = projects.saveAndFlush(Project.builder().id(UUID.randomUUID()).name("Repository mapping")
                .status(ProjectStatus.ACTIVE).createdAt(now).updatedAt(now).build());
        var repository = repositoryRefs.saveAll(List.of(ProjectRepositoryEntity.builder()
                .id(UUID.randomUUID()).projectId(project.getId()).alias("repo").repoUrl("https://example.test/first.git")
                .defaultBranch("main").createdAt(now).updatedAt(now).build())).getFirst();
        long revision = repository.getResourceVersion();
        repository.setRepoUrl("https://example.test/second.git");
        assertThat(repositoryRefs.findByProjectIdAndAlias(project.getId(), "repo").orElseThrow().getRepoUrl())
                .isEqualTo("https://example.test/first.git");
        repository.setUpdatedAt(now.plusSeconds(1));
        var stored = repositoryRefs.saveAll(List.of(repository)).getFirst();
        assertThat(stored.getResourceVersion()).isGreaterThan(revision);
        assertThat(repositoryRefs.findByProjectIdAndAlias(project.getId(), "repo").orElseThrow().getRepoUrl())
                .isEqualTo("https://example.test/second.git");
    }
}
