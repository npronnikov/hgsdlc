package ru.hgd.sdlc.benchmark.suite;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.benchmark.BenchTaskService;
import ru.hgd.sdlc.application.benchmark.port.out.BenchSuiteRepository;
import ru.hgd.sdlc.application.benchmark.port.out.BenchTaskRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.domain.benchmark.BenchTaskEntity;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Индексация каталога: task_hash покрывает вложения, удаление уважает FK клеток. */
class BenchTaskServiceIndexTest {

    private static final UUID PROJECT_ID = UUID.fromString("8f3c2a1e-6b0b-4c9a-9d2e-000000000001");
    private static final Instant NOW = Instant.parse("2026-09-12T10:00:00Z");

    @TempDir
    Path tasksDir;

    private final InMemoryTasks tasks = new InMemoryTasks();
    private final BenchSuiteRepository suiteRepository = Mockito.mock(BenchSuiteRepository.class);
    private final ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
    private final ClockPort clockPort = Mockito.mock(ClockPort.class);

    private BenchTaskService service;

    @BeforeEach
    void setUp() {
        service = new BenchTaskService(tasks, suiteRepository, projectRepository,
                new DefaultWorkspaceAdapter(), clockPort);
        Mockito.when(clockPort.now()).thenReturn(NOW);
        Mockito.when(suiteRepository.findTaskIdsReferencedByCells()).thenReturn(Set.of());
        Project project = Project.builder()
                .id(PROJECT_ID).name("bench").benchTasksDir(tasksDir.toString()).build();
        Mockito.when(projectRepository.findById(PROJECT_ID)).thenReturn(Optional.of(project));
    }

    @Test
    void taskHashChangesWhenAttachmentContentChanges() throws Exception {
        writeTaskYaml("fix-budget", "title: Починить округление\n", true);
        Files.writeString(tasksDir.resolve("fix-budget").resolve("spec.md"), "версия A", StandardCharsets.UTF_8);
        service.reindex(PROJECT_ID, tasksDir);
        String before = hashOf("fix-budget");

        Files.writeString(tasksDir.resolve("fix-budget").resolve("spec.md"), "версия B", StandardCharsets.UTF_8);
        service.reindex(PROJECT_ID, tasksDir);

        Assertions.assertNotEquals(before, hashOf("fix-budget"));
    }

    @Test
    void taskHashStableAcrossYamlReformatting() throws Exception {
        writeTaskYaml("fix-budget", "title:    \"Починить округление\"\n", true);
        Files.writeString(tasksDir.resolve("fix-budget").resolve("spec.md"), "spex", StandardCharsets.UTF_8);
        service.reindex(PROJECT_ID, tasksDir);
        String before = hashOf("fix-budget");

        writeTaskYaml("fix-budget", "title: Починить округление   \n", true);
        service.reindex(PROJECT_ID, tasksDir);

        Assertions.assertEquals(before, hashOf("fix-budget"));
    }

    @Test
    void loadTaskDetectsAttachmentDriftWithoutReindex() throws Exception {
        writeTaskYaml("fix-budget", "title: Починить округление\n", true);
        Files.writeString(tasksDir.resolve("fix-budget").resolve("spec.md"), "версия A", StandardCharsets.UTF_8);
        service.reindex(PROJECT_ID, tasksDir);
        UUID taskId = tasks.findByProjectIdAndTaskKey(PROJECT_ID, "fix-budget").orElseThrow().getId();

        Files.writeString(tasksDir.resolve("fix-budget").resolve("spec.md"), "версия B", StandardCharsets.UTF_8);

        ConflictException ex = Assertions.assertThrows(ConflictException.class,
                () -> service.loadTask(PROJECT_ID, taskId));
        Assertions.assertTrue(ex.getMessage().contains("drifted since index"), ex.getMessage());
    }

    @Test
    void reindexKeepsTaskReferencedBySuiteCell() throws Exception {
        writeTaskYaml("fix-budget", "title: A\n", false);
        writeTaskYaml("add-search", "title: B\n", false);
        service.reindex(PROJECT_ID, tasksDir);
        BenchTaskEntity referenced =
                tasks.findByProjectIdAndTaskKey(PROJECT_ID, "fix-budget").orElseThrow();
        Mockito.when(suiteRepository.findTaskIdsReferencedByCells()).thenReturn(Set.of(referenced.getId()));

        deleteRecursively(tasksDir.resolve("fix-budget"));
        deleteRecursively(tasksDir.resolve("add-search"));
        service.reindex(PROJECT_ID, tasksDir);

        Assertions.assertTrue(tasks.findByProjectIdAndTaskKey(PROJECT_ID, "fix-budget").isPresent());
        Assertions.assertTrue(tasks.findByProjectIdAndTaskKey(PROJECT_ID, "add-search").isEmpty());
    }

    /** Дубль пути вложения = дубль флэттнутого имени пака: ошибка парсинга, а не planning_error клеток. */
    @Test
    void duplicateAttachmentPathRejected() {
        String yaml = """
                schema: bench-task/1
                id: fix-budget
                title: T
                base_ref: main
                instruction: |
                  Сделай хорошо.
                attachments:
                  - path: spec.md
                  - path: spec.md
                """;

        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service.parse(yaml, "fix-budget"));

        Assertions.assertTrue(ex.getMessage().contains("duplicate attachment path"), ex.getMessage());
    }

    /** Имена судейского пака зарезервированы: ошибка на loadTask (старте сюита), не judge_failed. */
    @Test
    void reservedJudgePackNameRejectedAtTaskLoad() throws Exception {
        writeTaskYamlWithAttachmentPaths("fix-budget", "facts.json");
        service.reindex(PROJECT_ID, tasksDir);

        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service.loadTask(PROJECT_ID, taskIdOf("fix-budget")));

        Assertions.assertTrue(ex.getMessage().contains("reserved for judge pack"), ex.getMessage());
    }

    /** ':' в имени вложения проходит сегментную проверку пути, но нелегален в user-file рана. */
    @Test
    void colonInAttachmentNameRejectedAtTaskLoad() throws Exception {
        writeTaskYamlWithAttachmentPaths("fix-budget", "spec:v2.md");
        service.reindex(PROJECT_ID, tasksDir);

        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service.loadTask(PROJECT_ID, taskIdOf("fix-budget")));

        Assertions.assertTrue(ex.getMessage().contains("invalid attachment file name"), ex.getMessage());
    }

    /** Разные пути, один флэттнутый регистронезависимый хвост → дубликат имени файла пака. */
    @Test
    void flattenedNameCollisionRejectedAtTaskLoad() throws Exception {
        writeTaskYamlWithAttachmentPaths("fix-budget", "a/b.md", "a__b.md");
        service.reindex(PROJECT_ID, tasksDir);

        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service.loadTask(PROJECT_ID, taskIdOf("fix-budget")));

        Assertions.assertTrue(ex.getMessage().contains("duplicate attachment file name"), ex.getMessage());
    }

    /** Не-UTF-8 текстовое вложение: задача не индексируется (сообщение с именем файла — в warn-логе). */
    @Test
    void nonUtf8TextAttachmentSkipsIndexing() throws Exception {
        writeTaskYamlWithAttachmentPaths("fix-budget", "notes.txt");
        Files.write(tasksDir.resolve("fix-budget").resolve("notes.txt"),
                "привет".getBytes(java.nio.charset.Charset.forName("windows-1251")));

        service.reindex(PROJECT_ID, tasksDir);

        Assertions.assertTrue(tasks.findByProjectIdAndTaskKey(PROJECT_ID, "fix-budget").isEmpty());
    }

    /** xls с 11 листами флэттнится в 11 csv — больше лимита user-files рана, отказ на loadTask. */
    @Test
    void xlsFlatteningBeyondPackFileCountRejected() throws Exception {
        writeTaskYamlWithAttachmentPaths("fix-budget", "report.xls");
        writeWorkbookWithSheets(tasksDir.resolve("fix-budget").resolve("report.xls"), 11);
        service.reindex(PROJECT_ID, tasksDir);

        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service.loadTask(PROJECT_ID, taskIdOf("fix-budget")));

        Assertions.assertTrue(ex.getMessage().contains("more than 10 files"), ex.getMessage());
    }

    private UUID taskIdOf(String taskKey) {
        return tasks.findByProjectIdAndTaskKey(PROJECT_ID, taskKey).orElseThrow().getId();
    }

    // ── эталон reference/ (judge-only, обязательный) ─────────────────────────

    /** Эталон входит в task_hash: правка без reindex = дрейф индекса. */
    @Test
    void referenceEditChangesTaskHash() throws Exception {
        writeTaskYaml("fix-budget", "title: Починить округление\n", false);
        writeReference("fix-budget", "чеклист А");
        service.reindex(PROJECT_ID, tasksDir);
        String before = hashOf("fix-budget");

        writeReference("fix-budget", "чеклист Б");
        service.reindex(PROJECT_ID, tasksDir);

        Assertions.assertNotEquals(before, hashOf("fix-budget"));
    }

    /** Эталон обязателен: задача без reference/ невалидна и не индексируется (как битый task.yaml). */
    @Test
    void taskWithoutReferenceIsNotIndexed() throws Exception {
        writeTaskYaml("plain", "title: T\n", false);
        deleteRecursively(tasksDir.resolve("plain").resolve("reference"));

        service.reindex(PROJECT_ID, tasksDir);

        Assertions.assertTrue(tasks.findByProjectIdAndTaskKey(PROJECT_ID, "plain").isEmpty());
    }

    /** Пустая reference/ (нет ни одного учитываемого файла) — тоже невалидная задача. */
    @Test
    void emptyReferenceDirIsNotIndexed() throws Exception {
        writeTaskYaml("plain", "title: T\n", false);
        Path reference = tasksDir.resolve("plain").resolve("reference");
        deleteRecursively(reference);
        Files.createDirectories(reference);
        Files.writeString(reference.resolve(".hidden"), "скрытый — не эталон", StandardCharsets.UTF_8);

        service.reindex(PROJECT_ID, tasksDir);

        Assertions.assertTrue(tasks.findByProjectIdAndTaskKey(PROJECT_ID, "plain").isEmpty());
    }

    /** Правка эталона без reindex — дрейф: судейский кэш не должен протухать молча. */
    @Test
    void loadTaskDetectsReferenceDriftWithoutReindex() throws Exception {
        writeTaskYaml("fix-budget", "title: T\n", false);
        service.reindex(PROJECT_ID, tasksDir);
        UUID taskId = taskIdOf("fix-budget");

        writeReference("fix-budget", "версия B");

        ConflictException ex = Assertions.assertThrows(ConflictException.class,
                () -> service.loadTask(PROJECT_ID, taskId));
        Assertions.assertTrue(ex.getMessage().contains("drifted since index"), ex.getMessage());
    }

    /** loadTask отдаёт эталон для снапшота сьюта: имена reference/*, байты base64. */
    @Test
    void loadTaskReturnsReferenceWithPrefixedNames() throws Exception {
        writeTaskYaml("fix-budget", "title: T\n", false);
        writeReference("fix-budget", "чеклист");
        service.reindex(PROJECT_ID, tasksDir);

        BenchTaskService.TaskDetail detail = service.loadTask(PROJECT_ID, taskIdOf("fix-budget"));
        Assertions.assertEquals(1, detail.referenceFiles().size());
        Assertions.assertEquals("reference/etalon.md", detail.referenceFiles().getFirst().name());
        Assertions.assertEquals("чеклист", new String(
                java.util.Base64.getDecoder().decode(detail.referenceFiles().getFirst().contentBase64()),
                StandardCharsets.UTF_8));
    }

    /** Вложение с путём reference/ зарезервировано: понятная ошибка парсинга, задача не индексируется. */
    @Test
    void attachmentPathUnderReferenceDirRejected() {
        String yaml = """
                schema: bench-task/1
                id: fix-budget
                title: T
                base_ref: main
                instruction: |
                  Сделай хорошо.
                attachments:
                  - path: reference/etalon.md
                """;

        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service.parse(yaml, "fix-budget"));

        Assertions.assertTrue(ex.getMessage().contains("reserved for reference files"), ex.getMessage());
    }

    /** Вложение с флэттнутым именем reference__* бьётся с эталоном — отказ на loadTask. */
    @Test
    void referencePackNameCollisionWithAttachmentRejected() throws Exception {
        writeTaskYamlWithAttachmentPaths("fix-budget", "reference__etalon.md");
        writeReference("fix-budget", "конфликт");
        service.reindex(PROJECT_ID, tasksDir);

        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service.loadTask(PROJECT_ID, taskIdOf("fix-budget")));
        Assertions.assertTrue(ex.getMessage().contains("duplicate attachment file name"), ex.getMessage());
    }

    /** Живой просмотр эталона: UTF-8 содержимое; эталон, исчезнувший с диска, — 404. */
    @Test
    void getReferenceFilesReadsUtf8ContentAndMissingIs404() throws Exception {
        writeTaskYaml("fix-budget", "title: T\n", false);
        writeReference("fix-budget", "тело эталона");
        service.reindex(PROJECT_ID, tasksDir);

        List<BenchTaskService.ReferenceFileContent> files =
                service.getReferenceFiles(PROJECT_ID, taskIdOf("fix-budget"));
        Assertions.assertEquals(1, files.size());
        Assertions.assertEquals("etalon.md", files.getFirst().name());
        Assertions.assertEquals("тело эталона", files.getFirst().content());

        deleteRecursively(tasksDir.resolve("fix-budget").resolve("reference"));
        org.junit.jupiter.api.Assertions.assertThrows(NotFoundException.class,
                () -> service.getReferenceFiles(PROJECT_ID, taskIdOf("fix-budget")));
    }

    /** Не-UTF-8 эталон: задача не индексируется (дисциплина текстовых вложений). */
    @Test
    void nonUtf8ReferenceFileSkipsIndexing() throws Exception {
        writeTaskYaml("fix-budget", "title: T\n", false);
        Files.write(tasksDir.resolve("fix-budget").resolve("reference").resolve("etalon.md"),
                "эталон".getBytes(java.nio.charset.Charset.forName("windows-1251")));

        service.reindex(PROJECT_ID, tasksDir);

        Assertions.assertTrue(tasks.findByProjectIdAndTaskKey(PROJECT_ID, "fix-budget").isEmpty());
    }

    private void writeTaskYamlWithAttachmentPaths(String taskKey, String... paths) throws Exception {
        Path dir = tasksDir.resolve(taskKey);
        Files.createDirectories(dir);
        StringBuilder yaml = new StringBuilder("""
                schema: bench-task/1
                id: %s
                title: T
                base_ref: main
                instruction: |
                  Сделай хорошо.
                attachments:
                """.formatted(taskKey));
        for (String path : paths) {
            yaml.append("  - path: ").append(path).append('\n');
            Path target = dir.resolve(path);
            if (target.getParent() != null) {
                Files.createDirectories(target.getParent());
            }
            Files.writeString(target, "x", StandardCharsets.UTF_8);
        }
        Files.writeString(dir.resolve("task.yaml"), yaml, StandardCharsets.UTF_8);
        writeReference(taskKey, "эталон");
    }

    private static void writeWorkbookWithSheets(Path target, int sheetCount) throws Exception {
        org.apache.poi.ss.usermodel.Workbook workbook = new org.apache.poi.hssf.usermodel.HSSFWorkbook();
        for (int index = 0; index < sheetCount; index++) {
            org.apache.poi.ss.usermodel.Sheet sheet = workbook.createSheet("Sheet" + index);
            org.apache.poi.ss.usermodel.Row row = sheet.createRow(0);
            row.createCell(0).setCellValue("v" + index);
        }
        try (java.io.OutputStream out = Files.newOutputStream(target)) {
            workbook.write(out);
        }
        workbook.close();
    }

    private String hashOf(String taskKey) {
        return tasks.findByProjectIdAndTaskKey(PROJECT_ID, taskKey).orElseThrow().getTaskHash();
    }

    private void writeTaskYaml(String taskKey, String titleLine, boolean withAttachment) throws Exception {
        Path dir = tasksDir.resolve(taskKey);
        Files.createDirectories(dir);
        StringBuilder yaml = new StringBuilder("""
                schema: bench-task/1
                id: %s
                """.formatted(taskKey));
        yaml.append(titleLine);
        yaml.append("base_ref: main\n");
        yaml.append("instruction: |\n  Сделай хорошо.\n");
        if (withAttachment) {
            yaml.append("attachments:\n  - path: spec.md\n");
        }
        Files.writeString(dir.resolve("task.yaml"), yaml, StandardCharsets.UTF_8);
        writeReference(taskKey, "эталон");
    }

    private void writeReference(String taskKey, String content) throws Exception {
        Path reference = tasksDir.resolve(taskKey).resolve("reference");
        Files.createDirectories(reference);
        Files.writeString(reference.resolve("etalon.md"), content, StandardCharsets.UTF_8);
    }

    private static void deleteRecursively(Path dir) throws Exception {
        try (var walk = Files.walk(dir)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
    }

    private static final class InMemoryTasks implements BenchTaskRepository {
        private final Map<UUID, BenchTaskEntity> rows = new LinkedHashMap<>();

        @Override
        public BenchTaskEntity save(BenchTaskEntity task) {
            rows.put(task.getId(), task);
            return task;
        }

        @Override
        public List<BenchTaskEntity> saveAll(Iterable<BenchTaskEntity> tasks) {
            List<BenchTaskEntity> saved = new ArrayList<>();
            tasks.forEach(task -> saved.add(save(task)));
            return saved;
        }

        @Override
        public Optional<BenchTaskEntity> findById(UUID id) {
            return Optional.ofNullable(rows.get(id));
        }

        @Override
        public List<BenchTaskEntity> findByProjectId(UUID projectId) {
            return rows.values().stream().filter(task -> task.getProjectId().equals(projectId)).toList();
        }

        @Override
        public Optional<BenchTaskEntity> findByProjectIdAndTaskKey(UUID projectId, String taskKey) {
            return rows.values().stream()
                    .filter(task -> task.getProjectId().equals(projectId) && task.getTaskKey().equals(taskKey))
                    .findFirst();
        }

        @Override
        public List<BenchTaskEntity> findByIdIn(Collection<UUID> ids) {
            return rows.values().stream().filter(task -> ids.contains(task.getId())).toList();
        }

        @Override
        public Map<UUID, Integer> countTasksPerProject() {
            Map<UUID, Integer> counts = new HashMap<>();
            for (BenchTaskEntity task : rows.values()) {
                counts.merge(task.getProjectId(), 1, Integer::sum);
            }
            return counts;
        }

        @Override
        public void delete(BenchTaskEntity task) {
            rows.remove(task.getId());
        }
    }
}
