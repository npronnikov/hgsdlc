package ru.hgd.sdlc.project;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.project.ProjectService;
import ru.hgd.sdlc.application.project.command.CreateProjectCommand;
import ru.hgd.sdlc.application.project.command.ProjectRepositoryCommand;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ValidationViolation;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * V05/V12/V17: project/repository границы и null-guard проверяются до записи;
 * ссылка на отсутствующую команду отклоняется штатно.
 */
class ProjectServiceStorageTest {

    private ProjectRepository repository;
    private ProjectRepositoryRefRepository repositoryRefs;
    private TeamRepository teamRepository;
    private ProjectService service;

    @BeforeEach
    void setUp() {
        repository = Mockito.mock(ProjectRepository.class);
        repositoryRefs = Mockito.mock(ProjectRepositoryRefRepository.class);
        teamRepository = Mockito.mock(TeamRepository.class);
        Mockito.when(repository.saveAndFlush(Mockito.any())).thenAnswer(call -> call.getArgument(0));
        Mockito.when(repositoryRefs.saveAll(Mockito.anyList())).thenAnswer(call -> call.getArgument(0));
        service = new ProjectService(repository, repositoryRefs, null, teamRepository);
    }

    private static CreateProjectCommand project(String name, String description,
                                                List<ProjectRepositoryCommand> repositories) {
        return new CreateProjectCommand(name, description, null, null, repositories);
    }

    private static ProjectRepositoryCommand repo(String alias, String url, String branch) {
        return new ProjectRepositoryCommand(alias, url, branch);
    }

    @Test
    void createAcceptsNameAtLimitAndRejectsOverflow() {
        service.create(project("n".repeat(255), null, List.of(repo("main", "https://example.com/a.git", null))));
        Mockito.verify(repository).saveAndFlush(Mockito.any());

        Mockito.reset(repository);
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service.create(project("n".repeat(256), null,
                        List.of(repo("main", "https://example.com/a.git", null)))));
        Assertions.assertTrue(hasViolation(ex, "max_length", "/name", 255),
                "got: " + ex.getViolations());
        Mockito.verify(repository, Mockito.never()).saveAndFlush(Mockito.any());
    }

    @Test
    void createRejectsNullRepositoryElementWithIndexPath() {
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service.create(project("p", null, Arrays.asList((ProjectRepositoryCommand) null))));
        Assertions.assertTrue(hasViolation(ex, "required", "/repositories/0", null),
                "got: " + ex.getViolations());
        Mockito.verify(repository, Mockito.never()).saveAndFlush(Mockito.any());
    }

    @Test
    void createRejectsOversizedRepoUrlAndDefaultsBranchToMain() {
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service.create(project("p", null,
                        List.of(repo("main", "https://example.com/" + "u".repeat(512), null)))));
        Assertions.assertTrue(hasViolation(ex, "max_length", "/repositories/0/repo_url", 512),
                "got: " + ex.getViolations());

        // Допустимая пустая ветка сохраняет default main (существующее поведение).
        var result = service.create(project("p2", null, List.of(repo("main", "https://example.com/a.git", null))));
        Assertions.assertEquals("main", result.repositories().get(0).defaultBranch());
    }

    @Test
    void createRejectsUnknownTeamReferenceBeforeWrite() {
        UUID missingTeam = UUID.randomUUID();
        Mockito.when(teamRepository.findById(missingTeam)).thenReturn(Optional.empty());

        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service.create(new CreateProjectCommand("p", null, missingTeam, null,
                        List.of(repo("main", "https://example.com/a.git", null)))));
        Assertions.assertTrue(hasViolation(ex, "reference_not_found", "/team_id", null),
                "got: " + ex.getViolations());
        Mockito.verify(repository, Mockito.never()).saveAndFlush(Mockito.any());
    }

    @Test
    void createRejectsDescriptionWithNullCharacter() {
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service.create(project("p", "ok\u0000bad",
                        List.of(repo("main", "https://example.com/a.git", null)))));
        Assertions.assertTrue(ex.getViolations().stream()
                .anyMatch(v -> "invalid_text".equals(v.code()) && "/description".equals(v.path())));
    }

    private static boolean hasViolation(ValidationException ex, String code, String path, Integer max) {
        List<ValidationViolation> violations = ex.getViolations();
        return violations != null && violations.stream().anyMatch(v -> code.equals(v.code())
                && path.equals(v.path())
                && (max == null || max.equals(v.params().get("max"))));
    }
}
