package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.project.RepositoryAlias;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class RunRepositorySelectionService {
    private final ProjectRepositoryRefRepository projectRepositoryRefRepository;

    public RunRepositorySelectionService(ProjectRepositoryRefRepository projectRepositoryRefRepository) {
        this.projectRepositoryRefRepository = projectRepositoryRefRepository;
    }

    public List<ProjectRepositoryEntity> resolveSelectedRepositories(UUID projectId, List<String> requestedAliases) {
        List<ProjectRepositoryEntity> all = projectRepositoryRefRepository.findByProjectIdOrderByPrimaryDescAliasAsc(projectId);
        Map<String, ProjectRepositoryEntity> byAlias = all.stream()
                .collect(Collectors.toMap(ProjectRepositoryEntity::getAlias, Function.identity()));
        TreeSet<String> selected = new TreeSet<>(requestedAliases == null ? List.of() : requestedAliases);
        selected.add(RepositoryAlias.PRIMARY);
        for (String alias : selected) {
            RepositoryAlias.requireValid(alias);
            if (!byAlias.containsKey(alias)) {
                throw new ValidationException("project repository alias not found: " + alias);
            }
        }
        return all.stream()
                .filter(repo -> selected.contains(repo.getAlias()))
                .toList();
    }
}
