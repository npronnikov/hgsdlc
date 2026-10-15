package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.application.settings.AgentTemplateLoader;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class RunRepositorySelectionService {
    private final ProjectRepositoryRefRepository projectRepositoryRefRepository;
    private final AgentTemplateLoader agents;

    public RunRepositorySelectionService(ProjectRepositoryRefRepository projectRepositoryRefRepository,
            AgentTemplateLoader agents) {
        this.projectRepositoryRefRepository = projectRepositoryRefRepository;
        this.agents = agents;
    }

    public List<ProjectRepositoryEntity> resolveSelectedRepositories(UUID projectId, List<String> requestedAliases) {
        List<ProjectRepositoryEntity> all = projectRepositoryRefRepository.findByProjectIdOrderByAliasAsc(projectId);
        Map<String, ProjectRepositoryEntity> byAlias = all.stream()
                .collect(Collectors.toMap(ProjectRepositoryEntity::getAlias, Function.identity()));
        LinkedHashSet<String> selected = new LinkedHashSet<>();
        if (requestedAliases != null) {
            for (String requestedAlias : requestedAliases) {
                selected.add(String.valueOf(requestedAlias).trim());
            }
        }
        if (selected.isEmpty() && all.size() == 1) {
            selected.add(all.getFirst().getAlias());
        }
        if (selected.isEmpty()) {
            throw new ValidationException("repository_aliases must select at least one repository");
        }
        for (String alias : selected) {
            agents.requireRepositoryAlias(alias);
            if (!byAlias.containsKey(alias)) {
                throw new ValidationException("project repository alias not found: " + alias);
            }
        }
        return selected.stream()
                .map(byAlias::get)
                .toList();
    }
}
