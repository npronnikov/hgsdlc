package ru.hgd.sdlc.benchmark.rest;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.benchmark.BenchCellStatus;
import ru.hgd.sdlc.domain.benchmark.BenchGatesMode;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteEntity;
import ru.hgd.sdlc.domain.benchmark.BenchTaskDiff;
import ru.hgd.sdlc.domain.benchmark.BenchTaskEntity;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.team.Team;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class BenchTaskControllerTest extends BenchmarkRestTestBase {

    @Test
    void listsProjectsWithIndexedTasks() throws Exception {
        Project project = createProject("https://github.com/example/bench-repo.git");
        seedTask(project.getId(), "fix-budget-rounding", BenchTaskDiff.MEDIUM, List.of("export"));
        seedTask(project.getId(), "add-recurring-transactions", BenchTaskDiff.EASY, List.of());

        mockMvc.perform(get("/api/benchmark/projects")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.id == '" + project.getId() + "')].tasksCount")
                        .value(org.hamcrest.Matchers.hasItem(2)));
    }

    @Test
    void listsProjectTasksWithLowercaseDiff() throws Exception {
        Project project = createProject("https://github.com/example/bench-repo-2.git");
        seedTask(project.getId(), "add-csv-export", BenchTaskDiff.MEDIUM, List.of("export", "csv"));

        mockMvc.perform(get("/api/benchmark/projects/{id}/tasks", project.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].taskKey").value("add-csv-export"))
                .andExpect(jsonPath("$.data[0].title").exists())
                .andExpect(jsonPath("$.data[0].tags.length()").value(2))
                .andExpect(jsonPath("$.data[0].diff").value("medium"));
    }

    @Test
    void tasksDirBlankValueClearsDirectory() throws Exception {
        Project project = createProject("https://github.com/example/bench-repo-3.git");

        mockMvc.perform(put("/api/benchmark/projects/{id}/tasks-dir", project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("benchTasksDir", tempDir.toString()))))
                .andExpect(status().isNoContent());
        String dir = jdbcTemplate.queryForObject(
                "SELECT bench_tasks_dir FROM projects WHERE id = ?", String.class, project.getId());
        org.junit.jupiter.api.Assertions.assertEquals(tempDir.toString(), dir);
        // write-only быть не должно: текущий каталог отдаёт профильный эндпоинт бенчмарка
        // (путь ФС сервера не раскрываем в GET проекта всем командам)
        mockMvc.perform(get("/api/benchmark/projects/{id}/tasks-dir", project.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.benchTasksDir").value(tempDir.toString()));

        mockMvc.perform(put("/api/benchmark/projects/{id}/tasks-dir", project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"benchTasksDir\":\" \"}"))
                .andExpect(status().isNoContent());
        String cleared = jdbcTemplate.queryForObject(
                "SELECT bench_tasks_dir FROM projects WHERE id = ?", String.class, project.getId());
        org.junit.jupiter.api.Assertions.assertNull(cleared);
        mockMvc.perform(get("/api/benchmark/projects/{id}/tasks-dir", project.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.benchTasksDir")
                        .value(org.hamcrest.Matchers.nullValue()));
    }

    @Test
    void tasksForbiddenForTeamMember() throws Exception {
        Team team = createTeam("bench-tasks-viewers");
        createTeamUser("bench-tasks-member", "bench-pass", TeamRole.TEAM_MEMBER, team.getId());
        String memberToken = login("bench-tasks-member", "bench-pass");

        mockMvc.perform(get("/api/benchmark/projects")
                        .header("Authorization", "Bearer " + memberToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void reindexKeepsTaskReferencedBySuiteCellInsteadOfFkViolation() throws Exception {
        Project project = createProject("https://github.com/example/bench-repo-fk.git");
        java.nio.file.Path tasksDir = tempDir.resolve("bench-tasks-fk");
        writeTaskYaml(tasksDir, "fix-budget-rounding", "medium", List.of());
        putTasksDir(project.getId(), tasksDir);
        BenchTaskEntity task = taskJpa
                .findByProjectIdAndTaskKey(project.getId(), "fix-budget-rounding").orElseThrow();
        BenchSuiteEntity suite = seedSuite(project,
                List.of(variant(0, "cand-a", "TDD", "bench-flow-a@1.0", "1.0")),
                List.of(task), BenchGatesMode.MANUAL, "bench-judge", "1.0");
        seedCell(suite, "cand-a", task, BenchCellStatus.PENDING, null);

        try (var walk = java.nio.file.Files.walk(tasksDir.resolve("fix-budget-rounding"))) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
        putTasksDir(project.getId(), tasksDir);

        mockMvc.perform(get("/api/benchmark/projects/{id}/tasks", project.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.taskKey == 'fix-budget-rounding')].taskKey")
                        .value(org.hamcrest.Matchers.hasItem("fix-budget-rounding")));
    }

    /** Битый judge-контракт = битая задача: не индексируется, соседние задачи живут. */
    @Test
    void reindexSkipsTaskWithBrokenJudgeContract() throws Exception {
        Project project = createProject("https://github.com/example/bench-repo-judge.git");
        java.nio.file.Path tasksDir = tempDir.resolve("bench-tasks-judge");
        java.nio.file.Path broken = tasksDir.resolve("broken-contract");
        java.nio.file.Files.createDirectories(broken);
        java.nio.file.Files.writeString(broken.resolve("task.yaml"), """
                schema: bench-task/1
                id: broken-contract
                title: Битый контракт
                base_ref: main
                difficulty: easy
                instruction: |
                  Почини баг.
                judge:
                  metrics:
                    - key: Тесты
                      what: Зелёные.
                    - key: Тесты
                      what: Дубль ключа.
                """);
        writeTaskYaml(tasksDir, "healthy-task", "easy", List.of());

        putTasksDir(project.getId(), tasksDir);

        mockMvc.perform(get("/api/benchmark/projects/{id}/tasks", project.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].taskKey").value("healthy-task"));
    }

    private void putTasksDir(UUID projectId, java.nio.file.Path tasksDir) throws Exception {
        mockMvc.perform(put("/api/benchmark/projects/{id}/tasks-dir", projectId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("benchTasksDir", tasksDir.toString()))))
                .andExpect(status().isNoContent());
    }
}
