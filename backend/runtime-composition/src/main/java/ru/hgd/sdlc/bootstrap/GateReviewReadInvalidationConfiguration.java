package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import ru.hgd.sdlc.application.auth.event.UserIdentityChanged;
import ru.hgd.sdlc.application.execution.port.in.GateReadMetadataChanges;
import ru.hgd.sdlc.application.project.event.ProjectTeamChanged;
import ru.hgd.sdlc.application.project.port.in.ProjectQueries;
import ru.hgd.sdlc.application.team.event.TeamAccessChanged;
import ru.hgd.sdlc.domain.project.Project;

import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Configuration(proxyBeanMethods = false)
public class GateReviewReadInvalidationConfiguration {
    @Bean
    GateReviewMetadataListener gateReviewMetadataListener(ProjectQueries projects, GateReadMetadataChanges changes) {
        return new GateReviewMetadataListener(projects, changes);
    }

    static final class GateReviewMetadataListener {
        private final ProjectQueries projects;
        private final GateReadMetadataChanges changes;

        GateReviewMetadataListener(ProjectQueries projects, GateReadMetadataChanges changes) {
            this.projects = projects;
            this.changes = changes;
        }

        @EventListener
        public void userChanged(UserIdentityChanged event) {
            if (event.attributionChanged()) changes.participantChanged(event.userId());
            invalidateTeams(event.affectedTeamIds());
        }

        @EventListener
        public void teamChanged(TeamAccessChanged event) {
            invalidateTeams(Set.of(event.teamId()));
        }

        @EventListener
        public void projectChanged(ProjectTeamChanged event) {
            changes.projectTeamsChanged(Set.of(event.projectId()));
        }

        private void invalidateTeams(Set<UUID> teamIds) {
            Set<UUID> projectIds = teamIds.stream().flatMap(id -> projects.findByTeamIdOrderByUpdatedAtDesc(id).stream())
                    .map(Project::getId).collect(Collectors.toUnmodifiableSet());
            changes.projectTeamsChanged(projectIds);
        }
    }
}
