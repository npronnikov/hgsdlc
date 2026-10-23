package ru.hgd.sdlc.benchmark.rest;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import ru.hgd.sdlc.application.benchmark.suite.BenchSuiteConfig;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.benchmark.BenchCellStatus;
import ru.hgd.sdlc.domain.benchmark.BenchGatesMode;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteEntity;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteStatus;
import ru.hgd.sdlc.domain.benchmark.BenchTaskEntity;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.team.Team;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class BenchSuiteControllerTest extends BenchmarkRestTestBase {

    private Project project;
    private BenchTaskEntity task;
    private Path tasksDir;

    @BeforeEach
    void setUpBenchmarkWorld() throws Exception {
        var remoteRepo = initGitRemoteRepoOnce();
        String repoUrl = remoteRepo.toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), repoUrl);
        project = createProject(repoUrl);
        seedPublishedFlow("bench-candidate-a");
        seedPublishedFlow("bench-candidate-b");
        seedPublishedFlow("bench-judge");
        tasksDir = tempDir.resolve("bench-tasks");
        writeTaskYaml(tasksDir, "fix-budget-rounding", "medium", List.of("export"));
        mockMvc.perform(put("/api/benchmark/projects/{id}/tasks-dir", project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("benchTasksDir", tasksDir.toString()))))
                .andExpect(status().isNoContent());
        task = taskJpa.findByProjectIdAndTaskKey(project.getId(), "fix-budget-rounding").orElseThrow();
    }

    private Map<String, Object> createBody(String name) {
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        body.put("projectId", project.getId());
        body.put("gates", "manual");
        body.put("judgeFlow", "bench-judge@1.0");
        body.put("variants", List.of(
                Map.of("label", "TDD", "flowCanonicalName", "bench-candidate-a@1.0", "flowVersion", "1.0"),
                Map.of("label", "Direct", "flowCanonicalName", "bench-candidate-b@1.0", "flowVersion", "1.0")));
        body.put("taskIds", List.of(task.getId()));
        return body;
    }

    private BenchSuiteEntity seedRunningSuite() {
        return seedSuite(project,
                List.of(
                        variant(0, "cand-a", "TDD", "bench-candidate-a@1.0", "1.0"),
                        variant(1, "cand-b", "Direct", "bench-candidate-b@1.0", "1.0")),
                List.of(task),
                BenchGatesMode.MANUAL,
                "bench-judge",
                "1.0");
    }

    // ── создание / реестр / деталь ────────────────────────────────────────────

    @Test
    void createListDetailHappyPath() throws Exception {
        String created = postJson("/api/benchmark/suites", createBody("Direct vs TDD — парсеры"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.id").exists())
                .andExpect(jsonPath("$.data.status").value("running"))
                .andExpect(jsonPath("$.data.shape.variants").value(2))
                .andExpect(jsonPath("$.data.shape.tasks").value(1))
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.gates").value("manual"))
                .andExpect(jsonPath("$.data.variants.length()").value(2))
                .andExpect(jsonPath("$.data.variants[0].flow").value("bench-candidate-a@1.0"))
                .andExpect(jsonPath("$.data.cells.length()").value(2))
                .andReturn().getResponse().getContentAsString();
        String suiteId = objectMapper.readTree(created).path("data").path("id").asText();

        mockMvc.perform(get("/api/benchmark/suites")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(suiteId))
                .andExpect(jsonPath("$.data[0].name").value("Direct vs TDD — парсеры"))
                .andExpect(jsonPath("$.data[0].shape.variants").value(2))
                .andExpect(jsonPath("$.data[0].total").value(2))
                .andExpect(jsonPath("$.data[0].doneCount").value(0));

        mockMvc.perform(get("/api/benchmark/suites/{id}", suiteId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(suiteId))
                .andExpect(jsonPath("$.data.tasks.length()").value(1))
                .andExpect(jsonPath("$.data.tasks[0].taskKey").value("fix-budget-rounding"))
                .andExpect(jsonPath("$.data.tasks[0].diff").value("medium"))
                .andExpect(jsonPath("$.data.cells.length()").value(2));
    }

    @Test
    void createRejectsBlankName() throws Exception {
        postJson("/api/benchmark/suites", createBody(" "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("validation_error"));
    }

    @Test
    void createRejectsSingleVariant() throws Exception {
        Map<String, Object> body = createBody("K < 2");
        body.put("gates", "auto_approve");
        body.put("variants", List.of(
                Map.of("label", "TDD", "flowCanonicalName", "bench-candidate-a@1.0", "flowVersion", "1.0")));
        postJson("/api/benchmark/suites", body)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("validation_error"));
    }

    /** Список ошибок доезжает до FE-формата: ApiError.details.errors. */
    @Test
    void createValidationErrorCarriesAllErrorsInDetails() throws Exception {
        Map<String, Object> body = createBody("Пачка ошибок");
        body.put("name", " ");
        body.put("variants", List.of(
                Map.of("label", "TDD", "flowCanonicalName", "bench-candidate-a@1.0", "flowVersion", "1.0"),
                Map.of("label", "A", "flowCanonicalName", "bench-candidate-a@1.0", "flowVersion", "1.0"),
                Map.of("label", "B", "flowCanonicalName", "bench-candidate-b@1.0", "flowVersion", "1.0")));
        postJson("/api/benchmark/suites", body)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.details.errors").isArray())
                .andExpect(jsonPath("$.error.details.errors.length()").value(2));
    }

    /** Вложения сьюта: байты — в benchmark_suite_task_attachments, config_json — только имена (эталон — там же). */
    @Test
    void createStoresAttachmentBytesOutsideConfigJson() throws Exception {
        writeTaskYaml(tasksDir, "with-attachment", "easy", List.of(), Map.of("spec.md", "тело вложения"));
        mockMvc.perform(put("/api/benchmark/projects/{id}/tasks-dir", project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("benchTasksDir", tasksDir.toString()))))
                .andExpect(status().isNoContent());
        var attachmentTask = taskJpa.findByProjectIdAndTaskKey(project.getId(), "with-attachment").orElseThrow();

        Map<String, Object> body = createBody("Сьют с вложением");
        body.put("taskIds", List.of(attachmentTask.getId()));
        String created = postJson("/api/benchmark/suites", body)
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String suiteId = objectMapper.readTree(created).path("data").path("id").asText();

        String configJson = jdbcTemplate.queryForObject(
                "SELECT config_json FROM benchmark_suites WHERE id = ?",
                String.class, UUID.fromString(suiteId));
        org.junit.jupiter.api.Assertions.assertNotNull(configJson);
        org.junit.jupiter.api.Assertions.assertTrue(configJson.contains("spec.md"), configJson);
        org.junit.jupiter.api.Assertions.assertTrue(configJson.contains("reference/etalon.md"), configJson);
        org.junit.jupiter.api.Assertions.assertFalse(configJson.contains("content_base64"), configJson);

        var rows = jdbcTemplate.queryForList(
                "SELECT file_name, content_base64 FROM benchmark_suite_task_attachments WHERE suite_id = ?",
                UUID.fromString(suiteId));
        org.junit.jupiter.api.Assertions.assertEquals(2, rows.size());
        org.junit.jupiter.api.Assertions.assertEquals(
                java.util.Base64.getEncoder().encodeToString("тело вложения".getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                rows.stream().filter(row -> "spec.md".equals(row.get("FILE_NAME")))
                        .findFirst().orElseThrow().get("CONTENT_BASE64"));
        org.junit.jupiter.api.Assertions.assertEquals(
                java.util.Base64.getEncoder().encodeToString("эталон задачи with-attachment"
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                rows.stream().filter(row -> "reference/etalon.md".equals(row.get("FILE_NAME")))
                        .findFirst().orElseThrow().get("CONTENT_BASE64"));
    }

    /** Контракт судьи доезжает task.yaml → индекс → config_json сьюта (оба режима: без judge = metrics=null). */
    @Test
    void createFreezesJudgeContractIntoConfigJson() throws Exception {
        java.nio.file.Path dir = tasksDir.resolve("with-judge-contract");
        java.nio.file.Files.createDirectories(dir);
        java.nio.file.Files.writeString(dir.resolve("task.yaml"), """
                schema: bench-task/1
                id: with-judge-contract
                title: Задача с контрактом судьи
                base_ref: main
                difficulty: easy
                instruction: |
                  Почини баг.
                judge:
                  metrics:
                    - key: Корректность фикса
                      what: Симптом из instruction не воспроизводится.
                    - key: Тесты
                      what: Регресс-тест добавлен и зелёный.
                """, java.nio.charset.StandardCharsets.UTF_8);
        writeReference(tasksDir, "with-judge-contract", "эталон контракта");
        mockMvc.perform(put("/api/benchmark/projects/{id}/tasks-dir", project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("benchTasksDir", tasksDir.toString())))
                )
                .andExpect(status().isNoContent());
        var contractedTask = taskJpa
                .findByProjectIdAndTaskKey(project.getId(), "with-judge-contract").orElseThrow();

        Map<String, Object> body = createBody("Сьют с контрактом судьи");
        body.put("taskIds", List.of(task.getId(), contractedTask.getId()));
        String created = postJson("/api/benchmark/suites", body)
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String suiteId = objectMapper.readTree(created).path("data").path("id").asText();

        String configJson = jdbcTemplate.queryForObject(
                "SELECT config_json FROM benchmark_suites WHERE id = ?",
                String.class, UUID.fromString(suiteId));
        BenchSuiteConfig config = BenchSuiteConfig.read(configJson);
        Assertions.assertNull(config.taskOf(task.getId()).metrics());
        Assertions.assertEquals(
                List.of(
                        new BenchSuiteConfig.JudgeMetric(
                                "Корректность фикса", "Симптом из instruction не воспроизводится."),
                        new BenchSuiteConfig.JudgeMetric(
                                "Тесты", "Регресс-тест добавлен и зелёный.")),
                config.taskOf(contractedTask.getId()).metrics());
    }

    // ── эталон reference/ (judge-only) ───────────────────────────────────────

    private java.nio.file.Path seedReference(String taskKey, String content) throws Exception {
        writeTaskYaml(tasksDir, taskKey, "easy", List.of());
        writeReference(tasksDir, taskKey, content);
        mockMvc.perform(put("/api/benchmark/projects/{id}/tasks-dir", project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("benchTasksDir", tasksDir.toString()))))
                .andExpect(status().isNoContent());
        return tasksDir.resolve(taskKey).resolve("reference");
    }

    /** Содержимое эталона отдаёт живой GET; эталон, исчезнувший с диска после индексации, — 404. */
    @Test
    void getTaskReferenceServesFilesAnd404WhenMissingLive() throws Exception {
        seedReference("with-reference", "чеклист эталона");
        var refTask = taskJpa
                .findByProjectIdAndTaskKey(project.getId(), "with-reference").orElseThrow();

        mockMvc.perform(get("/api/benchmark/projects/{id}/tasks/{taskId}/reference",
                        project.getId(), refTask.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.files.length()").value(1))
                .andExpect(jsonPath("$.data.files[0].name").value("etalon.md"))
                .andExpect(jsonPath("$.data.files[0].content").value("чеклист эталона"));

        try (var walk = java.nio.file.Files.walk(tasksDir.resolve("with-reference").resolve("reference"))) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
        mockMvc.perform(get("/api/benchmark/projects/{id}/tasks/{taskId}/reference",
                        project.getId(), refTask.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
    }

    /** Эталон, ставший не-UTF-8 после индексации: живое чтение — понятная 400, а не битые байты. */
    @Test
    void getTaskReferenceRejectsNonUtf8Content() throws Exception {
        java.nio.file.Path reference = seedReference("with-reference", "валидный эталон");
        var refTask = taskJpa
                .findByProjectIdAndTaskKey(project.getId(), "with-reference").orElseThrow();
        java.nio.file.Files.write(reference.resolve("etalon.md"),
                "эталон".getBytes(java.nio.charset.Charset.forName("windows-1251")));

        mockMvc.perform(get("/api/benchmark/projects/{id}/tasks/{taskId}/reference",
                        project.getId(), refTask.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("validation_error"))
                .andExpect(jsonPath("$.error.message",
                        org.hamcrest.Matchers.containsString("not valid UTF-8")));
    }

    /** Задача без непустого reference/ невалидна: не индексируется, соседние задачи живут. */
    @Test
    void reindexSkipsTaskWithoutReference() throws Exception {
        java.nio.file.Path dir = tasksDir.resolve("no-reference");
        java.nio.file.Files.createDirectories(dir);
        java.nio.file.Files.writeString(dir.resolve("task.yaml"), """
                schema: bench-task/1
                id: no-reference
                title: Без эталона
                base_ref: main
                difficulty: easy
                instruction: |
                  Почини баг.
                """, java.nio.charset.StandardCharsets.UTF_8);
        mockMvc.perform(put("/api/benchmark/projects/{id}/tasks-dir", project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("benchTasksDir", tasksDir.toString()))))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/benchmark/projects/{id}/tasks", project.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.taskKey == 'no-reference')]").doesNotExist());
    }

    /** Старт сьюта снапшотит эталон строкой с префиксом reference/; в config_json — только имя. */
    @Test
    void createSnapshotsReferenceWithPrefixedName() throws Exception {
        seedReference("with-reference", "тело эталона");
        var refTask = taskJpa
                .findByProjectIdAndTaskKey(project.getId(), "with-reference").orElseThrow();

        Map<String, Object> body = createBody("Сьют с эталоном");
        body.put("taskIds", List.of(refTask.getId()));
        String created = postJson("/api/benchmark/suites", body)
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String suiteId = objectMapper.readTree(created).path("data").path("id").asText();

        String configJson = jdbcTemplate.queryForObject(
                "SELECT config_json FROM benchmark_suites WHERE id = ?",
                String.class, UUID.fromString(suiteId));
        BenchSuiteConfig config = BenchSuiteConfig.read(configJson);
        Assertions.assertEquals(
                List.of(new BenchSuiteConfig.Attachment("reference/etalon.md", null)),
                config.taskOf(refTask.getId()).attachments());
        Assertions.assertFalse(configJson.contains("content_base64"), configJson);

        var rows = jdbcTemplate.queryForList(
                "SELECT file_name, content_base64 FROM benchmark_suite_task_attachments"
                        + " WHERE suite_id = ?",
                UUID.fromString(suiteId));
        Assertions.assertEquals(1, rows.size());
        Assertions.assertEquals("reference/etalon.md", rows.getFirst().get("FILE_NAME"));
        Assertions.assertEquals(
                java.util.Base64.getEncoder()
                        .encodeToString("тело эталона".getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                rows.getFirst().get("CONTENT_BASE64"));
    }

    @Test
    void createRejectsDuplicateFlowPin() throws Exception {
        Map<String, Object> body = createBody("Дубль пина");
        body.put("variants", List.of(
                Map.of("label", "A", "flowCanonicalName", "bench-candidate-a@1.0", "flowVersion", "1.0"),
                Map.of("label", "B", "flowCanonicalName", "bench-candidate-a@1.0", "flowVersion", "1.0")));
        postJson("/api/benchmark/suites", body)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("validation_error"));
    }

    @Test
    void createRequiresIdempotencyKey() throws Exception {
        mockMvc.perform(post("/api/benchmark/suites")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(createBody("Без ключа"))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void suiteNotFoundIs404() throws Exception {
        mockMvc.perform(get("/api/benchmark/suites/{id}", UUID.randomUUID())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
    }

    @Test
    void suitesRequireAuthentication() throws Exception {
        mockMvc.perform(get("/api/benchmark/suites"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void suitesForbiddenForTeamMember() throws Exception {
        Team team = createTeam("bench-viewers");
        createTeamUser("bench-member", "bench-pass", TeamRole.TEAM_MEMBER, team.getId());
        String memberToken = login("bench-member", "bench-pass");

        mockMvc.perform(get("/api/benchmark/suites")
                        .header("Authorization", "Bearer " + memberToken))
                .andExpect(status().isForbidden());
    }

    // ── отмена ────────────────────────────────────────────────────────────────

    @Test
    void cancelMarksSuiteCancelledAndRepeatCancelIsNoop() throws Exception {
        var suite = seedRunningSuite();
        var pending = seedCell(suite, "cand-a", task, BenchCellStatus.PENDING, null);
        postJson("/api/benchmark/suites/{id}/cancel", suite.getId(), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("cancelled"));
        postJson("/api/benchmark/suites/{id}/cancel", suite.getId(), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("cancelled"));
        // контракт отмены: неначатые клетки терминальны, а не вечный pending
        var skipped = cellJpa.findById(pending.getId()).orElseThrow();
        org.junit.jupiter.api.Assertions.assertEquals(BenchCellStatus.SKIPPED, skipped.getStatus());
    }

    @Test
    void cancelOfTerminalSuiteConflicts() throws Exception {
        var suite = seedRunningSuite();
        suiteJpa.findById(suite.getId()).ifPresent(fresh -> {
            fresh.setStatus(BenchSuiteStatus.COMPLETED);
            suiteJpa.save(fresh);
        });
        postJson("/api/benchmark/suites/{id}/cancel", suite.getId(), null)
                .andExpect(status().isConflict());
    }

    // ── rerun клетки и судьи ──────────────────────────────────────────────────

    @Test
    void cellRerunBumpsAttemptAndResetsJudgeAndRunFields() throws Exception {
        var suite = seedRunningSuite();
        var cell = seedCell(suite, "cand-a", task, BenchCellStatus.DONE,
                "[{\"key\":\"Корректность\",\"score\":4.0}]");
        cell.setRunId(UUID.randomUUID());
        cell.setJudgeRunId(UUID.randomUUID());
        cell.setTokIn(1234L);
        cell.setDurationMs(5678L);
        cellJpa.save(cell);

        postJson("/api/benchmark/suites/{id}/cells/{cellId}/rerun", suite.getId(), cell.getId(), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("pending"))
                .andExpect(jsonPath("$.data.attempt").value(2))
                .andExpect(jsonPath("$.data.runId").doesNotExist());

        var fresh = cellJpa.findById(cell.getId()).orElseThrow();
        org.junit.jupiter.api.Assertions.assertNull(fresh.getRunId());
        org.junit.jupiter.api.Assertions.assertNull(fresh.getJudgeRunId());
        org.junit.jupiter.api.Assertions.assertNull(fresh.getJudgeOut());
        org.junit.jupiter.api.Assertions.assertNull(fresh.getTokIn());
        org.junit.jupiter.api.Assertions.assertNull(fresh.getDurationMs());
    }

    @Test
    void cellRerunConflictsOnNonTerminalCell() throws Exception {
        var suite = seedRunningSuite();
        var running = seedCell(suite, "cand-a", task, BenchCellStatus.RUNNING, null);
        postJson("/api/benchmark/suites/{id}/cells/{cellId}/rerun", suite.getId(), running.getId(), null)
                .andExpect(status().isConflict());

        var done = seedCell(suite, "cand-b", task, BenchCellStatus.DONE, null);
        suiteJpa.findById(suite.getId()).ifPresent(fresh -> {
            fresh.setStatus(BenchSuiteStatus.CANCELLED);
            suiteJpa.save(fresh);
        });
        // рерун терминального сьюта оживляет его: advanceSuite закрывает сьют через
        // секунды после последней клетки — иначе кнопка перезапуска навсегда давала бы 409
        postJson("/api/benchmark/suites/{id}/cells/{cellId}/rerun", suite.getId(), done.getId(), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("pending"));
        var freshSuite = suiteJpa.findById(suite.getId()).orElseThrow();
        org.junit.jupiter.api.Assertions.assertEquals(BenchSuiteStatus.RUNNING, freshSuite.getStatus());
    }

    @Test
    void judgeRerunInvalidatesCacheByPackHashAndKeepsRunFacts() throws Exception {
        var suite = seedRunningSuite();
        var cell = seedCell(suite, "cand-a", task, BenchCellStatus.DONE,
                "[{\"key\":\"Корректность\",\"score\":4.0}]");
        UUID runId = UUID.randomUUID();
        cell.setRunId(runId);
        cell.setJudgePackHash("sha256:pack-1");
        cell.setTokIn(1234L);
        cell.setDurationMs(5678L);
        cellJpa.save(cell);
        jdbcTemplate.update("""
                        INSERT INTO benchmark_judge_cache (id, task_hash, judge_flow, verdict, created_at)
                        VALUES (?, 'sha256:pack-1', 'bench-judge@1.0', '[]', ?)
                        """,
                UUID.randomUUID(), java.sql.Timestamp.from(java.time.Instant.now()));

        postJson("/api/benchmark/suites/{id}/cells/{cellId}/judge/rerun", suite.getId(), cell.getId(), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("evaluating"))
                .andExpect(jsonPath("$.data.runId").value(runId.toString()))
                .andExpect(jsonPath("$.data.metrics.tokIn").value(1234))
                .andExpect(jsonPath("$.data.metrics.durationMs").value(5678))
                .andExpect(jsonPath("$.data.judgeOut").isEmpty());

        Integer cacheRows = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM benchmark_judge_cache WHERE task_hash = 'sha256:pack-1'", Integer.class);
        org.junit.jupiter.api.Assertions.assertEquals(0, cacheRows, "judge cache entry must be invalidated by pack hash");
    }

    @Test
    void judgeRerunWithoutPackHashStillGoesEvaluating() throws Exception {
        var suite = seedRunningSuite();
        var cell = seedCell(suite, "cand-a", task, BenchCellStatus.DONE,
                "[{\"key\":\"Корректность\",\"score\":4.0}]");
        cell.setRunId(UUID.randomUUID());
        cellJpa.save(cell);

        postJson("/api/benchmark/suites/{id}/cells/{cellId}/judge/rerun", suite.getId(), cell.getId(), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("evaluating"));
    }

    @Test
    void judgeRerunConflictsOnTerminalSuiteAndNonTerminalCell() throws Exception {
        var suite = seedRunningSuite();
        var running = seedCell(suite, "cand-a", task, BenchCellStatus.RUNNING, null);
        running.setRunId(UUID.randomUUID());
        cellJpa.save(running);
        postJson("/api/benchmark/suites/{id}/cells/{cellId}/judge/rerun", suite.getId(), running.getId(), null)
                .andExpect(status().isConflict());

        var done = seedCell(suite, "cand-b", task, BenchCellStatus.DONE, null);
        suiteJpa.findById(suite.getId()).ifPresent(fresh -> {
            fresh.setStatus(BenchSuiteStatus.COMPLETED);
            suiteJpa.save(fresh);
        });
        postJson("/api/benchmark/suites/{id}/cells/{cellId}/judge/rerun", suite.getId(), done.getId(), null)
                .andExpect(status().isConflict());
    }

    // ── override квадрата судьи ───────────────────────────────────────────────

    @Test
    void overrideRequiresCommentWhenScoreDiffersFromEtalon() throws Exception {
        var suite = seedRunningSuite();
        var cell = seedCell(suite, "cand-a", task, BenchCellStatus.DONE,
                "[{\"key\":\"Корректность\",\"score\":4.0}]");

        Map<String, Object> withoutComment = Map.of("metricKey", "Корректность", "score", 3.0);
        postJson("/api/benchmark/suites/{id}/cells/{cellId}/override", suite.getId(), cell.getId(), withoutComment)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("validation_error"));

        Map<String, Object> outOfScale = Map.of("metricKey", "Корректность", "score", 7.0, "comment", "выше шкалы");
        postJson("/api/benchmark/suites/{id}/cells/{cellId}/override", suite.getId(), cell.getId(), outOfScale)
                .andExpect(status().isBadRequest());
    }

    @Test
    void overrideWithoutScoreOrUnknownMetricIsRejected() throws Exception {
        var suite = seedRunningSuite();
        var cell = seedCell(suite, "cand-a", task, BenchCellStatus.DONE,
                "[{\"key\":\"Корректность\",\"score\":4.0}]");

        mockMvc.perform(post("/api/benchmark/suites/{id}/cells/{cellId}/override", suite.getId(), cell.getId())
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"metricKey\":\"Корректность\"}"))
                .andExpect(status().isBadRequest());

        Map<String, Object> unknownMetric =
                Map.of("metricKey", "Нет такой метрики", "score", 4.0, "comment", "обоснование");
        postJson("/api/benchmark/suites/{id}/cells/{cellId}/override", suite.getId(), cell.getId(), unknownMetric)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("validation_error"));
    }

    @Test
    void overrideMarksRecordHumanWithAuthorAndAgg() throws Exception {
        var suite = seedRunningSuite();
        var cell = seedCell(suite, "cand-a", task, BenchCellStatus.DONE,
                "[{\"key\":\"Корректность\",\"score\":4.0}]");

        Map<String, Object> withComment =
                Map.of("metricKey", "Корректность", "score", 3.0, "comment", "пропущен кейс бюджета");
        postJson("/api/benchmark/suites/{id}/cells/{cellId}/override", suite.getId(), cell.getId(), withComment)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(cell.getId().toString()))
                .andExpect(jsonPath("$.data.judgeOut[0].human").value(true))
                .andExpect(jsonPath("$.data.judgeOut[0].author").value("human:" + username()))
                .andExpect(jsonPath("$.data.judgeOut[0].score").value(3.0))
                .andExpect(jsonPath("$.data.agg").value(3.0));
    }

    @Test
    void overrideOnCellWithoutVerdictConflicts() throws Exception {
        var suite = seedRunningSuite();
        var skipped = seedCell(suite, "cand-a", task, BenchCellStatus.SKIPPED, null);

        Map<String, Object> body =
                Map.of("metricKey", "Корректность", "score", 4.0, "comment", "обоснование");
        postJson("/api/benchmark/suites/{id}/cells/{cellId}/override", suite.getId(), skipped.getId(), body)
                .andExpect(status().isConflict());
    }

    // ── экспорт ───────────────────────────────────────────────────────────────

    @Test
    void exportStreamsAttachmentAndRejectsUnknownFormat() throws Exception {
        var suite = seedRunningSuite();
        seedCell(suite, "cand-a", task, BenchCellStatus.DONE, "[{\"key\":\"Корректность\",\"score\":4.0}]");

        mockMvc.perform(get("/api/benchmark/suites/{id}/export", suite.getId())
                        .param("format", "summary_csv")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.startsWith("attachment")));

        mockMvc.perform(get("/api/benchmark/suites/{id}/export", suite.getId())
                        .param("format", "xls")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest());
    }

    // ── серверные фильтры реестра ─────────────────────────────────────────────

    @Test
    void registryFiltersByStatusProjectIdAndDerivedEvaluating() throws Exception {
        var running = seedRunningSuite();
        seedCell(running, "cand-a", task, BenchCellStatus.PENDING, null);

        var evaluating = seedRunningSuite();
        seedCell(evaluating, "cand-a", task, BenchCellStatus.EVALUATING, null);

        var completed = seedRunningSuite();
        seedCell(completed, "cand-a", task, BenchCellStatus.DONE, "[{\"key\":\"Корректность\",\"score\":4.0}]");
        seedCell(completed, "cand-b", task, BenchCellStatus.DONE, "[{\"key\":\"Корректность\",\"score\":5.0}]");
        suiteJpa.findById(completed.getId()).ifPresent(fresh -> {
            fresh.setStatus(BenchSuiteStatus.COMPLETED);
            suiteJpa.save(fresh);
        });

        mockMvc.perform(get("/api/benchmark/suites").param("status", "running")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                // db-статус RUNNING покрывает и производный evaluating (фильтр только по статусу сьюта)
                .andExpect(jsonPath("$.data.length()").value(2));

        mockMvc.perform(get("/api/benchmark/suites").param("status", "EVALUATING")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(evaluating.getId().toString()))
                .andExpect(jsonPath("$.data[0].status").value("evaluating"));

        mockMvc.perform(get("/api/benchmark/suites").param("status", "completed")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(completed.getId().toString()))
                .andExpect(jsonPath("$.data[0].doneCount").value(2))
                .andExpect(jsonPath("$.data[0].avgByCand[0]").value(4.0));

        mockMvc.perform(get("/api/benchmark/suites").param("status", "bogus")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/benchmark/suites").queryParam("projectId", project.getId().toString())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(3));
        mockMvc.perform(get("/api/benchmark/suites").queryParam("projectId", UUID.randomUUID().toString())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    // ── needsHuman судьи доезжает до REST ─────────────────────────────────────

    @Test
    void detailExposesJudgeNeedsHumanAndAggregates() throws Exception {
        var suite = seedRunningSuite();
        String stored = ru.hgd.sdlc.application.benchmark.eval.BenchJudgeOut.toJson(List.of(
                new ru.hgd.sdlc.application.benchmark.port.result.JudgeOutRecord(
                        "Безопасность", null, "нужен человек", "no_etalon", true, null, null),
                new ru.hgd.sdlc.application.benchmark.port.result.JudgeOutRecord(
                        "Корректность", 4.0, null, null, null, null, null)));
        seedCell(suite, "cand-a", task, BenchCellStatus.DONE, stored);

        mockMvc.perform(get("/api/benchmark/suites/{id}", suite.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.cells[0].needsHuman").value(true))
                .andExpect(jsonPath("$.data.cells[0].judgeOut[0].needsHuman").value(true))
                .andExpect(jsonPath("$.data.cells[0].agg").value(4.0))
                .andExpect(jsonPath("$.data.doneCount").value(1))
                .andExpect(jsonPath("$.data.byCand[0]").value(1.0));

        String export = mockMvc.perform(get("/api/benchmark/suites/{id}/export", suite.getId())
                        .param("format", "judge_json")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        org.junit.jupiter.api.Assertions.assertTrue(export.contains("needsHuman"), export);
    }

    // ── хелперы ───────────────────────────────────────────────────────────────

    private String username() {
        return "test";
    }

    private org.springframework.test.web.servlet.ResultActions postJson(String path, Object body) throws Exception {
        return performPost(path, body);
    }

    private org.springframework.test.web.servlet.ResultActions postJson(String path, UUID id, Object body)
            throws Exception {
        return performPost(path, body, id);
    }

    private org.springframework.test.web.servlet.ResultActions postJson(
            String path, UUID id, UUID cellId, Object body) throws Exception {
        return performPost(path, body, id, cellId);
    }

    private org.springframework.test.web.servlet.ResultActions performPost(String path, Object body, Object... uriVars)
            throws Exception {
        var request = post(path, uriVars)
                .header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", UUID.randomUUID().toString());
        if (body != null) {
            request = request.contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(body));
        }
        return mockMvc.perform(request);
    }
}
