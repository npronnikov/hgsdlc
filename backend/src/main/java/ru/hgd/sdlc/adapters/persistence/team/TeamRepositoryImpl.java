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
        return repository.findById(id);
    }

    @Override
    public Optional<Team> findDefaultTeam() {
        return repository.findByDefaultTeamTrue();
    }

    @Override
    public List<Team> findAllById(Collection<UUID> ids) {
        return repository.findAllById(ids);
    }

    @Override
    public List<Team> findAllByOrderByNameAsc() {
        return repository.findAllByOrderByNameAsc();
    }

    @Override
    public Team save(Team team) {
        return repository.save(team);
    }
}
