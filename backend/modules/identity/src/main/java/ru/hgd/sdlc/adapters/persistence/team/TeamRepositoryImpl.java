package ru.hgd.sdlc.adapters.persistence.team;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.domain.team.Team;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Transactional
public class TeamRepositoryImpl implements TeamRepository {
    private final TeamJpaRepository repository;

    public TeamRepositoryImpl(TeamJpaRepository repository) {
        this.repository = repository;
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
        // Flush the optimistic version before mapping the detached response.
        return repository.saveAndFlush(TeamPersistenceEntity.fromDomain(team)).toDomain();
    }
}
