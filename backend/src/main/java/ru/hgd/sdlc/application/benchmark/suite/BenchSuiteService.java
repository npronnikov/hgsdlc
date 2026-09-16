package ru.hgd.sdlc.application.benchmark.suite;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.benchmark.BenchTaskService;
import ru.hgd.sdlc.application.benchmark.eval.BenchJudgeOut;
import ru.hgd.sdlc.application.benchmark.eval.BenchJudgeService;
import ru.hgd.sdlc.application.benchmark.port.in.command.StartBenchSuiteCommand;
import ru.hgd.sdlc.application.benchmark.port.out.BenchSuiteRepository;
import ru.hgd.sdlc.application.benchmark.port.out.BenchTaskRepository;
import ru.hgd.sdlc.application.benchmark.port.result.JudgeOutRecord;
import ru.hgd.sdlc.application.benchmark.port.result.SuiteDetailsView;
import ru.hgd.sdlc.application.benchmark.port.result.SuiteDetailsView.CellView;
import ru.hgd.sdlc.application.benchmark.port.result.SuiteDetailsView.SuiteTaskView;
import ru.hgd.sdlc.application.benchmark.port.result.SuiteExportResult;
import ru.hgd.sdlc.application.benchmark.port.result.SuiteSummaryView;
import ru.hgd.sdlc.application.benchmark.result.BenchTaskModel;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.TokenUsagePayload;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCancelUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.domain.benchmark.BenchCellEntity;
import ru.hgd.sdlc.domain.benchmark.BenchCellStatus;
import ru.hgd.sdlc.domain.benchmark.BenchGatesMode;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteEntity;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteStatus;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.benchmark.BenchTaskEntity;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Фасад lifecycle-а эксперимента: pre-flight валидация (BUILD_PLAN §5) → пин базы →
 * планировочная транзакция (сьют RUNNING + клетки PENDING + config_json-снимок),
 * реестр/деталь с производными (agg/avgByCand/verdict), отмена (частичный итог),
 * rerun клетки/судьи, override квадрата судьи, экспорт, терминальность сюита.
 */
@Service
public class BenchSuiteService {

    public static final int MIN_VARIANTS = 2;
    public static final int MAX_VARIANTS = 10;
    public static final int VARIANT_KEY_MAX_LENGTH = 64;
    public static final int VARIANT_LABEL_MAX_LENGTH = 64;
    public static final int VARIANT_MODEL_MAX_LENGTH = 64;
    public static final int OVERRIDE_COMMENT_MAX_LENGTH = 1000;
    public static final int MAX_TASKS = 200;
    public static final long MAX_SUITE_ATTACHMENTS_BYTES = 64L * 1024 * 1024;

    private static final Logger log = LoggerFactory.getLogger(BenchSuiteService.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String DEFAULT_ACTOR = "benchmark-system";

    private final BenchSuiteRepository suiteRepository;
    private final ExecutionRunRepository runRepository;
    private final ProjectRepository projectRepository;
    private final BenchTaskService benchTaskService;
    private final BenchTaskRepository benchTaskRepository;
    private final WorkflowRepository workflowRepository;
    private final FlowYamlParser flowYamlParser;
    private final SystemSettingStore systemSettingStore;
    private final BenchJudgeService judgeService;
    private final BenchBaseShaResolver baseShaResolver;
    private final ExecutionCancelUseCase executionCancelUseCase;
    private final ClockPort clockPort;
    private final TransactionTemplate transactionTemplate;

    public BenchSuiteService(
            BenchSuiteRepository suiteRepository,
            ExecutionRunRepository runRepository,
            ProjectRepository projectRepository,
            BenchTaskService benchTaskService,
            BenchTaskRepository benchTaskRepository,
            WorkflowRepository workflowRepository,
            FlowYamlParser flowYamlParser,
            SystemSettingStore systemSettingStore,
            BenchJudgeService judgeService,
            BenchBaseShaResolver baseShaResolver,
            ExecutionCancelUseCase executionCancelUseCase,
            ClockPort clockPort,
            TransactionTemplate transactionTemplate
    ) {
        this.suiteRepository = suiteRepository;
        this.runRepository = runRepository;
        this.projectRepository = projectRepository;
        this.benchTaskService = benchTaskService;
        this.benchTaskRepository = benchTaskRepository;
        this.workflowRepository = workflowRepository;
        this.flowYamlParser = flowYamlParser;
        this.systemSettingStore = systemSettingStore;
        this.judgeService = judgeService;
        this.baseShaResolver = baseShaResolver;
        this.executionCancelUseCase = executionCancelUseCase;
        this.clockPort = clockPort;
        this.transactionTemplate = transactionTemplate;
    }

    // ── старт ─────────────────────────────────────────────────────────────────

    public UUID start(StartBenchSuiteCommand command, String actorUsername) {
        Report report = validate(command);
        if (!report.ok()) {
            // FE рендерит список: ApiError.details.errors → extractErrorList (не одна строка)
            throw new ValidationException(String.join("; ", report.errors()), report.errors());
        }
        UUID suiteId = UUID.randomUUID();
        BenchSuiteConfig config = buildConfig(suiteId, command, report);
        String configJson = writeConfig(config);
        String actor = TextUtil.trimToNull(actorUsername) == null ? DEFAULT_ACTOR : actorUsername.trim();
        Instant now = clockPort.now();
        // байты вложений — в отдельную таблицу, config_json хранит только имена;
        // эталон лежит там же с именами reference/* — пак кандидата их не получает
        List<BenchSuiteRepository.SuiteTaskAttachment> attachments = new ArrayList<>();
        for (BenchTaskService.TaskDetail task : report.tasks()) {
            for (BenchTaskService.AttachmentFile attachment : task.attachments()) {
                attachments.add(new BenchSuiteRepository.SuiteTaskAttachment(
                        suiteId, task.taskId(), attachment.name(), attachment.contentBase64()));
            }
            for (BenchTaskService.AttachmentFile reference : task.referenceFiles()) {
                attachments.add(new BenchSuiteRepository.SuiteTaskAttachment(
                        suiteId, task.taskId(), reference.name(), reference.contentBase64()));
            }
        }
        transactionTemplate.executeWithoutResult(status -> {
            suiteRepository.saveSuite(BenchSuiteEntity.builder()
                    .id(suiteId)
                    .name(command.name().trim())
                    .projectId(command.projectId())
                    .status(BenchSuiteStatus.RUNNING)
                    .gates(BenchGatesMode.valueOf(report.gates()))
                    .judgeFlow(report.judgeFlow())
                    .createdBy(actor)
                    .createdAt(now)
                    .configJson(configJson)
                    .build());
            List<BenchCellEntity> cells = new ArrayList<>(report.tasks().size() * report.variants().size());
            for (BenchTaskService.TaskDetail task : report.tasks()) {
                for (BenchSuiteConfig.Variant variant : report.variants()) {
                    cells.add(BenchCellEntity.builder()
                            .id(UUID.randomUUID())
                            .suiteId(suiteId)
                            .variantKey(variant.key())
                            .taskId(task.taskId())
                            .attempt(1)
                            .status(BenchCellStatus.PENDING)
                            .build());
                }
            }
            suiteRepository.saveCells(cells);
            suiteRepository.saveSuiteTaskAttachments(attachments);
        });
        return suiteId;
    }

    // ── pre-flight валидация (§5) ─────────────────────────────────────────────

    public record Report(
            List<String> errors,
            String gates,
            String judgeFlow,
            String judgeCanonical,
            String judgeVersion,
            List<BenchSuiteConfig.Variant> variants,
            List<BenchTaskService.TaskDetail> tasks
    ) {
        public boolean ok() {
            return errors.isEmpty();
        }
    }

    public Report validate(StartBenchSuiteCommand command) {
        if (command == null) {
            throw new ValidationException("command is required");
        }
        List<String> errors = new ArrayList<>();
        String gates = normalizeGates(command.gates(), errors);
        String name = TextUtil.trimToNull(command.name());
        if (name == null) {
            errors.add("name is required");
        } else if (name.length() > 256) {
            errors.add("name must be at most 256 characters");
        }

        // ── кандидаты: K 2..5, подпись непуста, ключ = slug подписи, пины уникальны ──
        List<StartBenchSuiteCommand.Variant> variants =
                command.variants() == null ? List.of() : command.variants();
        if (variants.size() < MIN_VARIANTS) {
            errors.add("at least " + MIN_VARIANTS + " variants are required (K must be "
                    + MIN_VARIANTS + ".." + MAX_VARIANTS + ")");
        } else if (variants.size() > MAX_VARIANTS) {
            errors.add("at most " + MAX_VARIANTS + " variants are allowed (found "
                    + variants.size() + ")");
        }
        List<BenchSuiteConfig.Variant> resolvedVariants = new ArrayList<>();
        Set<String> usedKeys = new LinkedHashSet<>();
        Set<String> usedPins = new LinkedHashSet<>(); // флоу+модель — см. проверку дубля ниже
        for (int i = 0; i < variants.size(); i++) {
            StartBenchSuiteCommand.Variant variant = variants.get(i);
            if (variant == null) {
                errors.add("variant " + (i + 1) + " is required");
                continue;
            }
            String label = TextUtil.trimToNull(variant.label());
            if (label == null) {
                errors.add("variant " + (i + 1) + ": label is required");
                continue;
            }
            if (label.length() > VARIANT_LABEL_MAX_LENGTH) {
                errors.add("variant '" + label + "': label must be at most "
                        + VARIANT_LABEL_MAX_LENGTH + " characters");
                continue;
            }
            // ключ = slug(label) ложится в variant_key VARCHAR(64) — режем на входе, а не 500-й от БД
            if (slug(label).length() > VARIANT_KEY_MAX_LENGTH) {
                errors.add("variant '" + label + "': label is too long (key must be at most "
                        + VARIANT_KEY_MAX_LENGTH + " characters)");
                continue;
            }
            String model = TextUtil.trimToNull(variant.model());
            if (model != null && model.length() > VARIANT_MODEL_MAX_LENGTH) {
                errors.add("variant '" + label + "': model must be at most "
                        + VARIANT_MODEL_MAX_LENGTH + " characters");
                continue;
            }
            String canonical = TextUtil.trimToNull(variant.flowCanonicalName());
            String version = TextUtil.trimToNull(variant.flowVersion());
            if (canonical == null || version == null) {
                errors.add("variant '" + label + "': flow canonical name and version are required");
                continue;
            }
            FlowVersion resolved = resolveFlow(canonical, version, "variant '" + label + "'", errors, false);
            if (resolved == null) {
                continue;
            }
            String resolvedCanonical = resolved.getCanonicalName() == null ? canonical : resolved.getCanonicalName();
            String resolvedVersion = resolved.getVersion() == null ? version : resolved.getVersion();
            String pin = displayPin(resolvedCanonical, resolvedVersion);
            // уникальна комбинация флоу+модель: один флоу на разных моделях — валидное сравнение
            if (!usedPins.add(pin + '\n' + (model == null ? "" : model))) {
                errors.add("duplicate flow+model: " + pin + (model == null ? "" : " · " + model));
                continue;
            }
            resolvedVariants.add(new BenchSuiteConfig.Variant(
                    i, uniqueKey(slug(label).isEmpty() ? "v" + (i + 1) : slug(label), usedKeys),
                    label, resolvedCanonical, resolvedVersion, model));
        }
        // уникализация дописывает суффикс -2..-5: гардится ИТОГОВЫЙ ключ, а не только базовый slug
        for (BenchSuiteConfig.Variant variant : resolvedVariants) {
            if (variant.key().length() > VARIANT_KEY_MAX_LENGTH) {
                errors.add("variant '" + variant.label() + "': label is too long (deduplicated key must be at most "
                        + VARIANT_KEY_MAX_LENGTH + " characters)");
            }
        }

        // авто-гейты не умеют human_input (данных для ввода взять неоткуда) — исключаем на старте
        if (BenchGatesMode.AUTO_APPROVE.name().equals(gates)) {
            for (BenchSuiteConfig.Variant variant : resolvedVariants) {
                FlowVersion flowVersion = workflowRepository
                        .findFirstByCanonicalName(variant.flowCanonicalName()).orElse(null);
                if (flowVersion == null || TextUtil.trimToNull(flowVersion.getFlowYaml()) == null) {
                    continue;
                }
                try {
                    boolean hasHumanInput = flowYamlParser.parse(flowVersion.getFlowYaml()).getNodes().stream()
                            .anyMatch(BenchSuiteService::isHumanInputNode);
                    if (hasHumanInput) {
                        errors.add("variant '" + variant.label()
                                + "': flow contains human_input node, incompatible with gates=AUTO_APPROVE (use gates=MANUAL)");
                    }
                } catch (RuntimeException ex) {
                    errors.add("variant '" + variant.label() + "': flow yaml is not readable: " + ex.getMessage());
                }
            }
        }

        // ── судья: пин canonical@version, существует и опубликован ──
        String judgeFlow = TextUtil.trimToNull(command.judgeFlow());
        if (judgeFlow == null) {
            judgeFlow = systemSettingStore.getBenchJudgeFlow();
        }
        String judgeCanonical = null;
        String judgeVersion = null;
        if (judgeFlow == null) {
            errors.add("judge flow is required (pass judgeFlow or set bench.judge.flow)");
        } else {
            String[] pin = splitPin(judgeFlow);
            if (pin == null) {
                errors.add("judge flow pin must be canonical@version: " + judgeFlow);
            } else {
                FlowVersion resolved = resolveFlow(pin[0], pin[1], "judge", errors, true);
                if (resolved != null) {
                    judgeCanonical = resolved.getCanonicalName() == null ? pin[0] : resolved.getCanonicalName();
                    judgeVersion = resolved.getVersion() == null ? pin[1] : resolved.getVersion();
                    judgeFlow = displayPin(judgeCanonical, judgeVersion);
                }
            }
        }

        // ── проект: ACTIVE, каталог задач настроен и непуст ──
        List<BenchTaskService.TaskDetail> tasks = validateProjectAndTasks(command, errors);

        return new Report(List.copyOf(errors), gates, judgeFlow, judgeCanonical, judgeVersion,
                List.copyOf(resolvedVariants), tasks);
    }

    private List<BenchTaskService.TaskDetail> validateProjectAndTasks(
            StartBenchSuiteCommand command, List<String> errors) {
        if (command.projectId() == null) {
            errors.add("projectId is required");
            return List.of();
        }
        Project project = projectRepository.findById(command.projectId()).orElse(null);
        if (project == null) {
            errors.add("project not found: " + command.projectId());
            return List.of();
        }
        if (project.getStatus() != ProjectStatus.ACTIVE) {
            errors.add("project is not active: " + command.projectId());
        }
        if (project.getBenchTasksDir() == null || project.getBenchTasksDir().isBlank()) {
            errors.add("project has no bench tasks directory set: " + command.projectId());
        }
        List<UUID> taskIds = command.taskIds() == null ? List.of() : command.taskIds();
        Set<UUID> uniqueTaskIds = new LinkedHashSet<>(taskIds);
        if (uniqueTaskIds.isEmpty()) {
            errors.add("at least 1 task is required (M >= 1)");
            return List.of();
        }
        // кап M и суммарного объёма вложений: без них один POST раздувается на гигабайты
        if (uniqueTaskIds.size() > MAX_TASKS) {
            errors.add("at most " + MAX_TASKS + " tasks are allowed (found " + uniqueTaskIds.size() + ")");
            return List.of();
        }
        List<BenchTaskService.TaskDetail> tasks = new ArrayList<>();
        for (UUID taskId : uniqueTaskIds) {
            try {
                tasks.add(benchTaskService.loadTask(command.projectId(), taskId));
            } catch (NotFoundException | ValidationException | ConflictException ex) {
                errors.add("bench task " + taskId + " is not usable: " + ex.getMessage());
            }
        }
        String overflow = suiteAttachmentsOverflow(tasks, MAX_SUITE_ATTACHMENTS_BYTES);
        if (overflow != null) {
            errors.add(overflow);
        }
        return tasks;
    }

    /** Суммарный лимит вложений сьюта; null — в лимите. Нарушители — все задачи с вложениями. */
    public static String suiteAttachmentsOverflow(List<BenchTaskService.TaskDetail> tasks, long limitBytes) {
        long total = 0L;
        List<String> perTask = new ArrayList<>();
        for (BenchTaskService.TaskDetail task : tasks) {
            long bytes = 0L;
            for (BenchTaskService.AttachmentFile attachment : task.attachments()) {
                bytes += decodedBytes(attachment.contentBase64());
            }
            for (BenchTaskService.AttachmentFile reference : task.referenceFiles()) {
                bytes += decodedBytes(reference.contentBase64());
            }
            if (bytes > 0) {
                perTask.add(task.task().id() + " " + mb(bytes));
                total += bytes;
            }
        }
        if (total <= limitBytes) {
            return null;
        }
        return "total suite attachments " + mb(total) + " exceed the " + mb(limitBytes)
                + " limit: " + String.join(", ", perTask);
    }

    private static long decodedBytes(String base64) {
        if (base64 == null || base64.isEmpty()) {
            return 0L;
        }
        long chars = base64.length();
        if (base64.endsWith("==")) {
            chars -= 2;
        } else if (base64.endsWith("=")) {
            chars -= 1;
        }
        return chars * 3L / 4L;
    }

    private static String mb(long bytes) {
        return String.format(Locale.ROOT, "%.1f MB", bytes / 1024.0 / 1024.0);
    }

    /**
     * Каталог хранит canonical_name = flowId@version (FlowService.save). Вариант обязан
     * передавать точное имя каталога; пин судьи canonical@version резолвим и тогда, когда
     * имя каталога уже содержит версию — голую часть пина добираем до flowId@version.
     */
    private FlowVersion resolveFlow(
            String canonical, String version, String what, List<String> errors, boolean composeFallback) {
        String attempted = canonical;
        FlowVersion flowVersion = workflowRepository.findFirstByCanonicalName(canonical).orElse(null);
        if (flowVersion == null && composeFallback && canonical.indexOf('@') < 0) {
            attempted = canonical + "@" + version;
            flowVersion = workflowRepository.findFirstByCanonicalName(attempted).orElse(null);
        }
        if (flowVersion == null) {
            errors.add(what + ": flow not found: " + attempted
                    + (canonical.indexOf('@') >= 0 ? ""
                            : " (canonical_name must be the exact catalog name with version, e.g. "
                                    + canonical + "@" + version + ")"));
            return null;
        }
        if (flowVersion.getStatus() != FlowStatus.PUBLISHED) {
            errors.add(what + ": flow is not published: " + canonical);
            return null;
        }
        if (flowVersion.getLifecycleStatus() != null
                && flowVersion.getLifecycleStatus() != FlowLifecycleStatus.ACTIVE) {
            errors.add(what + ": flow is deprecated: " + canonical);
            return null;
        }
        if (flowVersion.getVersion() != null && !flowVersion.getVersion().equals(version)) {
            errors.add(what + ": flow " + canonical + " pinned version '" + version
                    + "' is not the current published version '" + flowVersion.getVersion() + "'");
            return null;
        }
        return flowVersion;
    }

    /** Пин для отображения/сьюта: без дубля версии, когда canonical сам её содержит. */
    private static String displayPin(String canonical, String version) {
        return canonical.endsWith("@" + version) ? canonical : canonical + "@" + version;
    }

    private static String normalizeGates(String raw, List<String> errors) {
        String normalized = TextUtil.trimToNull(raw);
        if (normalized == null) {
            return BenchGatesMode.AUTO_APPROVE.name();
        }
        try {
            return BenchGatesMode.valueOf(normalized.trim().toUpperCase(Locale.ROOT)).name();
        } catch (IllegalArgumentException ex) {
            errors.add("gates must be one of: AUTO_APPROVE, MANUAL");
            return BenchGatesMode.AUTO_APPROVE.name();
        }
    }

    /** Ключ кандидата из подписи — как wizAutoKey макета: lowercase, не-alnum → '-', краевые '-' срезаются. */
    static String slug(String label) {
        String slug = label.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
        return slug.replaceAll("^-+|-+$", "");
    }

    // вид ноды резолвим как рантайм (normalizeNodeKind): node_kind кладёт только FE-маппер,
    // канонический YAML хранит type или gate_kind
    static boolean isHumanInputNode(NodeModel node) {
        return "human_input".equalsIgnoreCase(TextUtil.trimToNull(node.getNodeKind()))
                || "human_input".equalsIgnoreCase(TextUtil.trimToNull(node.getType()))
                || "human_input".equalsIgnoreCase(TextUtil.trimToNull(node.getGateKind()));
    }

    private static String uniqueKey(String slug, Set<String> used) {
        String base = slug.isEmpty() ? "v" : slug;
        String candidate = base;
        int suffix = 2;
        while (!used.add(candidate)) {
            candidate = base + "-" + suffix++;
        }
        return candidate;
    }

    /** canonical@version по последнему '@'; version пустая или latest → null. */
    static String[] splitPin(String pin) {
        int at = pin.lastIndexOf('@');
        if (at <= 0 || at == pin.length() - 1) {
            return null;
        }
        String version = pin.substring(at + 1);
        if ("latest".equalsIgnoreCase(version)) {
            return null;
        }
        return new String[]{pin.substring(0, at), version};
    }

    // ── реестр и деталь ───────────────────────────────────────────────────────

    public List<SuiteSummaryView> listSuites(UUID projectId, String status) {
        StatusFilter filter = StatusFilter.parse(status);
        List<BenchSuiteEntity> suites = suiteRepository.findSuites(filter.dbStatus, projectId);
        // реестр без N+1: клетки и имена проектов — батчами, а не по запросу на сьют
        Map<UUID, List<BenchCellEntity>> cellsBySuite = new LinkedHashMap<>();
        for (BenchCellEntity cell : suiteRepository.findCellsBySuiteIdIn(
                suites.stream().map(BenchSuiteEntity::getId).toList())) {
            cellsBySuite.computeIfAbsent(cell.getSuiteId(), key -> new ArrayList<>()).add(cell);
        }
        Map<UUID, String> projectNames = projectNamesByProjectId(suites);
        List<SuiteSummaryView> result = new ArrayList<>(suites.size());
        for (BenchSuiteEntity suite : suites) {
            List<BenchCellEntity> cells = cellsBySuite.getOrDefault(suite.getId(), List.of());
            String derived = derivedStatus(suite, cells);
            if (filter.evaluatingOnly && !BenchCellStatus.EVALUATING.name().equals(derived)) {
                continue;
            }
            result.add(summaryOf(suite, cells, derived, BenchSuiteConfig.readMetaQuietly(suite.getConfigJson()),
                    projectNames.get(suite.getProjectId())));
        }
        return result;
    }

    public SuiteDetailsView getSuite(UUID suiteId) {
        BenchSuiteEntity suite = requireSuite(suiteId);
        // деталь поллится каждые 5с — без base64-вложений задач (их читают только старт/судья)
        BenchSuiteConfig config = requireMetaConfig(suite);
        List<BenchCellEntity> cells = orderCellsByConfig(suiteRepository.findCellsBySuiteId(suiteId), config);
        String derived = derivedStatus(suite, cells);
        String projectName = suite.getProjectId() == null ? null
                : projectRepository.findById(suite.getProjectId()).map(Project::getName).orElse(null);
        // агрегаты одного сьюта — без скана реестра listSuites (FE поллит деталь каждые 5с)
        SuiteSummaryView summary = summaryOf(suite, cells, derived, config, projectName);
        Map<UUID, Long> judgeTokens = judgeTokensByRunId(cells);
        List<CellView> cellViews = cells.stream()
                .map(cell -> toCellView(cell, suite.getJudgeFlow(), judgeTokens)).toList();
        return new SuiteDetailsView(summary,
                config.variants() == null ? List.of() : config.variants(),
                suiteTasks(config),
                cellViews);
    }

    private Map<UUID, String> projectNamesByProjectId(List<BenchSuiteEntity> suites) {
        Set<UUID> projectIds = new LinkedHashSet<>();
        for (BenchSuiteEntity suite : suites) {
            if (suite.getProjectId() != null) {
                projectIds.add(suite.getProjectId());
            }
        }
        Map<UUID, String> names = new LinkedHashMap<>();
        for (Project project : projectRepository.findAllById(projectIds)) {
            names.put(project.getId(), project.getName());
        }
        return names;
    }

    private SuiteSummaryView summaryOf(
            BenchSuiteEntity suite, List<BenchCellEntity> cells, String derivedStatus, BenchSuiteConfig config,
            String projectName) {
        Aggregates aggregates = aggregate(suite, config, cells);
        int variantsCount = config == null || config.variants() == null ? 0 : config.variants().size();
        int tasksCount = config == null || config.tasks() == null ? 0 : config.tasks().size();
        return new SuiteSummaryView(
                suite.getId(),
                suite.getName(),
                derivedStatus,
                variantsCount,
                tasksCount,
                aggregates.doneCount(),
                aggregates.okCount(),
                cells.size(),
                aggregates.byCand().stream().map(Integer::doubleValue).toList(),
                aggregates.avgByCand(),
                aggregates.nReady(),
                aggregates.verdict(),
                projectName,
                suite.getGates().name(),
                suite.getJudgeFlow(),
                suite.getCreatedBy(),
                suite.getCreatedAt());
    }

    /** tags/diff задач — из индекса (config-снимок их не хранит). */
    private List<SuiteTaskView> suiteTasks(BenchSuiteConfig config) {
        if (config.tasks() == null || config.tasks().isEmpty()) {
            return List.of();
        }
        Map<UUID, BenchTaskEntity> byId = new LinkedHashMap<>();
        for (BenchTaskEntity entity : benchTaskRepository.findByIdIn(
                config.tasks().keySet().stream().map(UUID::fromString).toList())) {
            byId.put(entity.getId(), entity);
        }
        List<SuiteTaskView> tasks = new ArrayList<>(byId.size());
        config.tasks().forEach((taskId, snapshot) -> {
            BenchTaskEntity entity = byId.get(UUID.fromString(taskId));
            tasks.add(new SuiteTaskView(
                    UUID.fromString(taskId),
                    snapshot.taskKey(),
                    snapshot.title(),
                    entity != null && entity.getTags() != null ? entity.getTags() : List.of(),
                    entity == null || entity.getDiff() == null
                            ? null
                            : entity.getDiff().name().toLowerCase(Locale.ROOT)));
        });
        return tasks;
    }

    private CellView toCellView(BenchCellEntity cell, String judgeFlow, Map<UUID, Long> judgeTokensByRunId) {
        List<JudgeOutRecord> judgeOut = parseJudgeOut(cell.getJudgeOut());
        SuiteDetailsView.MetricsView metrics = cell.getTokIn() == null && cell.getTokOut() == null
                && cell.getTokCached() == null && cell.getDurationMs() == null
                ? null
                : new SuiteDetailsView.MetricsView(
                        cell.getTokIn(), cell.getTokOut(), cell.getTokCached(), cell.getDurationMs());
        return new CellView(
                cell.getId(),
                cell.getTaskId(),
                cell.getVariantKey(),
                cell.getAttempt(),
                cell.getStatus().name(),
                cell.getErrorCode(),
                cell.getNote(),
                cell.getRunId(),
                judgeOut,
                needsHuman(judgeOut),
                agg(judgeOut, cell.isJudgeFailed()),
                nUnknown(judgeOut, cell.isJudgeFailed()),
                metrics,
                new SuiteDetailsView.JudgeView(
                        judgeFlow,
                        cell.getJudgeRunId(),
                        cell.isJudgeCacheHit(),
                        cell.isJudgeFailed(),
                        cell.getJudgeRunId() == null ? null : judgeTokensByRunId.get(cell.getJudgeRunId())));
    }

    /** Токены судейских ранов — лёгкая проекция одним батчем, без жирных TEXT-колонок рана. */
    private Map<UUID, Long> judgeTokensByRunId(List<BenchCellEntity> cells) {
        List<UUID> judgeRunIds = cells.stream()
                .map(BenchCellEntity::getJudgeRunId)
                .filter(id -> id != null)
                .toList();
        if (judgeRunIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, Long> tokens = new LinkedHashMap<>();
        for (BenchSuiteRepository.JudgeRunTokens row : suiteRepository.findJudgeRunTokens(judgeRunIds)) {
            Long total = parseTotalTokens(row.tokenUsageJson());
            if (total != null) {
                tokens.put(row.runId(), total);
            }
        }
        return tokens;
    }

    private static Long parseTotalTokens(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            TokenUsagePayload usage = JSON.readValue(json, TokenUsagePayload.class);
            return usage.known() ? usage.totalTokens() : null;
        } catch (Exception ex) {
            return null;
        }
    }

    /** EVALUATING производный: сьют RUNNING && есть клетки EVALUATING (BUILD_PLAN §3). */
    private static String derivedStatus(BenchSuiteEntity suite, List<BenchCellEntity> cells) {
        if (suite.getStatus() == BenchSuiteStatus.RUNNING) {
            for (BenchCellEntity cell : cells) {
                if (cell.getStatus() == BenchCellStatus.EVALUATING) {
                    return BenchCellStatus.EVALUATING.name();
                }
            }
        }
        return suite.getStatus().name();
    }

    private static List<BenchCellEntity> orderCellsByConfig(List<BenchCellEntity> cells, BenchSuiteConfig config) {
        Map<UUID, Integer> taskOrder = new LinkedHashMap<>();
        if (config.tasks() != null) {
            int i = 0;
            for (String taskId : config.tasks().keySet()) {
                taskOrder.putIfAbsent(UUID.fromString(taskId), i++);
            }
        }
        Map<String, Integer> variantOrder = new LinkedHashMap<>();
        if (config.variants() != null) {
            for (int i = 0; i < config.variants().size(); i++) {
                variantOrder.putIfAbsent(config.variants().get(i).key(), i);
            }
        }
        return cells.stream()
                .sorted(Comparator
                        .comparing((BenchCellEntity cell) -> taskOrder.getOrDefault(cell.getTaskId(), Integer.MAX_VALUE))
                        .thenComparing(cell -> variantOrder.getOrDefault(cell.getVariantKey(), Integer.MAX_VALUE))
                        .thenComparing(cell -> cell.getId().toString()))
                .toList();
    }

    // ── отмена / rerun / override ─────────────────────────────────────────────

    /**
     * Отмена: сьют → CANCELLED одной планировочной транзакцией. Частичный итог
     * сохраняют только ЗАВЕРШЁННЫЕ клетки; RUNNING-клетки гасим вместе с ранами —
     * их гейты при AUTO_APPROVE после отмены сьюта никто больше не закрыл бы
     * (диспетчер тикует только RUNNING-сьюты), и они вечно держали бы слоты. Повторная
     * отмена — no-op.
     */
    public void cancel(UUID suiteId, String actorUsername) {
        BenchSuiteEntity suite = requireSuite(suiteId);
        if (suite.getStatus() == BenchSuiteStatus.CANCELLED) {
            return;
        }
        if (suite.getStatus().isTerminal()) {
            throw new ConflictException("bench suite is already terminal: " + suiteId);
        }
        transactionTemplate.executeWithoutResult(status -> {
            // FOR UPDATE, как в rerunInTx: сериализует с advanceSuite — без лока гонка
            // даёт 500 по concurrent-модификации вместо честного 409.
            BenchSuiteEntity fresh = suiteRepository.findSuiteByIdForUpdate(suiteId)
                    .orElseThrow(() -> new NotFoundException("bench suite not found: " + suiteId));
            if (fresh.getStatus() == BenchSuiteStatus.CANCELLED) {
                return;
            }
            if (fresh.getStatus().isTerminal()) {
                throw new ConflictException("bench suite is already terminal: " + suiteId);
            }
            fresh.setStatus(BenchSuiteStatus.CANCELLED);
            suiteRepository.saveSuite(fresh);
            // контракт отмены: неначатые клетки терминальны (SKIPPED)
            suiteRepository.casSkipPendingCells(suiteId, "suite_cancelled");
        });
        cancelRunningCells(suiteId, actorUsername);
    }

    /** Раны RUNNING-клеток отменённого сьюта останавливаем, клетки → FAILED/suite_cancelled. */
    private void cancelRunningCells(UUID suiteId, String actorUsername) {
        for (BenchCellEntity cell : suiteRepository.findCellsBySuiteId(suiteId)) {
            if (cell.getStatus() != BenchCellStatus.RUNNING) {
                continue;
            }
            if (cell.getRunId() != null) {
                try {
                    // атрибуция в аудите рана: кто погасил эксперимент, а не безымянный system
                    executionCancelUseCase.cancelRun(cell.getRunId(), actorUser(actorUsername));
                } catch (RuntimeException ex) {
                    log.warn("bench_cancel_run_failed run_id={} error={}", cell.getRunId(), ex.getMessage());
                }
            }
            try {
                transactionTemplate.executeWithoutResult(status -> {
                    BenchCellEntity fresh = suiteRepository.findCellById(cell.getId()).orElse(null);
                    if (fresh == null || fresh.getStatus() != BenchCellStatus.RUNNING) {
                        return;
                    }
                    fresh.setStatus(BenchCellStatus.FAILED);
                    fresh.setErrorCode("suite_cancelled");
                    suiteRepository.saveCell(fresh);
                });
            } catch (OptimisticLockingFailureException ex) {
                log.warn("bench_cancel_cell_conflict cell_id={}", cell.getId());
            }
        }
    }

    /**
     * Перезапуск клетки: attempt+1, latest-wins, клетка → PENDING. Рерун оживляет и
     * терминальный сьют (advanceSuite закрыл его через секунду после последней клетки —
     * иначе кнопка реруна была бы навсегда 409). Одна транзакция под пессимистичным
     * локом сьюта сериализуется с advanceSuite — сьют не закроется поверх свежей
     * PENDING-клетки (зомби, которого диспетчер больше никогда не подал бы).
     */
    public void rerunCell(UUID suiteId, UUID cellId, String actorUsername) {
        BenchCellEntity cell = requireCell(suiteId, cellId);
        if (!cell.getStatus().isTerminal()) {
            throw new ConflictException("bench cell is not terminal: " + cell.getId());
        }
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                rerunInTx(suiteId, cellId, fresh -> {
                    fresh.setAttempt(fresh.getAttempt() + 1);
                    resetCellForRerun(fresh);
                    fresh.setStatus(BenchCellStatus.PENDING);
                });
                return;
            } catch (OptimisticLockingFailureException ex) {
                if (attempt == 3) {
                    throw ex;
                }
            }
        }
    }

    /**
     * Перезапуск судьи: кэш инвалидируется по составному ключу клетки (judge_pack_hash),
     * сбрасываются только судейские поля — run_id и замороженные метрики рана не трогаем
     * (freeze-once). Клетка → EVALUATING, конвейер подберёт её на следующем тике финализатора.
     */
    public void rerunJudge(UUID suiteId, UUID cellId, String actorUsername) {
        BenchCellEntity cell = requireCell(suiteId, cellId);
        if (!cell.getStatus().isTerminal()) {
            throw new ConflictException("bench cell is not terminal: " + cell.getId());
        }
        // без рана кандидата финализатор EVALUATING-клетку не подберёт (crash-окно) — не вешаем
        if (cell.getRunId() == null) {
            throw new ConflictException("bench cell has no candidate run to judge: " + cell.getId());
        }
        // retention снёс воркспейс кандидата — судья получил бы пустой дифф и затёр валидный вердикт
        boolean workspaceCleared = runRepository.findById(cell.getRunId())
                .map(run -> run.getClearedAt() != null)
                .orElse(false);
        if (workspaceCleared) {
            throw new ConflictException("candidate workspace cleared, rerun the cell: " + cell.getId());
        }
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                BenchSuiteEntity suite = requireSuite(cell.getSuiteId());
                judgeService.invalidate(cell.getJudgePackHash(), suite.getJudgeFlow());
                judgeService.resetAttempts(cell.getId());
                rerunInTx(suiteId, cellId, fresh -> {
                    fresh.setJudgeRunId(null);
                    fresh.setJudgeOut(null);
                    fresh.setJudgeFailed(false);
                    fresh.setJudgeCacheHit(false);
                    fresh.setJudgePackHash(null);
                    fresh.setStatus(BenchCellStatus.EVALUATING);
                });
                return;
            } catch (OptimisticLockingFailureException ex) {
                if (attempt == 3) {
                    throw ex;
                }
            }
        }
    }

    /** Рерун одной tx: лок сьюта → гвард клетки → мутация → реопен терминального сьюта. */
    private void rerunInTx(UUID suiteId, UUID cellId, Consumer<BenchCellEntity> change) {
        transactionTemplate.executeWithoutResult(status -> {
            BenchSuiteEntity suite = suiteRepository.findSuiteByIdForUpdate(suiteId)
                    .orElseThrow(() -> new NotFoundException("bench suite not found: " + suiteId));
            BenchCellEntity fresh = requireCell(suiteId, cellId);
            if (!fresh.getStatus().isTerminal()) {
                throw new ConflictException("bench cell is not terminal: " + cellId);
            }
            change.accept(fresh);
            suiteRepository.saveCell(fresh);
            if (suite.getStatus().isTerminal()) {
                suite.setStatus(BenchSuiteStatus.RUNNING);
                suiteRepository.saveSuite(suite);
            }
        });
    }

    /** Override квадрата судьи: приоритет человек &gt; судья; author = «human:&lt;login&gt;». */
    public void overrideScore(
            UUID suiteId, UUID cellId, String metricKey, Double score, String comment, String actorUsername) {
        if (metricKey == null || metricKey.isBlank()) {
            throw new ValidationException("metricKey is required");
        }
        if (score == null) {
            throw new ValidationException("score is required");
        }
        if (score < 0 || score > 5) {
            throw new ValidationException("score must be between 0 and 5");
        }
        String trimmedComment = TextUtil.trimToNull(comment);
        // Эталон = 5 — максимум шкалы: любое отклонение обязано иметь комментарий
        if (score != 5 && trimmedComment == null) {
            throw new ValidationException("comment is required when score differs from 5");
        }
        if (trimmedComment != null && trimmedComment.length() > OVERRIDE_COMMENT_MAX_LENGTH) {
            throw new ValidationException("comment must be at most "
                    + OVERRIDE_COMMENT_MAX_LENGTH + " characters");
        }
        String key = metricKey.trim();
        String author = "human:" + (TextUtil.trimToNull(actorUsername) == null
                ? DEFAULT_ACTOR : actorUsername.trim());
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                transactionTemplate.executeWithoutResult(status -> {
                    BenchCellEntity cell = requireCell(suiteId, cellId);
                    if (!cell.getStatus().isTerminal()) {
                        throw new ConflictException("bench cell is not terminal: " + cell.getId());
                    }
                    List<JudgeOutRecord> records = parseJudgeOut(cell.getJudgeOut());
                    if (records.isEmpty()) {
                        throw new ConflictException("bench cell has no judge verdict to override: " + cell.getId());
                    }
                    int index = -1;
                    for (int i = 0; i < records.size(); i++) {
                        if (key.equals(records.get(i).key())) {
                            index = i;
                            break;
                        }
                    }
                    if (index < 0) {
                        throw new ValidationException("unknown bench metric for cell: " + key);
                    }
                    JudgeOutRecord previous = records.get(index);
                    records.set(index, new JudgeOutRecord(
                            previous.key(),
                            score,
                            trimmedComment,
                            null,
                            false,
                            true,
                            author));
                    cell.setJudgeOut(BenchJudgeOut.toJson(records));
                    suiteRepository.saveCell(cell);
                });
                return;
            } catch (OptimisticLockingFailureException ex) {
                log.warn("bench_score_override_conflict cell_id={} attempt={}", cellId, attempt);
            }
        }
        throw new ConflictException("bench cell score override conflict: " + cellId);
    }

    // ── экспорт ───────────────────────────────────────────────────────────────

    public SuiteExportResult export(UUID suiteId, String format) {
        BenchSuiteEntity suite = requireSuite(suiteId);
        // экспорту хватает мета-полей (task_key/variants); байты вложений ему не нужны
        BenchSuiteConfig config = requireMetaConfig(suite);
        List<BenchCellEntity> cells = orderCellsByConfig(
                suiteRepository.findCellsBySuiteId(suiteId), config);
        String shortId = suite.getId().toString().substring(0, 8);
        String normalized = format == null ? "" : format.trim();
        return switch (normalized) {
            case "summary_csv" -> new SuiteExportResult(
                    "bench-suite-" + shortId + "-summary.csv",
                    "text/csv;charset=UTF-8",
                    summaryCsv(config, cells).getBytes(StandardCharsets.UTF_8));
            case "judge_json" -> new SuiteExportResult(
                    "bench-suite-" + shortId + "-judge.json",
                    "application/json",
                    judgeJson(config, cells).getBytes(StandardCharsets.UTF_8));
            default -> throw new ValidationException(
                    "unsupported export format: " + normalized + " (summary_csv | judge_json)");
        };
    }

    private String summaryCsv(BenchSuiteConfig config, List<BenchCellEntity> cells) {
        Map<UUID, String> taskKeyById = taskKeyById(config);
        StringBuilder csv = new StringBuilder("task,candidate,agg,status,overrides\n");
        for (BenchCellEntity cell : cells) {
            List<JudgeOutRecord> judgeOut = parseJudgeOut(cell.getJudgeOut());
            List<String> overrides = judgeOut.stream()
                    .filter(record -> Boolean.TRUE.equals(record.human()))
                    .map(record -> record.key() + "=" + record.score() + "@" + record.author())
                    .toList();
            Double cellAgg = cellAgg(cell);
            csv.append(csv(taskKeyById.getOrDefault(cell.getTaskId(), cell.getTaskId().toString())))
                    .append(',').append(csv(cell.getVariantKey()))
                    .append(',').append(csv(cellAgg == null ? "" : String.valueOf(cellAgg)))
                    .append(',').append(csv(cell.getStatus().name()))
                    .append(',').append(csv(String.join(";", overrides)))
                    .append('\n');
        }
        return csv.toString();
    }

    private String judgeJson(BenchSuiteConfig config, List<BenchCellEntity> cells) {
        Map<UUID, String> taskKeyById = taskKeyById(config);
        ArrayNode root = JSON.createArrayNode();
        for (BenchCellEntity cell : cells) {
            ObjectNode entry = JSON.createObjectNode();
            entry.put("task", taskKeyById.getOrDefault(cell.getTaskId(), cell.getTaskId().toString()));
            entry.put("candidate", cell.getVariantKey());
            entry.put("judge_failed", cell.isJudgeFailed());
            ArrayNode records = entry.putArray("judge_out");
            for (JudgeOutRecord record : parseJudgeOut(cell.getJudgeOut())) {
                ObjectNode node = records.addObject();
                node.put("key", record.key());
                if (record.score() == null) {
                    node.putNull("score");
                } else {
                    node.put("score", record.score());
                }
                if (record.comment() != null) {
                    node.put("comment", record.comment());
                }
                if (record.reason() != null) {
                    node.put("reason", record.reason());
                }
                if (record.needsHuman() != null) {
                    node.put("needsHuman", record.needsHuman());
                }
                if (record.human() != null) {
                    node.put("human", record.human());
                }
                if (record.author() != null) {
                    node.put("author", record.author());
                }
            }
            root.add(entry);
        }
        try {
            return JSON.writerWithDefaultPrettyPrinter().writeValueAsString(root);
        } catch (Exception ex) {
            throw new ValidationException("Failed to build judge export: " + ex.getMessage());
        }
    }

    private static Map<UUID, String> taskKeyById(BenchSuiteConfig config) {
        Map<UUID, String> byId = new LinkedHashMap<>();
        if (config.tasks() != null) {
            config.tasks().forEach((taskId, snapshot) -> byId.put(UUID.fromString(taskId), snapshot.taskKey()));
        }
        return byId;
    }

    private static String csv(String value) {
        if (value == null) {
            return "";
        }
        if (value.contains(",") || value.contains("\"") || value.contains("\n") || value.contains(";")) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }

    // ── производные величины (не хранятся) ────────────────────────────────────

    /** Все клетки терминальны → COMPLETED (есть DONE) | FAILED; терминальный сьют не трогаем. */
    public void advanceSuite(UUID suiteId) {
        try {
            transactionTemplate.executeWithoutResult(status -> {
                // лок ДО чтения клеток: сериализация с реруном, реопенящим терминальный сьют
                BenchSuiteEntity suite = suiteRepository.findSuiteByIdForUpdate(suiteId).orElse(null);
                if (suite == null || suite.getStatus().isTerminal()) {
                    return;
                }
                List<BenchCellEntity> cells = suiteRepository.findCellsBySuiteId(suiteId);
                if (cells.isEmpty()) {
                    return;
                }
                boolean anyActive = cells.stream().anyMatch(cell -> !cell.getStatus().isTerminal());
                if (anyActive) {
                    return;
                }
                suite.setStatus(cells.stream().anyMatch(cell -> cell.getStatus() == BenchCellStatus.DONE)
                        ? BenchSuiteStatus.COMPLETED
                        : BenchSuiteStatus.FAILED);
                suiteRepository.saveSuite(suite);
            });
        } catch (OptimisticLockingFailureException ex) {
            // параллельный писатель закрыл переход первым — статус идемпотентен
        }
    }

    public record Aggregates(
            int doneCount,
            int okCount,
            List<Integer> byCand,
            List<Double> avgByCand,
            List<Integer> nReady,
            SuiteSummaryView.VerdictView verdict
    ) {}

    public Aggregates aggregate(BenchSuiteEntity suite, BenchSuiteConfig config, List<BenchCellEntity> cells) {
        List<BenchSuiteConfig.Variant> variants = config == null || config.variants() == null
                ? List.of() : config.variants();
        List<Integer> byCand = new ArrayList<>(variants.size());
        List<Double> avgByCand = new ArrayList<>(variants.size());
        List<Integer> nReady = new ArrayList<>(variants.size());
        Map<String, Double> avgByKey = new LinkedHashMap<>();
        for (BenchSuiteConfig.Variant variant : variants) {
            int done = 0;
            int ready = 0;
            double sum = 0.0;
            for (BenchCellEntity cell : cells) {
                if (!cell.getVariantKey().equals(variant.key())) {
                    continue;
                }
                if (cell.getStatus().isTerminal()) {
                    done++;
                }
                Double cellAgg = cellAgg(cell);
                if (cellAgg != null) {
                    ready++;
                    sum += cellAgg;
                }
            }
            byCand.add(done);
            avgByCand.add(ready == 0 ? null : round1(sum / ready));
            nReady.add(ready);
            if (ready > 0) {
                avgByKey.put(variant.key(), round1(sum / ready));
            }
        }
        int doneCount = 0;
        int okCount = 0;
        for (BenchCellEntity cell : cells) {
            if (cell.getStatus().isTerminal()) {
                doneCount++;
            }
            if (cell.getStatus() == BenchCellStatus.DONE) {
                okCount++;
            }
        }
        // вердикт — только по терминальному сьюту: для RUNNING это частичные данные
        SuiteSummaryView.VerdictView verdict = suite.getStatus().isTerminal()
                ? verdictOf(suite.getStatus(), variants, cells, avgByKey)
                : none();
        return new Aggregates(doneCount, okCount, byCand, avgByCand, nReady, verdict);
    }

    /**
     * Вердикт (макет §4.5): none — сьют не терминален или нет данных; tie — все кандидаты
     * с данными равны (Δ после округления 0.0); win — лучший по avgByCand, margin = avg − 5
     * (дельта к эталону, всегда ≤ 0), wins «W/M» по taskWinner (максимум agg строки,
     * равенство → ничья), ties — число ничьих строк.
     */
    public static SuiteSummaryView.VerdictView verdict(
            BenchSuiteStatus suiteStatus, BenchSuiteConfig config, List<BenchCellEntity> cells) {
        if (!suiteStatus.isTerminal() || config == null || config.variants() == null) {
            return none();
        }
        return verdictOf(suiteStatus, config.variants(), cells, avgByKey(config.variants(), cells));
    }

    private static SuiteSummaryView.VerdictView verdictOf(
            BenchSuiteStatus suiteStatus,
            List<BenchSuiteConfig.Variant> variants,
            List<BenchCellEntity> cells,
            Map<String, Double> avgByKey
    ) {
        if (avgByKey.isEmpty()) {
            return none();
        }
        double max = avgByKey.values().stream().mapToDouble(Double::doubleValue).max().orElse(0.0);
        double min = avgByKey.values().stream().mapToDouble(Double::doubleValue).min().orElse(0.0);
        if (avgByKey.size() >= 2 && max == min) {
            return new SuiteSummaryView.VerdictView("tie", null, null, null, null, round1(max - min));
        }
        Map<UUID, List<BenchCellEntity>> cellsByTask = cellsByTask(cells);
        // лучший: max avg; при равенстве — больше побед строк, затем младший ordinal
        Map<String, Integer> winsByKey = taskWins(cellsByTask);
        BenchSuiteConfig.Variant best = null;
        for (BenchSuiteConfig.Variant variant : variants) {
            if (!avgByKey.containsKey(variant.key())) {
                continue;
            }
            if (best == null
                    || avgByKey.get(variant.key()) > avgByKey.get(best.key())
                    || (avgByKey.get(variant.key()).equals(avgByKey.get(best.key()))
                        && winsByKey.getOrDefault(variant.key(), 0) > winsByKey.getOrDefault(best.key(), 0))) {
                best = variant;
            }
        }
        int tasksWithData = 0;
        int ties = 0;
        for (List<BenchCellEntity> row : cellsByTask.values()) {
            LinkedHashSet<String> winners = taskWinnerKeys(row);
            if (winners == null) {
                continue;
            }
            tasksWithData++;
            if (winners.size() > 1) {
                ties++;
            }
        }
        int wins = winsByKey.getOrDefault(best.key(), 0);
        return new SuiteSummaryView.VerdictView(
                "win",
                best.ordinal(),
                round1(avgByKey.get(best.key()) - 5.0),
                wins + "/" + tasksWithData,
                ties,
                null);
    }

    private static Map<String, Double> avgByKey(List<BenchSuiteConfig.Variant> variants, List<BenchCellEntity> cells) {
        Map<String, Double> avgByKey = new LinkedHashMap<>();
        for (BenchSuiteConfig.Variant variant : variants) {
            int ready = 0;
            double sum = 0.0;
            for (BenchCellEntity cell : cells) {
                if (!cell.getVariantKey().equals(variant.key())) {
                    continue;
                }
                Double cellAgg = cellAgg(cell);
                if (cellAgg != null) {
                    ready++;
                    sum += cellAgg;
                }
            }
            if (ready > 0) {
                avgByKey.put(variant.key(), round1(sum / ready));
            }
        }
        return avgByKey;
    }

    private static Map<UUID, List<BenchCellEntity>> cellsByTask(List<BenchCellEntity> cells) {
        Map<UUID, List<BenchCellEntity>> cellsByTask = new LinkedHashMap<>();
        for (BenchCellEntity cell : cells) {
            cellsByTask.computeIfAbsent(cell.getTaskId(), key -> new ArrayList<>()).add(cell);
        }
        return cellsByTask;
    }

    // ключи кандидатов с максимальным agg строки; null — в строке нет данных
    private static LinkedHashSet<String> taskWinnerKeys(List<BenchCellEntity> row) {
        double max = -1.0;
        LinkedHashSet<String> winners = new LinkedHashSet<>();
        for (BenchCellEntity cell : row) {
            Double cellAgg = cellAgg(cell);
            if (cellAgg == null) {
                continue;
            }
            if (cellAgg > max) {
                max = cellAgg;
                winners.clear();
            }
            if (cellAgg == max) {
                winners.add(cell.getVariantKey());
            }
        }
        return winners.isEmpty() ? null : winners;
    }

    private static Map<String, Integer> taskWins(Map<UUID, List<BenchCellEntity>> cellsByTask) {
        Map<String, Integer> wins = new LinkedHashMap<>();
        for (List<BenchCellEntity> row : cellsByTask.values()) {
            LinkedHashSet<String> winners = taskWinnerKeys(row);
            if (winners == null || winners.size() != 1) {
                continue;
            }
            wins.merge(winners.iterator().next(), 1, Integer::sum);
        }
        return wins;
    }

    private static SuiteSummaryView.VerdictView none() {
        return new SuiteSummaryView.VerdictView("none", null, null, null, null, null);
    }

    // ── judgeOut-производные клетки (макет §3.5/§4.1) ────────────────────────

    public static List<JudgeOutRecord> parseJudgeOut(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return List.of();
        }
        try {
            // единый контракт с писателем BenchJudgeOut.toJson (snake_case) и артефактом судьи
            return BenchJudgeOut.parseJson(rawJson);
        } catch (Exception ex) {
            return List.of();
        }
    }

    /** Итог клетки = среднее известных score (округление 0.1); judge_failed → итога нет. */
    public static Double agg(List<JudgeOutRecord> records, boolean judgeFailed) {
        if (judgeFailed || records == null || records.isEmpty()) {
            return null;
        }
        double sum = 0.0;
        int known = 0;
        for (JudgeOutRecord record : records) {
            if (record.score() != null) {
                sum += record.score();
                known++;
            }
        }
        return known == 0 ? null : round1(sum / known);
    }

    public static Double cellAgg(BenchCellEntity cell) {
        return agg(parseJudgeOut(cell.getJudgeOut()), cell.isJudgeFailed());
    }

    public static boolean needsHuman(List<JudgeOutRecord> records) {
        if (records == null) {
            return false;
        }
        return records.stream().anyMatch(record -> Boolean.TRUE.equals(record.needsHuman()));
    }

    public static int nUnknown(List<JudgeOutRecord> records, boolean judgeFailed) {
        if (records == null || records.isEmpty()) {
            return 0;
        }
        if (judgeFailed) {
            return records.size();
        }
        return (int) records.stream().filter(record -> record.score() == null).count();
    }

    public static double round1(double value) {
        return Math.round(value * 10.0) / 10.0;
    }

    // ── внутренний контур ────────────────────────────────────────────────────

    /** Снимок условий: кандидаты + задачи (пин базы, имена вложений — байты в таблице) + судья. */
    private BenchSuiteConfig buildConfig(UUID suiteId, StartBenchSuiteCommand command, Report report) {
        Map<String, String> baseShas = resolveBaseShas(suiteId, command.projectId(), report.tasks());
        Map<String, BenchSuiteConfig.TaskSnapshot> tasks = new LinkedHashMap<>();
        for (BenchTaskService.TaskDetail detail : report.tasks()) {
            BenchTaskModel task = detail.task();
            // эталон — те же вложения с именами reference/*: дискриминатор один, префикс имени
            List<BenchSuiteConfig.Attachment> names = new ArrayList<>(
                    detail.attachments().size() + detail.referenceFiles().size());
            for (BenchTaskService.AttachmentFile attachment : detail.attachments()) {
                names.add(new BenchSuiteConfig.Attachment(attachment.name(), null));
            }
            for (BenchTaskService.AttachmentFile reference : detail.referenceFiles()) {
                names.add(new BenchSuiteConfig.Attachment(reference.name(), null));
            }
            tasks.put(detail.taskId().toString(), new BenchSuiteConfig.TaskSnapshot(
                    task.id(),
                    task.title(),
                    task.baseRef(),
                    baseShas.get(task.baseRef()),
                    detail.taskHash(),
                    task.instruction(),
                    names,
                    task.judge() == null ? null
                            : task.judge().metrics().stream()
                                    .map(metric -> new BenchSuiteConfig.JudgeMetric(metric.key(), metric.what()))
                                    .toList()));
        }
        String[] judgePin = splitPin(report.judgeFlow());
        return new BenchSuiteConfig(
                BenchSuiteConfig.SCHEMA,
                report.variants(),
                tasks,
                new BenchSuiteConfig.Judge(
                        report.judgeCanonical() != null ? report.judgeCanonical()
                                : judgePin == null ? report.judgeFlow() : judgePin[0],
                        report.judgeVersion() != null ? report.judgeVersion()
                                : judgePin == null ? null : judgePin[1],
                        null));
    }

    private Map<String, String> resolveBaseShas(
            UUID suiteId, UUID projectId, List<BenchTaskService.TaskDetail> tasks) {
        LinkedHashSet<String> baseRefs = new LinkedHashSet<>();
        for (BenchTaskService.TaskDetail task : tasks) {
            if (task.task().baseRef() != null) {
                baseRefs.add(task.task().baseRef());
            }
        }
        if (baseRefs.isEmpty()) {
            return Map.of();
        }
        return baseShaResolver.resolveBaseShas(projectId, baseRefs, suiteId);
    }

    private static String writeConfig(BenchSuiteConfig config) {
        try {
            return BenchSuiteConfig.write(config);
        } catch (RuntimeException ex) {
            throw new ValidationException("Failed to serialize bench suite config: " + ex.getMessage());
        }
    }

    private static BenchSuiteConfig requireMetaConfig(BenchSuiteEntity suite) {
        BenchSuiteConfig config = BenchSuiteConfig.readMetaQuietly(suite.getConfigJson());
        if (config == null) {
            throw new ValidationException("bench suite config is unreadable: " + suite.getId());
        }
        return config;
    }

    // identity-порт берёт username из User — строкового API у cancelRun нет
    private static User actorUser(String actorUsername) {
        String username = TextUtil.trimToNull(actorUsername) == null ? DEFAULT_ACTOR : actorUsername.trim();
        return User.builder().username(username).displayName(username).build();
    }

    private static void resetCellForRerun(BenchCellEntity cell) {
        cell.setErrorCode(null);
        cell.setNote(null);
        cell.setRunId(null);
        cell.setJudgeRunId(null);
        cell.setJudgeOut(null);
        cell.setJudgeFailed(false);
        cell.setJudgeCacheHit(false);
        cell.setJudgePackHash(null);
        cell.setTokIn(null);
        cell.setTokOut(null);
        cell.setTokCached(null);
        cell.setDurationMs(null);
    }

    private BenchSuiteEntity requireSuite(UUID suiteId) {
        return suiteRepository.findSuiteById(suiteId)
                .orElseThrow(() -> new NotFoundException("bench suite not found: " + suiteId));
    }

    private BenchCellEntity requireCell(UUID suiteId, UUID cellId) {
        if (suiteId == null || cellId == null) {
            throw new ValidationException("suiteId and cellId are required");
        }
        return suiteRepository.findCellBySuiteIdAndId(suiteId, cellId)
                .orElseThrow(() -> new NotFoundException("bench cell not found: " + cellId));
    }

    private record StatusFilter(BenchSuiteStatus dbStatus, boolean evaluatingOnly) {
        static StatusFilter parse(String status) {
            String normalized = status == null || status.isBlank() ? null : status.trim();
            if (normalized == null) {
                return new StatusFilter(null, false);
            }
            if (BenchCellStatus.EVALUATING.name().equalsIgnoreCase(normalized)) {
                return new StatusFilter(BenchSuiteStatus.RUNNING, true);
            }
            try {
                return new StatusFilter(BenchSuiteStatus.valueOf(normalized.toUpperCase(Locale.ROOT)), false);
            } catch (IllegalArgumentException ex) {
                throw new ValidationException("unsupported suite status filter: " + status);
            }
        }
    }
}
