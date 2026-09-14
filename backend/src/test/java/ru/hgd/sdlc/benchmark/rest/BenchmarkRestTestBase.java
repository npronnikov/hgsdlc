package ru.hgd.sdlc.benchmark.rest;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.adapters.persistence.benchmark.BenchCellJpaRepository;
import ru.hgd.sdlc.adapters.persistence.benchmark.BenchSuiteJpaRepository;
import ru.hgd.sdlc.adapters.persistence.benchmark.BenchTaskJpaRepository;
import ru.hgd.sdlc.application.benchmark.suite.BenchSuiteConfig;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.benchmark.BenchCellEntity;
import ru.hgd.sdlc.domain.benchmark.BenchCellStatus;
import ru.hgd.sdlc.domain.benchmark.BenchGatesMode;
import ru.hgd.sdlc.domain.benchmark.BenchTaskDiff;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteEntity;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteStatus;
import ru.hgd.sdlc.domain.benchmark.BenchTaskEntity;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class BenchmarkRestTestBase extends RuntimeIntegrationTestBase {

    @Autowired
    protected BenchTaskJpaRepository taskJpa;

    @Autowired
    protected BenchSuiteJpaRepository suiteJpa;

    @Autowired
    protected BenchCellJpaRepository cellJpa;

    protected String token;

    @BeforeEach
    protected void resetBenchmarkData() throws Exception {
        jdbcTemplate.execute("DELETE FROM benchmark_suite_task_attachments");
        jdbcTemplate.execute("DELETE FROM benchmark_suite_cells");
        jdbcTemplate.execute("DELETE FROM benchmark_suites");
        jdbcTemplate.execute("DELETE FROM benchmark_tasks");
        jdbcTemplate.execute("DELETE FROM benchmark_judge_cache");
        resetRuntimeData();
        token = loginAsTestUser();
    }

    protected BenchTaskEntity seedTask(UUID projectId, String taskKey, BenchTaskDiff diff, List<String> tags) {
        return taskJpa.save(BenchTaskEntity.builder()
                .id(UUID.randomUUID())
                .projectId(projectId)
                .taskKey(taskKey)
                .title("Задача " + taskKey)
                .tags(tags)
                .diff(diff)
                .taskHash("sha256-" + taskKey)
                .sourcePath("/bench-tasks/" + taskKey + "/task.yaml")
                .indexedAt(Instant.now())
                .build());
    }

    /** Сьют с конфигом ровно в том виде, в котором его пишет сервис старта (BenchSuiteConfig.write). */
    protected BenchSuiteEntity seedSuite(
            Project project,
            List<BenchSuiteConfig.Variant> variants,
            List<BenchTaskEntity> tasks,
            BenchGatesMode gates,
            String judgeCanonical,
            String judgeVersion
    ) {
        Map<String, BenchSuiteConfig.TaskSnapshot> taskSnapshots = new LinkedHashMap<>();
        for (BenchTaskEntity task : tasks) {
            taskSnapshots.put(task.getId().toString(), new BenchSuiteConfig.TaskSnapshot(
                    task.getTaskKey(), task.getTitle(), "main", null, task.getTaskHash(),
                    "инструкция задачи " + task.getTaskKey(), List.of()));
        }
        BenchSuiteConfig config = new BenchSuiteConfig(
                BenchSuiteConfig.SCHEMA,
                variants,
                taskSnapshots,
                new BenchSuiteConfig.Judge(judgeCanonical, judgeVersion, null));
        return suiteJpa.save(BenchSuiteEntity.builder()
                .id(UUID.randomUUID())
                .name("Сьют " + UUID.randomUUID())
                .projectId(project.getId())
                .status(BenchSuiteStatus.RUNNING)
                .gates(gates)
                .judgeFlow(judgeCanonical + "@" + judgeVersion)
                .createdBy("test")
                .createdAt(Instant.now())
                .configJson(BenchSuiteConfig.write(config))
                .build());
    }

    protected BenchCellEntity seedCell(
            BenchSuiteEntity suite,
            String variantKey,
            BenchTaskEntity task,
            BenchCellStatus status,
            String judgeOutJson
    ) {
        return cellJpa.save(BenchCellEntity.builder()
                .id(UUID.randomUUID())
                .suiteId(suite.getId())
                .variantKey(variantKey)
                .taskId(task.getId())
                .attempt(1)
                .status(status)
                .judgeOut(judgeOutJson)
                .build());
    }

    protected static BenchSuiteConfig.Variant variant(int ordinal, String key, String label, String canonical, String version) {
        return new BenchSuiteConfig.Variant(ordinal, key, label, canonical, version, null);
    }

    /** Живой task.yaml на диске (контракт bench-task/1) + обязательный reference/ — индексируется через PUT tasks-dir. */
    protected void writeTaskYaml(Path tasksDir, String taskKey, String difficulty, List<String> tags) throws IOException {
        writeTaskYaml(tasksDir, taskKey, difficulty, tags, Map.of());
    }

    /** Вариант с вложениями: path → содержимое файла (файл пишется рядом с task.yaml). */
    protected void writeTaskYaml(
            Path tasksDir, String taskKey, String difficulty, List<String> tags,
            Map<String, String> attachments) throws IOException {
        Path dir = tasksDir.resolve(taskKey);
        Files.createDirectories(dir);
        StringBuilder yaml = new StringBuilder("""
                schema: bench-task/1
                id: %s
                title: Задача %s
                base_ref: main
                difficulty: %s
                """.formatted(taskKey, taskKey, difficulty));
        if (tags != null && !tags.isEmpty()) {
            yaml.append("tags: [").append(String.join(", ", tags)).append("]\n");
        }
        if (attachments != null && !attachments.isEmpty()) {
            yaml.append("attachments:\n");
            for (String path : attachments.keySet()) {
                yaml.append("  - path: ").append(path).append('\n');
            }
        }
        yaml.append("instruction: |\n  Выполни задачу ").append(taskKey).append(".\n");
        Files.writeString(dir.resolve("task.yaml"), yaml, StandardCharsets.UTF_8);
        if (attachments != null) {
            for (Map.Entry<String, String> attachment : attachments.entrySet()) {
                Path file = dir.resolve(attachment.getKey()).normalize();
                Files.createDirectories(file.getParent());
                Files.writeString(file, attachment.getValue(), StandardCharsets.UTF_8);
            }
        }
        writeReference(tasksDir, taskKey, "эталон задачи " + taskKey);
    }

    /** Обязательный эталон задачи: reference/etalon.md. */
    protected void writeReference(Path tasksDir, String taskKey, String content) throws IOException {
        Path reference = tasksDir.resolve(taskKey).resolve("reference");
        Files.createDirectories(reference);
        Files.writeString(reference.resolve("etalon.md"), content, StandardCharsets.UTF_8);
    }

    /** Публикованный флоу с продакшн-конвенцией каталога: canonical_name = flowId@1.0. */
    protected FlowVersion seedPublishedFlow(String flowId) {
        String yaml = """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Bench Flow
                status: published
                start_node_id: complete

                nodes:
                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
        return createPublishedFlow(flowId, yaml, "complete");
    }
}
