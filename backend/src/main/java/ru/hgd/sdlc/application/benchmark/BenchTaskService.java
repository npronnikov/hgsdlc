package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.benchmark.port.out.BenchSuiteRepository;
import ru.hgd.sdlc.application.benchmark.port.out.BenchTaskRepository;
import ru.hgd.sdlc.application.benchmark.port.result.BenchProjectView;
import ru.hgd.sdlc.application.benchmark.port.result.BenchTaskView;
import ru.hgd.sdlc.application.benchmark.result.BenchTaskModel;
import ru.hgd.sdlc.application.shared.security.SecretRedactor;
import ru.hgd.sdlc.application.execution.service.OfficeTextExtractor;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.application.shared.validation.ViolationWire;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ValidationViolation;
import ru.hgd.sdlc.domain.shared.ViolationCodes;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import ru.hgd.sdlc.domain.benchmark.BenchTaskDiff;
import ru.hgd.sdlc.domain.benchmark.BenchTaskEntity;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Каталог задач бенчмарка: каталог-директория проекта (projects.bench_tasks_dir) →
 * индексация в benchmark_tasks (find-or-create по project+task_key, task_hash = sha256
 * нормализованного yaml + всех вложений: имя+байты + файлов reference/: имя+байты).
 * Эталон reference/ обязателен: задача без него невалидна (warn-лог + пропуск, как у
 * битого task.yaml). Чтение файлов — только через readFileSecurely.
 */
@Service
public class BenchTaskService {

    public static final String SCHEMA_VERSION = "bench-task/1";
    public static final Pattern TASK_ID_PATTERN = Pattern.compile("^[a-z0-9-]{1,64}$");

    /** Подпапка задачи с эталонным решением (judge-only): конвенция каталога, ключей в task.yaml нет. */
    public static final String REFERENCE_DIR = "reference";
    /** Префикс имён эталона в снапшоте сьюта/паке судьи: дискриминатор «кандидат этого не получает». */
    public static final String REFERENCE_PREFIX = "reference/";

    private static final Logger log = LoggerFactory.getLogger(BenchTaskService.class);
    private static final long MAX_TASK_YAML_READ_BYTES = 256L * 1024;
    private static final long MAX_ATTACHMENT_FILE_BYTES = 5L * 1024 * 1024;
    private static final long MAX_ATTACHMENT_TOTAL_BYTES = 10L * 1024 * 1024;
    private static final Set<String> ALLOWED_ATTACHMENT_EXTENSIONS =
            Set.of("md", "txt", "json", "xml", "xsd", "yaml", "yml", "docx", "doc", "xlsx", "xls");
    private static final Set<String> TEXT_ATTACHMENT_EXTENSIONS =
            Set.of("md", "txt", "json", "xml", "xsd", "yaml", "yml");

    private static final Pattern TAG_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9-]{0,63}$");
    private static final int MAX_TAGS = 16;
    private static final int MAX_ATTACHMENTS = 10;
    private static final int MAX_INSTRUCTION_BYTES = 32 * 1024;
    private static final Set<String> DIFFICULTIES = Set.of("easy", "medium", "hard");

    // флэттнутые вложения = userFiles рана: лимиты зеркалят RunUserFileService (10 файлов,
    // 5MB/файл, 10MB всего), 0.5MB запаса — под task-snapshot.yaml + diff-candidate.txt + facts.json судьи
    private static final int MAX_PACK_FILES = 10;
    private static final long MAX_PACK_FILE_BYTES = 5L * 1024 * 1024;
    private static final long MAX_PACK_TOTAL_BYTES = 10L * 1024 * 1024 - 512 * 1024;
    private static final int MAX_PACK_NAME_CHARS = 200;
    private static final Set<String> RESERVED_JUDGE_PACK_NAMES =
            Set.of("task-snapshot.yaml", "diff-candidate.txt", "facts.json");

    // строгий к опечаткам, но терпит legacy-секции сброшенной модели (eval/launch/project/expected/source)
    private static final Set<String> KNOWN_TOP_LEVEL_KEYS = Set.of(
            "schema", "id", "title", "project", "base_ref", "tags", "difficulty",
            "instruction", "attachments", "expected", "eval", "launch", "source", "judge");

    // judge-контракт: строгий разбор по сырому узлу — модель привязывается толерантно
    private static final Set<String> JUDGE_SECTION_KEYS = Set.of("metrics");
    private static final Set<String> JUDGE_METRIC_KEYS = Set.of("key", "what");
    private static final int MAX_JUDGE_METRICS = 10;
    private static final int MAX_JUDGE_METRIC_KEY_CHARS = 64;
    private static final int MAX_JUDGE_METRIC_WHAT_CHARS = 400;

    // STRICT: задвоенный top-level ключ (instruction/base_ref/...) — опечатка, а не last-wins
    private static final ObjectMapper YAML;
    static {
        org.yaml.snakeyaml.LoaderOptions loaderOptions = new org.yaml.snakeyaml.LoaderOptions();
        loaderOptions.setAllowDuplicateKeys(false);
        YAML = new ObjectMapper(YAMLFactory.builder().loaderOptions(loaderOptions).build())
                .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
    }

    // Полосатые локи переиндексации вместо статической ConcurrentMap<UUID,Object>: старая карта росла
    // по одному монитору на каждый проект (computeIfAbsent без удаления) и переживала удаление проекта
    // и пересоздание контекста — неограниченная static-карта (утечка wf_68069663 #9). Один и тот же
    // projectId всегда попадает на одну и ту же полосу → взаимное исключение по проекту сохранено;
    // разные проекты изредка делят полосу — это лишь избыточная сериализация, память константна.
    private static final int REINDEX_LOCK_STRIPE_COUNT = 64;
    private static final Object[] REINDEX_LOCK_STRIPES = preallocateLockStripes();

    private static Object[] preallocateLockStripes() {
        Object[] stripes = new Object[REINDEX_LOCK_STRIPE_COUNT];
        for (int i = 0; i < REINDEX_LOCK_STRIPE_COUNT; i++) {
            stripes[i] = new Object();
        }
        return stripes;
    }

    private final BenchTaskRepository taskRepository;
    private final BenchSuiteRepository suiteRepository;
    private final ProjectRepository projectRepository;
    private final WorkspacePort workspacePort;
    private final ClockPort clockPort;

    public BenchTaskService(
            BenchTaskRepository taskRepository,
            BenchSuiteRepository suiteRepository,
            ProjectRepository projectRepository,
            WorkspacePort workspacePort,
            ClockPort clockPort
    ) {
        this.taskRepository = taskRepository;
        this.suiteRepository = suiteRepository;
        this.projectRepository = projectRepository;
        this.workspacePort = workspacePort;
        this.clockPort = clockPort;
    }

    public List<BenchProjectView> listProjectsWithTasks() {
        Map<UUID, Integer> countsPerProject = taskRepository.countTasksPerProject();
        List<BenchProjectView> result = new ArrayList<>();
        for (Project project : projectRepository.findAllByOrderByUpdatedAtDesc()) {
            Integer count = countsPerProject.get(project.getId());
            if (count != null && count > 0) {
                result.add(new BenchProjectView(project.getId(), project.getName(), count));
            }
        }
        result.sort(Comparator.comparing(BenchProjectView::name, String.CASE_INSENSITIVE_ORDER));
        return result;
    }

    public List<BenchTaskView> listTasks(UUID projectId) {
        requireProject(projectId);
        return taskRepository.findByProjectId(projectId).stream()
                .sorted(Comparator.comparing(BenchTaskEntity::getTaskKey))
                .map(task -> new BenchTaskView(
                        task.getId(),
                        task.getTaskKey(),
                        task.getTitle(),
                        task.getTags() == null ? List.of() : task.getTags(),
                        task.getDiff().name().toLowerCase(Locale.ROOT)))
                .toList();
    }

    /** Текущий каталог задач проекта (null — не настроен); путь ФС — только ролям бенчмарка. */
    public String getProjectTasksDir(UUID projectId) {
        return requireProject(projectId).getBenchTasksDir();
    }

    /** Пустое значение сбрасывает каталог (валидация каталога и переиндексация — здесь же). */
    public IndexReport setProjectTasksDir(UUID projectId, String benchTasksDir, String actorUsername) {
        Project project = requireProject(projectId);
        String normalized = benchTasksDir == null ? "" : benchTasksDir.trim();
        if (normalized.isEmpty()) {
            project.setBenchTasksDir(null);
            projectRepository.save(project);
            return null;
        }
        Path dir = Path.of(normalized).toAbsolutePath().normalize();
        if (!workspacePort.isDirectory(dir)) {
            throw new ValidationException("bench tasks directory not found: " + dir);
        }
        // сначала индекс: если каталог не читается, путь не сохраняем (не остаёмся с протухшим индексом)
        IndexReport report = reindex(projectId, dir);
        project.setBenchTasksDir(dir.toString());
        projectRepository.save(project);
        return report;
    }

    /**
     * Переиндексация каталога проекта: find-or-create по (project, task_key), поля
     * обновляются по месту; задачи, чья директория исчезла из каталога, удаляются из
     * индекса — кроме связанных с клетками экспериментов (FK benchmark_suite_cells без
     * ON DELETE; такую задачу держит в индексе loadTask-дрейф). Битые task.yaml НЕ
     * удаляют индекс. Пер-проектный лок (полоса фиксированного массива, без роста
     * памяти) убирает гонку дублей (project_id, task_key).
     */
    public IndexReport reindex(UUID projectId, Path dir) {
        Object lock = REINDEX_LOCK_STRIPES[
                Math.floorMod(projectId.hashCode(), REINDEX_LOCK_STRIPE_COUNT)];
        synchronized (lock) {
            return reindexLocked(projectId, dir);
        }
    }

    private IndexReport reindexLocked(UUID projectId, Path dir) {
        Instant now = clockPort.now();
        List<Path> children;
        try {
            children = workspacePort.listDirectChildren(dir);
        } catch (IOException ex) {
            throw new ValidationException("Failed to scan bench tasks directory: " + dir);
        }
        List<BenchTaskEntity> updated = new ArrayList<>();
        List<IndexReport.IndexError> errors = new ArrayList<>();
        int scanned = 0;
        Set<String> dirsOnDisk = new java.util.HashSet<>();
        for (Path child : children) {
            if (!workspacePort.isDirectory(child)) {
                continue;
            }
            String taskKey = child.getFileName().toString();
            if (!TASK_ID_PATTERN.matcher(taskKey).matches()) {
                continue;
            }
            scanned++;
            dirsOnDisk.add(taskKey);
            ParseResult parsed = parseTaskDir(dir, taskKey);
            if (parsed.error() != null) {
                errors.add(parsed.error());
                continue;
            }
            updated.add(upsert(projectId, taskKey, parsed.parsed(), dir.resolve(taskKey), now));
        }
        taskRepository.saveAll(updated);
        Set<UUID> referencedTaskIds = suiteRepository.findTaskIdsReferencedByCells();
        for (BenchTaskEntity existing : taskRepository.findByProjectId(projectId)) {
            if (!dirsOnDisk.contains(existing.getTaskKey())
                    && !referencedTaskIds.contains(existing.getId())) {
                taskRepository.delete(existing);
            }
        }
        return IndexReport.of(scanned, updated.size(), errors);
    }

    /**
     * Полная задача для снимка сюита: перечитывает task.yaml, сверяет task_hash с
     * индексом (дрейф → конфликт) и валидирует вложения (существование, лимиты, чексуммы).
     */
    public TaskDetail loadTask(UUID projectId, UUID taskId) {
        Project project = requireProject(projectId);
        BenchTaskEntity entity = requireTask(projectId, taskId);
        String dir = project.getBenchTasksDir();
        if (dir == null || dir.isBlank()) {
            throw new ValidationException("project has no bench tasks directory set: " + projectId);
        }
        Path tasksDir = Path.of(dir).toAbsolutePath().normalize();
        ParseResult parseResult = parseTaskDir(tasksDir, entity.getTaskKey());
        ParsedTask parsed = parseResult.parsed();
        if (parsed == null) {
            throw new ConflictException(
                    "bench task is no longer readable: " + entity.getTaskKey());
        }
        if (!parsed.taskHash().equals(entity.getTaskHash())) {
            throw new ConflictException(
                    "bench task drifted since index, re-sync the catalog: " + entity.getTaskKey());
        }
        List<AttachmentFile> attachments = readAttachments(tasksDir.resolve(entity.getTaskKey()),
                parsed.model(), entity.getTaskKey());
        List<AttachmentFile> referenceFiles = referencePack(parsed.reference(), attachments,
                entity.getTaskKey());
        return new TaskDetail(entity.getId(), parsed.model(), parsed.taskHash(), attachments, referenceFiles);
    }

    /** Живой просмотр эталона из каталога (визард): UTF-8 текст; нет папки/файлов — 404. */
    public List<ReferenceFileContent> getReferenceFiles(UUID projectId, UUID taskId) {
        BenchTaskEntity entity = requireTask(projectId, taskId);
        Project project = requireProject(projectId);
        String dir = project.getBenchTasksDir();
        if (dir == null || dir.isBlank()) {
            throw new ValidationException("project has no bench tasks directory set: " + projectId);
        }
        Path taskDir = Path.of(dir).toAbsolutePath().normalize().resolve(entity.getTaskKey());
        if (!workspacePort.exists(taskDir.resolve(REFERENCE_DIR))) {
            throw new NotFoundException("bench task has no reference: " + entity.getTaskKey());
        }
        List<ReferenceFile> files = readReferenceFiles(taskDir, entity.getTaskKey());
        if (files.isEmpty()) {
            throw new NotFoundException("bench task has no reference: " + entity.getTaskKey());
        }
        return files.stream()
                .map(file -> new ReferenceFileContent(
                        file.name(), new String(file.content(), StandardCharsets.UTF_8)))
                .toList();
    }

    private BenchTaskEntity requireTask(UUID projectId, UUID taskId) {
        BenchTaskEntity entity = taskRepository.findById(taskId)
                .orElseThrow(() -> new NotFoundException("bench task not found: " + taskId));
        if (!entity.getProjectId().equals(projectId)) {
            throw new NotFoundException("bench task not found: " + taskId);
        }
        return entity;
    }

    // ── парсинг task.yaml (bench-task/1) ──────────────────────────────────────

    public BenchTaskModel parse(String taskYaml, String expectedDirectoryName) {
        JsonNode root = readTree(taskYaml);
        for (Iterator<String> fields = root.fieldNames(); fields.hasNext(); ) {
            String key = fields.next();
            if (!KNOWN_TOP_LEVEL_KEYS.contains(key)) {
                throw new ValidationException("unknown task.yaml key: " + key);
            }
        }
        JsonNode schema = root.get("schema");
        if (schema != null && !schema.isNull() && !SCHEMA_VERSION.equals(schema.asText())) {
            throw new ValidationException("unsupported bench-task schema: " + schema.asText());
        }
        BenchTaskModel model = toModel(root);
        String id = model.id() == null ? "<missing>" : model.id();
        validateSemantics(model, id);
        validateJudgeContract(root.get("judge"), id);
        if (expectedDirectoryName != null && !expectedDirectoryName.equals(model.id())) {
            throw new ValidationException(
                    "task '" + id + "': id must match directory name '" + expectedDirectoryName + "'");
        }
        return model;
    }

    /** Каноническая сериализация дерева — базис task_hash (одинаковое содержание = одинаковый хеш). */
    public String normalize(String taskYaml) {
        try {
            return YAML.writeValueAsString(readTree(taskYaml));
        } catch (IOException ex) {
            log.warn("bench_task_yaml_normalization_failed", ex);
            throw new ValidationException("Invalid task_yaml: document could not be normalized");
        }
    }

    private JsonNode readTree(String yaml) {
        if (yaml == null || yaml.isBlank()) {
            throw new ValidationException("task_yaml is required");
        }
        JsonNode root;
        try {
            root = YAML.readTree(yaml);
        } catch (IOException ex) {
            throw invalidTaskYaml(ex);
        }
        if (root == null || !root.isObject()) {
            throw new ValidationException("Invalid task_yaml: expected a YAML mapping");
        }
        return root;
    }

    private BenchTaskModel toModel(JsonNode root) {
        try {
            return YAML.treeToValue(root, BenchTaskModel.class);
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw invalidTaskYaml(ex);
        }
    }

    private ValidationException invalidTaskYaml(IOException ex) {
        log.warn("bench_task_yaml_parse_failed", ex);
        String position = "";
        if (ex instanceof com.fasterxml.jackson.core.JsonProcessingException parse
                && parse.getLocation() != null && parse.getLocation().getLineNr() > 0) {
            position = " at line " + parse.getLocation().getLineNr()
                    + ", column " + parse.getLocation().getColumnNr();
        }
        return ValidationException.ofViolations(List.of(ValidationViolation.body(
                ViolationCodes.INVALID_FORMAT, "/task_yaml", "Invalid task_yaml" + position)), false);
    }

    private void validateSemantics(BenchTaskModel model, String id) {
        if (model.id() == null || !TASK_ID_PATTERN.matcher(model.id()).matches()) {
            throw new ValidationException("task '" + id + "': id must match " + TASK_ID_PATTERN.pattern());
        }
        if (isBlank(model.title())) {
            throw new ValidationException("task '" + id + "': title is required");
        }
        if (model.title().length() > 256) {
            throw new ValidationException("task '" + id + "': title must be at most 256 characters");
        }
        if (isBlank(model.baseRef())) {
            throw new ValidationException("task '" + id + "': base_ref is required");
        }
        if (model.baseRef().contains("..")) {
            throw new ValidationException("task '" + id + "': base_ref must not contain '..'");
        }
        if (model.baseRef().startsWith("-")) {
            throw new ValidationException("task '" + id + "': base_ref must not start with '-'");
        }
        if (isBlank(model.instruction())) {
            throw new ValidationException("task '" + id + "': instruction is required");
        }
        if (model.instruction().getBytes(StandardCharsets.UTF_8).length > MAX_INSTRUCTION_BYTES) {
            throw new ValidationException("task '" + id + "': instruction exceeds 32KB");
        }
        validateTags(model, id);
        validateDifficulty(model, id);
        validateAttachments(model, id);
    }

    private void validateTags(BenchTaskModel model, String id) {
        List<String> tags = model.tags();
        if (tags == null) {
            return;
        }
        if (tags.size() > MAX_TAGS) {
            throw new ValidationException("task '" + id + "': too many tags (max " + MAX_TAGS + ")");
        }
        for (String tag : tags) {
            if (tag == null || !TAG_PATTERN.matcher(tag).matches()) {
                throw new ValidationException("task '" + id + "': invalid tag: " + tag);
            }
        }
    }

    private void validateDifficulty(BenchTaskModel model, String id) {
        if (model.difficulty() != null && !DIFFICULTIES.contains(model.difficulty())) {
            throw new ValidationException(
                    "task '" + id + "': difficulty must be one of: easy, medium, hard");
        }
    }

    private void validateAttachments(BenchTaskModel model, String id) {
        List<BenchTaskModel.Attachment> attachments = model.attachments();
        if (attachments == null) {
            return;
        }
        if (attachments.size() > MAX_ATTACHMENTS) {
            throw new ValidationException(
                    "task '" + id + "': too many attachments (max " + MAX_ATTACHMENTS + ")");
        }
        Set<String> paths = new java.util.HashSet<>();
        for (BenchTaskModel.Attachment attachment : attachments) {
            String path = attachment.path();
            if (isBlank(path)) {
                throw new ValidationException("task '" + id + "': attachment path is required");
            }
            // дубликат пути = дубликат флэттнутого имени пака → падение каждого createRun клетки
            if (!paths.add(path.toLowerCase(Locale.ROOT))) {
                throw new ValidationException(
                        "task '" + id + "': duplicate attachment path: " + path);
            }
            // reference/ зарезервирован под эталон (judge-only): путаница каналов недопустима
            if (path.startsWith(REFERENCE_PREFIX)) {
                throw new ValidationException("task '" + id
                        + "': attachment path is reserved for reference files: " + path);
            }
            for (String segment : path.split("/")) {
                if (segment.isEmpty() || segment.equals(".") || segment.equals("..")
                        || segment.startsWith(".")) {
                    throw new ValidationException(
                            "task '" + id + "': invalid attachment path: " + path);
                }
            }
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    // ── контракт судьи (judge.metrics) ───────────────────────────────────────

    /** Фиксированный состав метрик судьи: нет блока = динамический режим (обратная совместимость). */
    private static void validateJudgeContract(JsonNode judge, String id) {
        if (judge == null || judge.isNull()) {
            return;
        }
        if (!judge.isObject()) {
            throw new ValidationException("task '" + id + "': judge must be a mapping");
        }
        requireKnownFields(judge, JUDGE_SECTION_KEYS, id, "judge");
        JsonNode metrics = judge.get("metrics");
        if (metrics == null || metrics.isNull()) {
            throw new ValidationException("task '" + id + "': judge.metrics is required");
        }
        if (!metrics.isArray()) {
            throw new ValidationException("task '" + id + "': judge.metrics must be a list");
        }
        if (metrics.isEmpty()) {
            throw new ValidationException("task '" + id + "': judge.metrics must have at least one metric");
        }
        if (metrics.size() > MAX_JUDGE_METRICS) {
            throw new ValidationException(
                    "task '" + id + "': too many judge metrics (max " + MAX_JUDGE_METRICS + ")");
        }
        Set<String> keys = new java.util.HashSet<>();
        for (JsonNode metric : metrics) {
            if (metric == null || !metric.isObject()) {
                throw new ValidationException("task '" + id + "': judge metric must be a mapping");
            }
            requireKnownFields(metric, JUDGE_METRIC_KEYS, id, "judge metric");
            String key = requiredText(metric, "key", id);
            if (key.length() > MAX_JUDGE_METRIC_KEY_CHARS) {
                throw new ValidationException("task '" + id
                        + "': judge metric key must be at most " + MAX_JUDGE_METRIC_KEY_CHARS + " characters");
            }
            // судья обязан повторить ключ буквально: дубль в контракте = несовместимый контракт
            if (!keys.add(key)) {
                throw new ValidationException("task '" + id + "': duplicate judge metric key: " + key);
            }
            String what = requiredText(metric, "what", id);
            if (what.length() > MAX_JUDGE_METRIC_WHAT_CHARS) {
                throw new ValidationException("task '" + id
                        + "': judge metric what must be at most " + MAX_JUDGE_METRIC_WHAT_CHARS + " characters");
            }
        }
    }

    private static void requireKnownFields(JsonNode node, Set<String> known, String id, String section) {
        for (Iterator<String> fields = node.fieldNames(); fields.hasNext(); ) {
            String field = fields.next();
            if (!known.contains(field)) {
                throw new ValidationException(
                        "task '" + id + "': unknown " + section + " key: " + field);
            }
        }
    }

    private static String requiredText(JsonNode node, String field, String id) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new ValidationException("task '" + id + "': judge metric " + field + " is required");
        }
        return value.asText();
    }

    // ── внутренний контур ────────────────────────────────────────────────────

    private record ParsedTask(BenchTaskModel model, String taskHash, List<ReferenceFile> reference) {}

    private record ReferenceFile(String name, byte[] content) {}

    /** Результат разбора одной задачи: либо разобранная задача, либо safe-ошибка (O03). */
    private record ParseResult(ParsedTask parsed, IndexReport.IndexError error) {
        static ParseResult ok(ParsedTask parsed) {
            return new ParseResult(parsed, null);
        }

        static ParseResult error(IndexReport.IndexError error) {
            return new ParseResult(null, error);
        }
    }

    private ParseResult parseTaskDir(Path tasksDir, String taskKey) {
        Path taskDir = tasksDir.resolve(taskKey);
        Path yaml = taskDir.resolve("task.yaml");
        if (!workspacePort.exists(yaml)) {
            return ParseResult.error(new IndexReport.IndexError(taskKey,
                    ViolationCodes.REQUIRED, "task.yaml is missing", List.of()));
        }
        try {
            WorkspacePort.SecureReadResult read =
                    workspacePort.readFileSecurely(taskDir, yaml, MAX_TASK_YAML_READ_BYTES + 1);
            if (read.size() > MAX_TASK_YAML_READ_BYTES) {
                log.warn("bench_task_yaml_too_large task={}", taskKey);
                return ParseResult.error(new IndexReport.IndexError(taskKey,
                        ViolationCodes.MAX_BYTES,
                        "task.yaml exceeds the size limit", List.of()));
            }
            String raw = new String(read.content(), StandardCharsets.UTF_8);
            BenchTaskModel model = parse(raw, taskKey);
            List<ReferenceFile> reference = readReferenceFiles(taskDir, taskKey);
            // эталон обязателен: задача без него невалидна — причина в отчёте, как у битого task.yaml
            if (reference.isEmpty()) {
                log.warn("bench_task_reference_missing task={}", taskKey);
                return ParseResult.error(new IndexReport.IndexError(taskKey,
                        ViolationCodes.REQUIRED, "reference/ must contain at least one file", List.of()));
            }
            return ParseResult.ok(new ParsedTask(model,
                    catalogHash(taskDir, model, taskKey, normalize(raw), reference), reference));
        } catch (ValidationException ex) {
            // сообщения валидаторов задач safe (генерируются приложением); violations — если есть
            List<ValidationViolation> violations = ex.getViolations();
            String code = violations != null && !violations.isEmpty()
                    ? violations.get(0).code()
                    : ViolationCodes.VALIDATION_FAILED;
            List<Map<String, Object>> wired = violations != null && !violations.isEmpty()
                    ? ViolationWire.wire(violations)
                    : List.of();
            String message = ex.getMessage() == null || ex.getMessage().isBlank()
                    ? "task.yaml is not valid"
                    : TextUtil.truncate(SecretRedactor.redact(ex.getMessage()), 512);
            log.warn("bench_task_index_failed task={} error={}", taskKey, ex.getMessage());
            return ParseResult.error(new IndexReport.IndexError(taskKey, code, message, wired));
        } catch (IOException | RuntimeException ex) {
            // техническая причина — только в лог; клиенту общий safe-код (O03)
            log.warn("bench_task_index_failed task={} error={}", taskKey, ex.getMessage(), ex);
            return ParseResult.error(new IndexReport.IndexError(taskKey, "internal_error",
                    "Internal error while indexing this task", List.of()));
        }
    }

    /**
     * Файлы reference/ (эталон для судьи): плоский набор текстовых UTF-8 файлов, лимиты
     * как у вложений (5MB/файл). Скрытые файлы и подпапки эталоном не считаются.
     */
    private List<ReferenceFile> readReferenceFiles(Path taskDir, String taskKey) {
        Path referenceDir = taskDir.resolve(REFERENCE_DIR);
        if (!workspacePort.exists(referenceDir) || !workspacePort.isDirectory(referenceDir)) {
            return List.of();
        }
        List<Path> children;
        try {
            children = workspacePort.listDirectChildren(referenceDir);
        } catch (IOException ex) {
            throw new ValidationException("task '" + taskKey + "': reference directory is not readable");
        }
        List<ReferenceFile> files = new ArrayList<>();
        Set<String> seenLower = new java.util.HashSet<>();
        for (Path child : children) {
            if (workspacePort.isDirectory(child)) {
                continue;
            }
            String name = child.getFileName().toString();
            if (name.startsWith(".")) {
                continue;
            }
            if (files.size() >= MAX_ATTACHMENTS) {
                throw new ValidationException(
                        "task '" + taskKey + "': too many reference files (max " + MAX_ATTACHMENTS + ")");
            }
            if (!TEXT_ATTACHMENT_EXTENSIONS.contains(extensionOf(name))) {
                throw new ValidationException(
                        "task '" + taskKey + "': unsupported reference file type: " + name);
            }
            if (!seenLower.add(name.toLowerCase(Locale.ROOT))) {
                throw new ValidationException(
                        "task '" + taskKey + "': duplicate reference file name: " + name);
            }
            WorkspacePort.SecureReadResult read;
            try {
                read = workspacePort.readFileSecurely(referenceDir, child, MAX_ATTACHMENT_FILE_BYTES + 1);
            } catch (IOException ex) {
                throw new ValidationException(
                        "task '" + taskKey + "': reference file is not readable: " + name);
            }
            if (read.size() > MAX_ATTACHMENT_FILE_BYTES) {
                throw new ValidationException(
                        "task '" + taskKey + "': reference file too large (max 5 MB): " + name);
            }
            if (!isUtf8(read.content())) {
                throw new ValidationException(
                        "task '" + taskKey + "': reference file is not valid UTF-8 text: " + name);
            }
            files.add(new ReferenceFile(name, read.content()));
        }
        return files;
    }

    /**
     * task_hash = sha256(нормализованный task.yaml + каждое вложение: имя+байты + каждый
     * файл reference/: имя+байты): правка файла вложения или эталона без правки task.yaml —
     * дрейф индекса, а не молчаливое устаревшее попадание в судейский кэш.
     */
    private String catalogHash(
            Path taskDir, BenchTaskModel model, String taskKey, String normalizedYaml,
            List<ReferenceFile> reference) {
        StringBuilder input = new StringBuilder(ChecksumUtil.sha256(normalizedYaml));
        long totalBytes = 0L;
        for (BenchTaskModel.Attachment attachment : attachmentsOf(model)) {
            byte[] content = readAttachmentContent(taskDir, attachment, taskKey);
            totalBytes += content.length;
            if (totalBytes > MAX_ATTACHMENT_TOTAL_BYTES) {
                throw new ValidationException(
                        "task '" + taskKey + "': attachments exceed total size limit (max 10 MB)");
            }
            input.append('\n').append(attachment.path()).append('\n').append(ChecksumUtil.sha256(content));
        }
        for (ReferenceFile file : reference) {
            totalBytes += file.content().length;
            if (totalBytes > MAX_ATTACHMENT_TOTAL_BYTES) {
                throw new ValidationException(
                        "task '" + taskKey + "': attachments exceed total size limit (max 10 MB)");
            }
            input.append('\n').append(REFERENCE_DIR).append('/').append(file.name())
                    .append('\n').append(ChecksumUtil.sha256(file.content()));
        }
        return ChecksumUtil.sha256(input.toString());
    }

    private BenchTaskEntity upsert(UUID projectId, String taskKey, ParsedTask parsed, Path taskDir, Instant now) {
        BenchTaskEntity entity = taskRepository.findByProjectIdAndTaskKey(projectId, taskKey)
                .orElseGet(() -> BenchTaskEntity.builder()
                        .id(UUID.randomUUID())
                        .projectId(projectId)
                        .taskKey(taskKey)
                        .build());
        entity.setTitle(parsed.model().title());
        entity.setTags(parsed.model().tags() == null ? List.of() : parsed.model().tags());
        entity.setDiff(difficultyOf(parsed.model(), taskKey));
        entity.setTaskHash(parsed.taskHash());
        entity.setSourcePath(taskDir.resolve("task.yaml").toString());
        entity.setIndexedAt(now);
        return entity;
    }

    private static BenchTaskDiff difficultyOf(BenchTaskModel model, String taskKey) {
        if (model.difficulty() == null || model.difficulty().isBlank()) {
            return BenchTaskDiff.MEDIUM;
        }
        return BenchTaskDiff.valueOf(model.difficulty().trim().toUpperCase(Locale.ROOT));
    }

    private List<AttachmentFile> readAttachments(Path taskDir, BenchTaskModel model, String taskKey) {
        long totalBytes = 0L;
        long totalPackBytes = 0L;
        List<BenchTaskModel.Attachment> attachments = attachmentsOf(model);
        List<AttachmentFile> files = new ArrayList<>(attachments.size());
        Set<String> names = new java.util.HashSet<>();
        for (BenchTaskModel.Attachment attachment : attachments) {
            byte[] content = readAttachmentContent(taskDir, attachment, taskKey);
            totalBytes += content.length;
            if (totalBytes > MAX_ATTACHMENT_TOTAL_BYTES) {
                throw new ValidationException(
                        "task '" + taskKey + "': attachments exceed total size limit (max 10 MB)");
            }
            for (AttachmentFile file : flattened(attachment.path(), extensionOf(attachment.path()), content)) {
                validatePackFileName(file.name(), names, taskKey);
                if (files.size() >= MAX_PACK_FILES) {
                    throw new ValidationException("task '" + taskKey
                            + "': attachments flatten to more than " + MAX_PACK_FILES + " files");
                }
                long fileBytes = Base64.getDecoder().decode(file.contentBase64()).length;
                if (fileBytes > MAX_PACK_FILE_BYTES) {
                    throw new ValidationException("task '" + taskKey
                            + "': attachment file exceeds pack limit (max 5 MB): " + file.name());
                }
                totalPackBytes += fileBytes;
                if (totalPackBytes > MAX_PACK_TOTAL_BYTES) {
                    throw new ValidationException("task '" + taskKey
                            + "': attachments flatten to more than 9.5 MB (run user-files limit"
                            + " minus judge pack headroom)");
                }
                files.add(file);
            }
        }
        return files;
    }

    /** Имя флэттнутого файла пака: правила RunUserFileService + зарезервированные имена судьи. */
    private static void validatePackFileName(String name, Set<String> seenLower, String taskKey) {
        if (name == null || name.isEmpty() || name.length() > MAX_PACK_NAME_CHARS
                || name.startsWith(".") || name.equals(".") || name.equals("..")) {
            throw new ValidationException(
                    "task '" + taskKey + "': invalid attachment file name: " + name);
        }
        for (int index = 0; index < name.length(); index++) {
            char c = name.charAt(index);
            if (c == '/' || c == '\\' || c == ':' || Character.isISOControl(c)
                    || Character.getType(c) == Character.FORMAT
                    || c == '\u061C' || c == '\u200E' || c == '\u200F') {
                throw new ValidationException(
                        "task '" + taskKey + "': invalid attachment file name: " + name);
            }
        }
        String key = name.toLowerCase(Locale.ROOT);
        if (!seenLower.add(key)) {
            throw new ValidationException(
                    "task '" + taskKey + "': duplicate attachment file name: " + name);
        }
        if (RESERVED_JUDGE_PACK_NAMES.contains(key)) {
            throw new ValidationException("task '" + taskKey
                    + "': attachment file name is reserved for judge pack: " + name);
        }
    }

    private static List<BenchTaskModel.Attachment> attachmentsOf(BenchTaskModel model) {
        return model.attachments() == null ? List.of() : model.attachments();
    }

    private byte[] readAttachmentContent(Path taskDir, BenchTaskModel.Attachment attachment, String taskKey) {
        Path file = taskDir.resolve(attachment.path()).normalize();
        if (!file.startsWith(taskDir)) {
            throw new ValidationException(
                    "task '" + taskKey + "': attachment escapes task directory: " + attachment.path());
        }
        String extension = extensionOf(attachment.path());
        if (!ALLOWED_ATTACHMENT_EXTENSIONS.contains(extension)) {
            throw new ValidationException(
                    "task '" + taskKey + "': unsupported attachment type: " + attachment.path());
        }
        WorkspacePort.SecureReadResult read;
        try {
            read = workspacePort.readFileSecurely(taskDir, file, MAX_ATTACHMENT_FILE_BYTES + 1);
        } catch (IOException ex) {
            throw new ValidationException(
                    "task '" + taskKey + "': attachment is not readable: " + attachment.path());
        }
        if (read.size() > MAX_ATTACHMENT_FILE_BYTES) {
            throw new ValidationException(
                    "task '" + taskKey + "': attachment too large (max 5 MB): " + attachment.path());
        }
        // текстовое вложение пака обязано быть UTF-8 (ран его нормализует): ловим на индексации,
        // а не planning_error-ом всех клеток после старта эксперимента
        if (TEXT_ATTACHMENT_EXTENSIONS.contains(extension) && !isUtf8(read.content())) {
            throw new ValidationException("task '" + taskKey
                    + "': attachment is not valid UTF-8 text: " + attachment.path());
        }
        return read.content();
    }

    private static boolean isUtf8(byte[] content) {
        try {
            StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(content));
            return true;
        } catch (java.nio.charset.CharacterCodingException ex) {
            return false;
        }
    }

    /** Флэттенинг зеркалит контур run attachments: текст как есть, office → md/csv. */
    private static List<AttachmentFile> flattened(String path, String extension, byte[] content) {
        List<AttachmentFile> result = new ArrayList<>();
        if (TEXT_ATTACHMENT_EXTENSIONS.contains(extension)) {
            result.add(new AttachmentFile(path.replace("/", "__"), base64(content)));
            return result;
        }
        String base = path.substring(0, path.length() - extension.length() - 1).replace("/", "__");
        switch (extension) {
            case "docx" -> result.add(new AttachmentFile(
                    base + ".docx.md", base64Utf8(OfficeTextExtractor.docxToMarkdown(content))));
            case "doc" -> result.add(new AttachmentFile(
                    base + ".doc.md", base64Utf8(OfficeTextExtractor.docToMarkdown(content))));
            case "xlsx" -> OfficeTextExtractor.xlsxSheetsToCsvs(content)
                    .forEach((sheet, csv) -> result.add(new AttachmentFile(
                            sheet + "." + base + ".csv", base64Utf8(csv))));
            case "xls" -> OfficeTextExtractor.xlsSheetsToCsvs(content)
                    .forEach((sheet, csv) -> result.add(new AttachmentFile(
                            sheet + "." + base + ".csv", base64Utf8(csv))));
            default -> result.add(new AttachmentFile(path.replace("/", "__"), base64(content)));
        }
        return result;
    }

    private static String base64(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }

    private static String base64Utf8(String content) {
        return base64(content.getBytes(StandardCharsets.UTF_8));
    }

    private Project requireProject(UUID projectId) {
        return projectRepository.findById(projectId)
                .orElseThrow(() -> new NotFoundException("project not found: " + projectId));
    }

    private static String extensionOf(String path) {
        int dotIndex = path.lastIndexOf('.');
        return dotIndex < 0 ? "" : path.substring(dotIndex + 1).toLowerCase(Locale.ROOT);
    }

    /** Готовый user-file для снимка сюита: флэттенированное имя + контент base64. */
    public record AttachmentFile(String name, String contentBase64) {}

    /**
     * Эталон задачи для снапшота сьюта: имена reference/&lt;файл&gt; (дискриминатор — кандидат
     * эти строки не получает), байты base64. Флэттнутое имя (reference__*) проверяется на
     * конфликт с вложениями и на правила user-file рана.
     */
    private static List<AttachmentFile> referencePack(
            List<ReferenceFile> reference, List<AttachmentFile> attachments, String taskKey) {
        // имена эталона не должны конфликтовать с флэттнутыми вложениями пака
        Set<String> names = new java.util.HashSet<>();
        long totalPackBytes = 0L;
        for (AttachmentFile file : attachments) {
            names.add(file.name().toLowerCase(Locale.ROOT));
            totalPackBytes += Base64.getDecoder().decode(file.contentBase64()).length;
        }
        List<AttachmentFile> files = new ArrayList<>(reference.size());
        for (ReferenceFile file : reference) {
            validatePackFileName(packFileName(REFERENCE_PREFIX + file.name()), names, taskKey);
            if (file.content().length > MAX_PACK_FILE_BYTES) {
                throw new ValidationException("task '" + taskKey
                        + "': reference file exceeds pack limit (max 5 MB): " + file.name());
            }
            totalPackBytes += file.content().length;
            if (totalPackBytes > MAX_PACK_TOTAL_BYTES) {
                throw new ValidationException("task '" + taskKey
                        + "': attachments and reference flatten to more than 9.5 MB (run user-files"
                        + " limit minus judge pack headroom)");
            }
            files.add(new AttachmentFile(REFERENCE_PREFIX + file.name(), base64(file.content())));
        }
        return files;
    }

    /** Имя файла пака: '/' запрещён user-file контуром рана, эталонный префикс флэттнится. */
    public static String packFileName(String name) {
        return name.startsWith(REFERENCE_PREFIX) ? name.replace(REFERENCE_PREFIX, "reference__") : name;
    }

    public record ReferenceFileContent(String name, String content) {}

    public record TaskDetail(
            UUID taskId,
            BenchTaskModel task,
            String taskHash,
            List<AttachmentFile> attachments,
            List<AttachmentFile> referenceFiles
    ) {}
}
