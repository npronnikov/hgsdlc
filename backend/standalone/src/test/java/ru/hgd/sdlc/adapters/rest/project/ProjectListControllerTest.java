package ru.hgd.sdlc.adapters.rest.project;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.team.Team;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class ProjectListControllerTest extends RuntimeIntegrationTestBase {

    private static final int PROJECTS = 40;

    @SpyBean
    private ProjectRepositoryRefRepository repositoryRefs;
    @SpyBean
    private TeamRepository teamRepositorySpy;

    private Project project(String name, String description, UUID teamId, Instant updatedAt, String... repositoryAliases) {
        Project saved = projectRepository.save(Project.builder()
                .id(UUID.randomUUID())
                .name(name)
                .description(description)
                .teamId(teamId)
                .scmProviderId(createRuntimeScmProvider())
                .status(ProjectStatus.ACTIVE)
                .createdAt(updatedAt)
                .updatedAt(updatedAt)
                .build());
        for (String alias : repositoryAliases) {
            jdbcTemplate.update(
                    "INSERT INTO project_repositories (id, project_id, alias, repo_url, default_branch, created_at, updated_at, resource_version) VALUES (?, ?, ?, ?, 'main', ?, ?, 0)",
                    UUID.randomUUID(), saved.getId(), alias, "https://git.example.com/zqlist/" + alias + ".git",
                    java.sql.Timestamp.from(updatedAt), java.sql.Timestamp.from(updatedAt));
        }
        return saved;
    }

    private static List<String> field(JsonNode items, String name) {
        List<String> values = new ArrayList<>();
        items.forEach(item -> values.add(item.path(name).asText()));
        return values;
    }

    @Test
    void listResolvesTeamsAndRepositoriesInBulkWithoutQueryingPerProject() throws Exception {
        Team firstTeam = createTeam("Zq List One");
        Team secondTeam = createTeam("Zq List Two");
        Instant base = Instant.parse("2026-01-01T00:00:00Z");
        for (int i = 0; i < PROJECTS; i += 1) {
            project("Zqlist Project " + i, "Описание " + i, i % 2 == 0 ? firstTeam.getId() : secondTeam.getId(),
                    base.plusSeconds(i), i % 3 == 0 ? new String[]{"main", "infra", "docs"} : new String[]{"main"});
        }

        // Считаем обращения к хранилищу за сам запрос, а не общую статистику Hibernate: в неё
        // попадают и фоновые задачи, которые могут выполняться в это же время
        String token = loginAsAdmin();
        clearInvocations(repositoryRefs, teamRepositorySpy);
        String body = mockMvc.perform(get("/api/projects").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andReturn().getResponse().getContentAsString();

        List<JsonNode> listed = new ArrayList<>();
        for (JsonNode item : objectMapper.readTree(body).path("data")) {
            if (item.path("name").asText().startsWith("Zqlist Project ")) {
                listed.add(item);
            }
        }
        Assertions.assertEquals(PROJECTS, listed.size());
        // Свежеобновлённые проекты впереди
        Assertions.assertEquals("Zqlist Project " + (PROJECTS - 1), listed.getFirst().path("name").asText());
        JsonNode withThreeRepositories = listed.stream()
                .filter(item -> item.path("name").asText().endsWith(" 0"))
                .findFirst().orElseThrow();
        Assertions.assertEquals(firstTeam.getName(), withThreeRepositories.path("team_name").asText());
        Assertions.assertEquals(List.of("docs", "infra", "main"), field(withThreeRepositories.path("repositories"), "alias"));
        Assertions.assertEquals("https://git.example.com/zqlist/main.git", withThreeRepositories.path("repositories").get(2).path("repo_url").asText());
        Assertions.assertEquals(secondTeam.getName(), listed.stream()
                .filter(item -> item.path("name").asText().endsWith(" 1")).findFirst().orElseThrow().path("team_name").asText());

        // Раньше на каждый проект уходило по два запроса (команда и репозитории): 80+ для этого списка.
        // Теперь команды и репозитории читаются по одному разу на весь список, точечных запросов нет.
        verify(teamRepositorySpy, times(1)).findAllById(anyCollection());
        verify(teamRepositorySpy, never()).findById(any());
        verify(repositoryRefs, times(1)).findByProjectIdInOrderByProjectIdAscAliasAsc(anyCollection());
        verify(repositoryRefs, never()).findByProjectIdOrderByAliasAsc(any());
    }

    @Test
    void listKeepsRegularUsersInsideTheirOwnTeam() throws Exception {
        Team ownTeam = createTeam("Zq List Own");
        Team otherTeam = createTeam("Zq List Other");
        String username = "zqlist-member-" + UUID.randomUUID();
        createTeamUser(username, "admin", ru.hgd.sdlc.domain.auth.TeamRole.TEAM_MEMBER, ownTeam.getId());
        Instant now = Instant.now();
        project("Zqlist Own Project", null, ownTeam.getId(), now, "main");
        project("Zqlist Other Project", null, otherTeam.getId(), now, "main");

        String body = mockMvc.perform(get("/api/projects").header("Authorization", "Bearer " + login(username, "admin")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        List<String> names = new ArrayList<>();
        objectMapper.readTree(body).path("data").forEach(item -> names.add(item.path("name").asText()));
        Assertions.assertEquals(List.of("Zqlist Own Project"), names);
    }
}
