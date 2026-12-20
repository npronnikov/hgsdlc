package ru.hgd.sdlc.adapters.persistence.team;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.team.event.TeamAccessChanged;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.domain.team.Team;
import ru.hgd.sdlc.domain.team.TeamStatus;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Transactional
public class TeamRepositoryImpl implements TeamRepository {
    private final TeamJpaRepository repository;
    private final ApplicationEventPublisher events;

    public TeamRepositoryImpl(TeamJpaRepository repository, ApplicationEventPublisher events) {
        this.repository = repository;
        this.events = events;
    }

    @Override
    public Optional<Team> findById(UUID id) {
        return repository.findById(id).map(TeamPersistenceEntity::toDomain);
    }

    @Override
    public Optional<Team> findDefaultTeam() {
        return repository.findByDefaultTeamTrue().map(TeamPersistenceEntity::toDomain);
    }

    @Override
    public List<Team> findAllById(Collection<UUID> ids) {
        return repository.findAllById(ids).stream().map(TeamPersistenceEntity::toDomain).toList();
    }

    @Override
    public List<Team> findAllByOrderByNameAsc() {
        return repository.findAllByOrderByNameAsc().stream().map(TeamPersistenceEntity::toDomain).toList();
    }

    @Override
    public Team save(Team team) {
        TeamStatus previous = repository.findById(team.getId()).map(TeamPersistenceEntity::getStatus).orElse(null);
        // Flush the optimistic version before mapping the detached response.
        Team saved = repository.saveAndFlush(TeamPersistenceEntity.fromDomain(team)).toDomain();
        if (previous != null && previous != saved.getStatus()) events.publishEvent(new TeamAccessChanged(saved.getId()));
        return saved;
    }
}
