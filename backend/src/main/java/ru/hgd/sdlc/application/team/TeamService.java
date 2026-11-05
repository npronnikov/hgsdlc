package ru.hgd.sdlc.application.team;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.team.command.CreateTeamCommand;
import ru.hgd.sdlc.application.team.command.UpdateTeamCommand;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ValidationViolation;
import ru.hgd.sdlc.domain.shared.ViolationCodes;
import ru.hgd.sdlc.domain.team.Team;
import ru.hgd.sdlc.domain.team.TeamStatus;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class TeamService {
    private static final int NAME_MAX = 255;
    private final TeamRepository teamRepository;

    public TeamService(TeamRepository teamRepository) {
        this.teamRepository = teamRepository;
    }

    @Transactional(readOnly = true)
    public List<Team> list() {
        return teamRepository.findAllByOrderByNameAsc();
    }

    @Transactional
    public Team create(CreateTeamCommand command) {
        if (command == null) {
            throw new ValidationException("Request body is required");
        }
        String name = requireName(command.name(), true);

        Instant now = Instant.now();
        Team team = new Team();
        team.setId(UUID.randomUUID());
        team.setName(name);
        team.setDefaultTeam(false);
        team.setStatus(TeamStatus.ACTIVE);
        team.setCreatedAt(now);
        team.setUpdatedAt(now);
        return teamRepository.save(team);
    }

    @Transactional
    public Team update(UpdateTeamCommand command) {
        if (command == null) {
            throw new ValidationException("Request body is required");
        }
        UUID teamId = command.teamId();
        if (teamId == null) {
            throw new ValidationException("team_id is required");
        }
        if (command.resourceVersion() == null) {
            throw new ValidationException("resource_version is required");
        }

        Team team = teamRepository.findById(teamId)
                .orElseThrow(() -> new NotFoundException("Team not found: " + teamId));
        if (team.getResourceVersion() != command.resourceVersion()) {
            throw new ConflictException("resource_version mismatch");
        }

        boolean updated = false;
        if (command.name() != null) {
            team.setName(requireName(command.name(), false));
            updated = true;
        }
        if (command.status() != null && command.status() != team.getStatus()) {
            if (team.isDefaultTeam() && command.status() == TeamStatus.ARCHIVED) {
                throw new ValidationException("default team cannot be archived");
            }
            team.setStatus(command.status());
            updated = true;
        }
        if (!updated) {
            throw new ValidationException("No fields to update");
        }
        team.setUpdatedAt(Instant.now());
        return teamRepository.save(team);
    }

    private String requireName(String value, boolean required) {
        String normalized = normalize(value);
        if (normalized == null) {
            throw new ValidationException(required ? "name is required" : "name must not be blank");
        }
        // V06: team name хранится в varchar(255).
        if (normalized.length() > NAME_MAX) {
            throw new ValidationException("name must be at most " + NAME_MAX + " characters",
                    List.of("name must be at most " + NAME_MAX + " characters"),
                    List.of(ValidationViolation.body(ViolationCodes.MAX_LENGTH, "/name",
                            "name must be at most " + NAME_MAX + " characters",
                            Map.of("max", NAME_MAX, "unit", "characters"))),
                    false);
        }
        if (normalized.indexOf('\u0000') >= 0) {
            throw new ValidationException("name must not contain the U+0000 character",
                    List.of("name must not contain the U+0000 character"),
                    List.of(ValidationViolation.body(ViolationCodes.INVALID_TEXT, "/name",
                            "name must not contain the U+0000 character")),
                    false);
        }
        return normalized;
    }

    private String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
