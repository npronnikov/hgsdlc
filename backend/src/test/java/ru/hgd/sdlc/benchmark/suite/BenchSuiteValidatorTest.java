package ru.hgd.sdlc.benchmark.suite;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.benchmark.BenchTaskService;
import ru.hgd.sdlc.application.benchmark.port.in.command.StartBenchSuiteCommand;
import ru.hgd.sdlc.application.benchmark.port.out.BenchSuiteRepository;
import ru.hgd.sdlc.application.benchmark.result.BenchTaskModel;
import ru.hgd.sdlc.application.benchmark.suite.BenchSuiteService;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.shared.content.JsonSchemaValidator;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

/** Гварды pre-flight создания эксперимента (BUILD_PLAN §5). */
class BenchSuiteValidatorTest {

    private static final UUID PROJECT_ID = UUID.fromString("8f3c2a1e-6b0b-4c9a-9d2e-000000000001");
    private static final UUID TASK_ID = UUID.fromString("8f3c2a1e-6b0b-4c9a-9d2e-0000000000aa");

    private final BenchTaskService benchTaskService = Mockito.mock(BenchTaskService.class);
    private final WorkflowRepository workflowRepository = Mockito.mock(WorkflowRepository.class);
    private final ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
    private final SystemSettingStore systemSettingStore = Mockito.mock(SystemSettingStore.class);

    private BenchSuiteService service;

    @BeforeEach
    void setUp() {
        service = new BenchSuiteService(
                Mockito.mock(BenchSuiteRepository.class),
                Mockito.mock(ExecutionRunRepository.class),
                projectRepository,
                benchTaskService,
                null,
                workflowRepository,
                new FlowYamlParser(new JsonSchemaValidator(new ObjectMapper())),
                systemSettingStore,
                null,
                null,
                null,
                null,
                null);
        Mockito.when(systemSettingStore.getBenchJudgeFlow()).thenReturn(null);
        Mockito.when(projectRepository.findById(PROJECT_ID)).thenReturn(Optional.of(Project.builder()
                .id(PROJECT_ID)
                .name("Kopeyka")
                .status(ProjectStatus.ACTIVE)
                .benchTasksDir("/tmp/bench-tasks")
                .build()));
        Mockito.when(benchTaskService.loadTask(Mockito.eq(PROJECT_ID), Mockito.any(UUID.class)))
                .thenReturn(taskDetail(TASK_ID, "fix-budget-rounding"));
        stubPublishedFlow("bench-impl", "3.1.0");
        stubPublishedFlow("bench-tdd", "2.4.0");
        stubPublishedFlow("bench-judge", "1.0");
    }

    private void stubPublishedFlow(String canonical, String version) {
        Mockito.when(workflowRepository.findFirstByCanonicalName(canonical)).thenReturn(Optional.of(
                FlowVersion.builder()
                        .id(UUID.randomUUID())
                        .canonicalName(canonical)
                        .version(version)
                        .status(FlowStatus.PUBLISHED)
                        .lifecycleStatus(FlowLifecycleStatus.ACTIVE)
                        .codingAgent("claude")
                        .build()));
    }

    private static BenchTaskService.TaskDetail taskDetail(UUID taskId, String taskKey) {
        BenchTaskModel model = new BenchTaskModel(
                "bench-task/1",
                taskKey,
                "Починить округление бюджета",
                PROJECT_ID.toString(),
                "main",
                List.of("reports"),
                "easy",
                "Починить округление бюджета в суточных отчётах.",
                List.of());
        return new BenchTaskService.TaskDetail(taskId, model, "hash-" + taskKey, List.of(), List.of());
    }

    private static List<StartBenchSuiteCommand.Variant> variants(
            StartBenchSuiteCommand.Variant... variants) {
        return List.of(variants);
    }

    private static StartBenchSuiteCommand.Variant v(String label, String canonical, String version, String model) {
        return new StartBenchSuiteCommand.Variant(label, canonical, version, model);
    }

    private StartBenchSuiteCommand cmd(
            String name,
            String gates,
            String judgeFlow,
            List<StartBenchSuiteCommand.Variant> variants,
            List<UUID> taskIds
    ) {
        return new StartBenchSuiteCommand(name, PROJECT_ID, gates, judgeFlow, variants, taskIds);
    }

    private StartBenchSuiteCommand cmd(List<StartBenchSuiteCommand.Variant> variants) {
        return cmd("s", "AUTO_APPROVE", "bench-judge@1.0", variants, List.of(TASK_ID));
    }

    private StartBenchSuiteCommand cmd() {
        return cmd("эксперимент", "AUTO_APPROVE", "bench-judge@1.0",
                variants(v("Direct", "bench-impl", "3.1.0", null), v("TDD", "bench-tdd", "2.4.0", "claude-sonnet")),
                List.of(TASK_ID));
    }

    /** Отрицательный кейс: validate не ок и среди ошибок есть ожидаемая. */
    private void expectError(StartBenchSuiteCommand command, Predicate<String> expected) {
        BenchSuiteService.Report report = service.validate(command);
        Assertions.assertFalse(report.ok(), "expected validation error");
        Assertions.assertTrue(report.errors().stream().anyMatch(expected),
                String.join("; ", report.errors()));
    }

    @Test
    void happyPathPasses() {
        BenchSuiteService.Report report = service.validate(cmd());
        Assertions.assertTrue(report.errors().isEmpty(), String.join("; ", report.errors()));
        Assertions.assertEquals("AUTO_APPROVE", report.gates());
        Assertions.assertEquals("bench-judge@1.0", report.judgeFlow());
        Assertions.assertEquals(2, report.variants().size());
        Assertions.assertEquals("direct", report.variants().get(0).key());
        Assertions.assertEquals("tdd", report.variants().get(1).key());
        Assertions.assertEquals(1, report.tasks().size());
    }

    @Test
    void gatesDefaultsToAutoApproveAndRejectsUnknown() {
        Assertions.assertEquals("AUTO_APPROVE",
                service.validate(cmd(null, null, "bench-judge@1.0", cmd().variants(), List.of(TASK_ID))).gates());

        expectError(cmd("s", "sometimes", "bench-judge@1.0", cmd().variants(), List.of(TASK_ID)),
                e -> e.contains("gates must be one of"));
    }

    @Test
    void judgeFlowFallsBackToGlobalSetting() {
        Mockito.when(systemSettingStore.getBenchJudgeFlow()).thenReturn("bench-judge@1.0");
        Assertions.assertTrue(service.validate(
                cmd("s", "AUTO_APPROVE", null, cmd().variants(), List.of(TASK_ID))).ok());
    }

    @Test
    void missingJudgeFlowIsRejected() {
        expectError(cmd("s", "AUTO_APPROVE", null, cmd().variants(), List.of(TASK_ID)),
                e -> e.contains("judge flow is required"));
    }

    @Test
    void judgePinWithoutVersionOrLatestIsRejected() {
        expectError(cmd("s", "AUTO_APPROVE", "bench-judge", cmd().variants(), List.of(TASK_ID)),
                e -> e.contains("judge flow pin must be canonical@version"));
        expectError(cmd("s", "AUTO_APPROVE", "bench-judge@latest", cmd().variants(), List.of(TASK_ID)),
                e -> e.contains("judge flow pin must be canonical@version"));
    }

    @Test
    void emptyNameIsRejected() {
        expectError(cmd("  ", "AUTO_APPROVE", "bench-judge@1.0", cmd().variants(), List.of(TASK_ID)),
                e -> e.contains("name is required"));
    }

    @Test
    void fewerThanTwoVariantsIsRejected() {
        expectError(cmd(variants(v("Direct", "bench-impl", "3.1.0", null))),
                e -> e.contains("at least 2 variants are required"));
    }

    @Test
    void moreThanTenVariantsIsRejected() {
        expectError(cmd(variants(
                v("A", "bench-impl", "3.1.0", null),
                new StartBenchSuiteCommand.Variant("B", "bench-tdd", "2.4.0", null),
                v("C", "bench-impl", "3.1.0", null),
                new StartBenchSuiteCommand.Variant("D", "bench-tdd", "2.4.0", null),
                v("E", "bench-impl", "3.1.0", null),
                new StartBenchSuiteCommand.Variant("F", "bench-tdd", "2.4.0", null),
                v("G", "bench-impl", "3.1.0", null),
                new StartBenchSuiteCommand.Variant("H", "bench-tdd", "2.4.0", null),
                v("I", "bench-impl", "3.1.0", null),
                new StartBenchSuiteCommand.Variant("J", "bench-tdd", "2.4.0", null),
                v("K", "bench-impl", "3.1.0", null))),
                e -> e.contains("at most 10 variants are allowed"));
    }

    @Test
    void duplicateFlowPlusModelIsRejected() {
        expectError(cmd(variants(v("Direct", "bench-impl", "3.1.0", "claude-sonnet"),
                new StartBenchSuiteCommand.Variant("Copy", "bench-impl", "3.1.0", "claude-sonnet"))),
                e -> e.contains("duplicate flow+model: bench-impl@3.1.0 · claude-sonnet"));
        expectError(cmd(variants(v("Direct", "bench-impl", "3.1.0", null),
                new StartBenchSuiteCommand.Variant("Copy", "bench-impl", "3.1.0", null))),
                e -> e.contains("duplicate flow+model: bench-impl@3.1.0"));
    }

    @Test
    void sameFlowWithDifferentModelsPasses() {
        BenchSuiteService.Report report = service.validate(cmd(variants(
                v("Sonnet", "bench-impl", "3.1.0", "claude-sonnet"),
                v("Default", "bench-impl", "3.1.0", null))));
        Assertions.assertTrue(report.ok(), String.join("; ", report.errors()));
    }

    @Test
    void variantKeysAreSlugAndDeduped() {
        BenchSuiteService.Report report = service.validate(cmd(variants(
                new StartBenchSuiteCommand.Variant("Qwen 3", "bench-impl", "3.1.0", null),
                new StartBenchSuiteCommand.Variant("qwen-3", "bench-tdd", "2.4.0", null))));
        Assertions.assertTrue(report.ok(), String.join("; ", report.errors()));
        Assertions.assertEquals("qwen-3", report.variants().get(0).key());
        Assertions.assertEquals("qwen-3-2", report.variants().get(1).key());
    }

    @Test
    void variantWithoutLabelIsRejected() {
        expectError(cmd(variants(
                new StartBenchSuiteCommand.Variant(null, "bench-impl", "3.1.0", null),
                v("TDD", "bench-tdd", "2.4.0", null))),
                e -> e.contains("label is required"));
    }

    @Test
    void unpublishedFlowIsRejected() {
        Mockito.when(workflowRepository.findFirstByCanonicalName("bench-impl"))
                .thenReturn(Optional.of(FlowVersion.builder()
                        .id(UUID.randomUUID()).canonicalName("bench-impl").version("3.1.0")
                        .status(FlowStatus.DRAFT).build()));
        expectError(cmd(), e -> e.contains("flow is not published: bench-impl"));
    }

    @Test
    void deprecatedFlowIsRejected() {
        Mockito.when(workflowRepository.findFirstByCanonicalName("bench-impl"))
                .thenReturn(Optional.of(FlowVersion.builder()
                        .id(UUID.randomUUID()).canonicalName("bench-impl").version("3.1.0")
                        .status(FlowStatus.PUBLISHED)
                        .lifecycleStatus(FlowLifecycleStatus.DEPRECATED).build()));
        expectError(cmd(), e -> e.contains("flow is deprecated: bench-impl"));
    }

    @Test
    void pinnedVersionMismatchIsRejected() {
        Mockito.when(workflowRepository.findFirstByCanonicalName("bench-impl"))
                .thenReturn(Optional.of(FlowVersion.builder()
                        .id(UUID.randomUUID()).canonicalName("bench-impl").version("3.2.0")
                        .status(FlowStatus.PUBLISHED)
                        .lifecycleStatus(FlowLifecycleStatus.ACTIVE).build()));
        expectError(cmd(), e -> e.contains("pinned version '3.1.0' is not the current published version '3.2.0'"));
    }

    @Test
    void projectWithoutTasksDirIsRejected() {
        Mockito.when(projectRepository.findById(PROJECT_ID)).thenReturn(Optional.of(Project.builder()
                .id(PROJECT_ID).name("Kopeyka").status(ProjectStatus.ACTIVE).build()));
        expectError(cmd(), e -> e.contains("project has no bench tasks directory set"));
    }

    @Test
    void archivedProjectIsRejected() {
        Mockito.when(projectRepository.findById(PROJECT_ID)).thenReturn(Optional.of(Project.builder()
                .id(PROJECT_ID).name("Kopeyka").status(ProjectStatus.ARCHIVED)
                .benchTasksDir("/tmp/bench-tasks").build()));
        expectError(cmd(), e -> e.contains("project is not active"));
    }

    @Test
    void emptyTasksIsRejected() {
        expectError(cmd("s", "AUTO_APPROVE", "bench-judge@1.0", cmd().variants(), List.of()),
                e -> e.contains("at least 1 task is required"));
    }

    @Test
    void driftedTaskIsReported() {
        Mockito.when(benchTaskService.loadTask(Mockito.eq(PROJECT_ID), Mockito.any(UUID.class)))
                .thenThrow(new ConflictException("bench task drifted since index"));
        BenchSuiteService.Report report = service.validate(cmd());
        Assertions.assertFalse(report.ok());
        Assertions.assertTrue(report.errors().stream().anyMatch(e -> e.contains("is not usable")),
                String.join("; ", report.errors()));
        Assertions.assertTrue(report.tasks().isEmpty());
    }

    @Test
    void duplicateTaskIdsAreDeduplicated() {
        Assertions.assertEquals(1, service.validate(
                cmd("s", "AUTO_APPROVE", "bench-judge@1.0", cmd().variants(), List.of(TASK_ID, TASK_ID)))
                .tasks().size());
    }

    // ── кап суммарного объёма вложений сьюта (#2) ─────────────────────────────

    private static BenchTaskService.TaskDetail taskDetail(UUID taskId, String taskKey, long attachmentBytes) {
        BenchTaskService.TaskDetail detail = taskDetail(taskId, taskKey);
        byte[] bytes = new byte[(int) attachmentBytes];
        String base64 = java.util.Base64.getEncoder().encodeToString(bytes);
        return new BenchTaskService.TaskDetail(detail.taskId(), detail.task(), detail.taskHash(),
                List.of(new BenchTaskService.AttachmentFile("data.bin", base64)), List.of());
    }

    @Test
    void suiteAttachmentOverflowListsOffendingTasks() {
        List<BenchTaskService.TaskDetail> tasks = List.of(
                taskDetail(UUID.randomUUID(), "fix-a", 3 * 1024 * 1024),
                taskDetail(UUID.randomUUID(), "fix-b", 2 * 1024 * 1024));
        String overflow = BenchSuiteService.suiteAttachmentsOverflow(tasks, 4L * 1024 * 1024);
        Assertions.assertNotNull(overflow);
        Assertions.assertTrue(overflow.contains("fix-a"), overflow);
        Assertions.assertTrue(overflow.contains("fix-b"), overflow);
        Assertions.assertTrue(overflow.contains("5.0 MB"), overflow);
        Assertions.assertTrue(overflow.contains("4.0 MB"), overflow);
    }

    @Test
    void suiteAttachmentsWithinLimitPass() {
        List<BenchTaskService.TaskDetail> tasks = List.of(
                taskDetail(UUID.randomUUID(), "fix-a", 1024),
                taskDetail(UUID.randomUUID(), "fix-b", 0));
        Assertions.assertNull(BenchSuiteService.suiteAttachmentsOverflow(tasks, 2048));
        Assertions.assertEquals(64L * 1024 * 1024, BenchSuiteService.MAX_SUITE_ATTACHMENTS_BYTES);
    }

    /** base64-длина честно переводится в декодированные байты (пады не считаются данными). */
    @Test
    void overflowCountsDecodedBytesNotBase64Chars() {
        String twoBytes = java.util.Base64.getEncoder().encodeToString(new byte[]{1, 2});
        BenchTaskService.TaskDetail detail = new BenchTaskService.TaskDetail(
                TASK_ID, taskDetail(TASK_ID, "t").task(), "h",
                List.of(new BenchTaskService.AttachmentFile("a.bin", twoBytes)), List.of());
        // декодировано 2 байта, base64-строка 4 символа: лимит 3 байта проходит, 1 — нет
        Assertions.assertNull(BenchSuiteService.suiteAttachmentsOverflow(List.of(detail), 3));
        Assertions.assertNotNull(BenchSuiteService.suiteAttachmentsOverflow(List.of(detail), 1));
    }

    @Test
    void startThrowsValidationExceptionCarryingFullErrorList() {
        StartBenchSuiteCommand twoBadVariants = cmd(variants(
                v("Direct", "bench-impl", "9.9.9", null),
                new StartBenchSuiteCommand.Variant(null, "bench-tdd", "2.4.0", null)));
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service.start(twoBadVariants, "test"));
        Assertions.assertNotNull(ex.getErrors(), "FE рендерит детали через details.errors");
        Assertions.assertTrue(ex.getErrors().size() >= 2, String.join("; ", ex.getErrors()));
        Assertions.assertEquals(String.join("; ", ex.getErrors()), ex.getMessage());
    }

    // ── продакшн-конвенция каталога: canonical_name = flowId@version ──────────

    @Test
    void resolvesExactProductionCanonicalNamesWithEmbeddedVersion() {
        unstubFlow("bench-impl");
        unstubFlow("bench-tdd");
        unstubFlow("bench-judge");
        stubPublishedFlow("bench-impl@3.1.0", "3.1.0");
        stubPublishedFlow("bench-tdd@2.4.0", "2.4.0");
        stubPublishedFlow("bench-judge@1.0", "1.0");
        BenchSuiteService.Report report = service.validate(cmd("s", "AUTO_APPROVE", "bench-judge@1.0",
                variants(
                        new StartBenchSuiteCommand.Variant("Direct", "bench-impl@3.1.0", "3.1.0", null),
                        new StartBenchSuiteCommand.Variant("TDD", "bench-tdd@2.4.0", "2.4.0", "claude-sonnet")),
                List.of(TASK_ID)));
        Assertions.assertTrue(report.errors().isEmpty(), String.join("; ", report.errors()));
        Assertions.assertEquals("bench-impl@3.1.0", report.variants().get(0).flowCanonicalName());
        Assertions.assertEquals("bench-tdd@2.4.0", report.variants().get(1).flowCanonicalName());
        Assertions.assertEquals("bench-judge@1.0", report.judgeCanonical());
        Assertions.assertEquals("1.0", report.judgeVersion());
        Assertions.assertEquals("bench-judge@1.0", report.judgeFlow());
    }

    /** Контракт варианта: ТОЧНОЕ canonical_name каталога; имя без версии — 400 с подсказкой. */
    @Test
    void variantCanonicalWithoutVersionIsRejectedWithHint() {
        unstubFlow("bench-impl");
        stubPublishedFlow("bench-impl@3.1.0", "3.1.0");
        expectError(cmd(variants(v("Direct", "bench-impl", "3.1.0", null),
                new StartBenchSuiteCommand.Variant("TDD", "bench-tdd", "2.4.0", "claude-sonnet"))),
                e -> e.contains("variant 'Direct': flow not found: bench-impl")
                        && e.contains("must be the exact catalog name with version"));
    }

    @Test
    void plainJudgePinResolvesViaCanonicalWithVersionFallback() {
        unstubFlow("bench-judge");
        stubPublishedFlow("bench-judge@1.0", "1.0");
        BenchSuiteService.Report report = service.validate(cmd());
        Assertions.assertTrue(report.errors().isEmpty(), String.join("; ", report.errors()));
        Assertions.assertEquals("bench-judge@1.0", report.judgeCanonical());
        Assertions.assertEquals("bench-judge@1.0", report.judgeFlow());
    }

    @Test
    void duplicatePinUsesCatalogCanonicalWithoutVersionDoubling() {
        unstubFlow("bench-impl");
        stubPublishedFlow("bench-impl@3.1.0", "3.1.0");
        expectError(cmd(variants(
                new StartBenchSuiteCommand.Variant("Direct", "bench-impl@3.1.0", "3.1.0", null),
                new StartBenchSuiteCommand.Variant("Copy", "bench-impl@3.1.0", "3.1.0", null))),
                e -> e.equals("duplicate flow+model: bench-impl@3.1.0"));
    }

    @Test
    void nullCommandIsRejected() {
        Assertions.assertThrows(ValidationException.class, () -> service.validate(null));
    }

    // ── длины пользовательских строк (#8) и итогового ключа (#25) ─────────────

    @Test
    void overlongVariantLabelIsRejected() {
        // кириллица: slug пуст и кап ключа не срабатывает — проверяем именно кап самой подписи
        expectError(cmd(variants(v("Я".repeat(65), "bench-impl", "3.1.0", null),
                v("TDD", "bench-tdd", "2.4.0", null))),
                e -> e.contains("label must be at most 64 characters"));
    }

    @Test
    void overlongVariantModelIsRejected() {
        expectError(cmd(variants(v("Direct", "bench-impl", "3.1.0", "m".repeat(65)),
                v("TDD", "bench-tdd", "2.4.0", null))),
                e -> e.contains("model must be at most 64 characters"));
    }

    @Test
    void duplicateSlugPushingFinalKeyOverLimitIsRejected() {
        String base63 = "a".repeat(63);
        expectError(cmd(variants(
                v(base63, "bench-impl", "3.1.0", null),
                v(base63, "bench-tdd", "2.4.0", null))),
                e -> e.contains("deduplicated key must be at most 64 characters"));
    }

    @Test
    void duplicateSlugAtExactKeyLimitStillPasses() {
        String base62 = "b".repeat(62);
        BenchSuiteService.Report report = service.validate(cmd(variants(
                v(base62, "bench-impl", "3.1.0", null),
                v(base62, "bench-tdd", "2.4.0", null))));
        Assertions.assertTrue(report.ok(), String.join("; ", report.errors()));
        Assertions.assertEquals(base62 + "-2", report.variants().get(1).key());
        Assertions.assertEquals(64, report.variants().get(1).key().length());
    }

    // ── human_input при gates=AUTO_APPROVE: вид ноды как в рантайме (#24) ─────

    @Test
    void autoApproveRejectsHumanInputNodeInCanonicalTypeForm() {
        stubFlowYaml("bench-impl", humanInputFlowYaml("human_input", null));
        expectError(cmd(), e -> e.contains("flow contains human_input node"));
    }

    @Test
    void autoApproveRejectsHumanInputNodeInGateKindForm() {
        stubFlowYaml("bench-impl", humanInputFlowYaml("gate", "human_input"));
        expectError(cmd(), e -> e.contains("flow contains human_input node"));
    }

    @Test
    void autoApproveRejectsHumanInputNodeInNodeKindForm() {
        stubFlowYaml("bench-impl", humanInputNodeKindFlowYaml());
        expectError(cmd(), e -> e.contains("flow contains human_input node"));
    }

    @Test
    void manualGatesAllowHumanInputNode() {
        stubFlowYaml("bench-impl", humanInputFlowYaml("human_input", null));
        BenchSuiteService.Report report = service.validate(
                cmd("s", "MANUAL", "bench-judge@1.0", cmd().variants(), List.of(TASK_ID)));
        Assertions.assertTrue(report.ok(), String.join("; ", report.errors()));
    }

    private void stubFlowYaml(String canonical, String yaml) {
        Mockito.when(workflowRepository.findFirstByCanonicalName(canonical)).thenReturn(Optional.of(
                FlowVersion.builder()
                        .id(UUID.randomUUID())
                        .canonicalName(canonical)
                        .version("3.1.0")
                        .status(FlowStatus.PUBLISHED)
                        .lifecycleStatus(FlowLifecycleStatus.ACTIVE)
                        .flowYaml(yaml)
                        .build()));
    }

    /** Канонические формы human_input: type: human_input или type: gate + gate_kind: human_input. */
    private static String humanInputFlowYaml(String type, String gateKind) {
        String gateLine = gateKind == null ? "" : "    gate_kind: " + gateKind + "\n";
        return """
                id: hi-flow
                version: "3.1.0"
                canonical_name: bench-impl@3.1.0
                title: Human input flow
                start_node_id: collect
                failure_node_id: finish
                nodes:
                  - id: collect
                    title: Collect
                    type: %s
                %s    instruction: Уточни параметры
                    execution_context:
                      - { type: artifact_ref, path: params.json, scope: run, required: true, modifiable: true, node_id: collect, transfer_mode: by_ref }
                    produced_artifacts:
                      - { path: params.json, scope: run, required: true }
                    on_submit: { transition: finish }
                    on_rework: { transition: finish }
                  - id: finish
                    title: Done
                    type: terminal
                    execution_context: []
                """.formatted(type, gateLine);
    }

    /** Форма FE-маппера: node_kind: human_input (type резолвится нормализацией парсера). */
    private static String humanInputNodeKindFlowYaml() {
        return humanInputFlowYaml("gate", null)
                .replace("    type: gate\n", "    type: gate\n    node_kind: human_input\n");
    }

    private void unstubFlow(String canonical) {
        Mockito.when(workflowRepository.findFirstByCanonicalName(canonical)).thenReturn(Optional.empty());
    }
}
