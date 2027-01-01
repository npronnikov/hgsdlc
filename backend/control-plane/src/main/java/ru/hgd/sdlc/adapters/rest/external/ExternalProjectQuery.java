package ru.hgd.sdlc.adapters.rest.external;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Collectors;
import ru.hgd.sdlc.application.project.port.in.ProjectAccess;
import ru.hgd.sdlc.application.project.port.in.ProjectRepositoryQueries;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

public class ExternalProjectQuery {
    private final ProjectAccess access;
    private final ProjectRepositoryQueries repositories;
    private final ObjectMapper mapper;

    public ExternalProjectQuery(ProjectAccess access, ProjectRepositoryQueries repositories, ObjectMapper mapper) {
        this.access = access;
        this.repositories = repositories;
        this.mapper = mapper;
    }

    public record Repository(String alias, @JsonProperty("default_branch") String defaultBranch,
            @JsonProperty("repo_url") @JsonInclude(JsonInclude.Include.NON_NULL) String repoUrl) {}
    public record Item(UUID id, String name, List<Repository> repositories,
                       @JsonProperty("allowed_actions") List<String> allowedActions) {}

    public List<Project> visibleProjects(ExternalActor actor) {
        return access.listAccessibleProjects(actor.requireUser()).stream()
                .filter(p -> actor.includes(p.getId())).toList();
    }

    public ExternalPage<Item> list(ExternalActor actor, String search, int limit, String cursor,
            boolean includeRepoUrls) {
        String filter = search == null ? "" : search.strip().toLowerCase(Locale.ROOT);
        var sorted = visibleProjects(actor).stream()
                .filter(project -> project.getName().toLowerCase(Locale.ROOT).contains(filter))
                .sorted(Comparator.comparing(ExternalProjectQuery::position)).toList();
        var page = ExternalPage.of(mapper, actor, "projects", filter, limit, cursor, sorted, ExternalProjectQuery::position);
        if (page.items().isEmpty()) {
            return new ExternalPage<>(List.of(), null);
        }
        var ids = page.items().stream().map(Project::getId).toList();
        var byProject = repositories.findByProjectIdInOrderByProjectIdAscAliasAsc(ids).stream()
                .collect(Collectors.groupingBy(ProjectRepositoryEntity::getProjectId,
                        Collectors.mapping(repo -> new Repository(repo.getAlias(), repo.getDefaultBranch(),
                                includeRepoUrls ? ExternalRepositoryUrl.visible(repo.getRepoUrl()) : null),
                                Collectors.toList())));
        var items = page.items().stream().map(p -> new Item(p.getId(), p.getName(),
                byProject.getOrDefault(p.getId(), List.of()), actions(p, actor))).toList();
        return new ExternalPage<>(items, page.nextCursor());
    }

    private static String position(Project project) {
        return project.getName() + '\0' + project.getId();
    }

    private List<String> actions(Project project, ExternalActor actor) {
        try {
            access.requireLaunchFromRunConsole(project.getId(), actor.requireUser());
            return List.of("list_runs", "list_gate_inbox", "start_run");
        } catch (ForbiddenException denied) {
            return List.of("list_runs", "list_gate_inbox");
        }
    }
}
