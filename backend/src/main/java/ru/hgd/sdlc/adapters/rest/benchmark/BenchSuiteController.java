package ru.hgd.sdlc.adapters.rest.benchmark;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.adapters.rest.ApiError;
import ru.hgd.sdlc.adapters.rest.idempotency.Idempotent;
import ru.hgd.sdlc.application.benchmark.BenchTaskService;
import ru.hgd.sdlc.application.benchmark.IndexReport;
import ru.hgd.sdlc.application.benchmark.port.in.command.StartBenchSuiteCommand;
import ru.hgd.sdlc.application.benchmark.port.result.BenchProjectView;
import ru.hgd.sdlc.application.benchmark.port.result.BenchTaskView;
import ru.hgd.sdlc.application.benchmark.port.result.JudgeOutRecord;
import ru.hgd.sdlc.application.benchmark.port.result.SuiteDetailsView;
import ru.hgd.sdlc.application.benchmark.port.result.SuiteExportResult;
import ru.hgd.sdlc.application.benchmark.port.result.SuiteSummaryView;
import ru.hgd.sdlc.application.benchmark.suite.BenchSuiteConfig;
import ru.hgd.sdlc.application.benchmark.suite.BenchSuiteService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/benchmark")
@PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")
public class BenchSuiteController {

    private final BenchSuiteService suiteService;
    private final BenchTaskService taskService;

    public BenchSuiteController(BenchSuiteService suiteService, BenchTaskService taskService) {
        this.suiteService = suiteService;
        this.taskService = taskService;
    }

    // ── сюиты ─────────────────────────────────────────────────────────────────

    @PostMapping("/suites")
    @Idempotent(scope = "bench.suites.create")
    @ResponseStatus(HttpStatus.CREATED)
    public SuiteDetailsDto createSuite(
            @RequestBody StartBenchSuiteCommand command,
            @AuthenticationPrincipal User user
    ) {
        UUID suiteId = suiteService.start(command, user.getUsername());
        return toDetails(suiteService.getSuite(suiteId));
    }

    @GetMapping("/suites")
    public List<SuiteRowDto> listSuites(
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "projectId", required = false) UUID projectId
    ) {
        return suiteService.listSuites(projectId, status).stream()
                .map(SuiteRowDto::from)
                .toList();
    }

    @GetMapping("/suites/{id}")
    public SuiteDetailsDto getSuite(@PathVariable UUID id) {
        return toDetails(suiteService.getSuite(id));
    }

    @PostMapping("/suites/{id}/cancel")
    @Idempotent(scope = "bench.suites.cancel")
    public SuiteDetailsDto cancelSuite(@PathVariable UUID id, @AuthenticationPrincipal User user) {
        suiteService.cancel(id, user.getUsername());
        return toDetails(suiteService.getSuite(id));
    }

    @PostMapping("/suites/{id}/cells/{cellId}/rerun")
    @Idempotent(scope = "bench.cells.rerun")
    public CellDto rerunCell(@PathVariable UUID id, @PathVariable UUID cellId, @AuthenticationPrincipal User user) {
        suiteService.rerunCell(id, cellId, user.getUsername());
        return cellOf(id, cellId);
    }

    @PostMapping("/suites/{id}/cells/{cellId}/judge/rerun")
    @Idempotent(scope = "bench.cells.judge-rerun")
    public CellDto rerunCellJudge(@PathVariable UUID id, @PathVariable UUID cellId, @AuthenticationPrincipal User user) {
        suiteService.rerunJudge(id, cellId, user.getUsername());
        return cellOf(id, cellId);
    }

    @PostMapping("/suites/{id}/cells/{cellId}/override")
    @Idempotent(scope = "bench.cells.override")
    public CellDto overrideScore(
            @PathVariable UUID id,
            @PathVariable UUID cellId,
            @RequestBody OverrideRequest request,
            @AuthenticationPrincipal User user
    ) {
        suiteService.overrideScore(id, cellId,
                request.metricKey(), request.score(), request.comment(), user.getUsername());
        return cellOf(id, cellId);
    }

    @GetMapping("/suites/{id}/export")
    public ResponseEntity<byte[]> exportSuite(@PathVariable UUID id, @RequestParam(name = "format") String format) {
        SuiteExportResult result = suiteService.export(id, format);
        String safeFilename = result.filename() == null ? "export" : result.filename().replace("\"", "_");
        return ResponseEntity.ok()
                .header("Content-Disposition", "attachment; filename=\"" + safeFilename + "\"")
                .contentType(MediaType.parseMediaType(result.contentType()))
                .body(result.content());
    }

    // ── каталог задач ─────────────────────────────────────────────────────────

    @GetMapping("/projects")
    public List<BenchProjectView> listProjects() {
        return taskService.listProjectsWithTasks();
    }

    @GetMapping("/projects/{id}/tasks")
    public List<BenchTaskView> listProjectTasks(@PathVariable UUID id) {
        return taskService.listTasks(id);
    }

    /** Текущий каталог задач проекта — только для ролей бенчмарка (путь ФС сервера). */
    @GetMapping("/projects/{id}/tasks-dir")
    public TasksDirRequest getProjectTasksDir(@PathVariable UUID id) {
        return new TasksDirRequest(taskService.getProjectTasksDir(id));
    }

    /** Эталон задачи (reference/, judge-only) — живое чтение из каталога; доступ как у tasks-dir. */
    @GetMapping("/projects/{id}/tasks/{taskId}/reference")
    public TaskReferenceDto getTaskReference(@PathVariable UUID id, @PathVariable UUID taskId) {
        return new TaskReferenceDto(taskService.getReferenceFiles(id, taskId).stream()
                .map(file -> new ReferenceFileDto(file.name(), file.content()))
                .toList());
    }

    /**
     * Пустое значение сбрасывает каталог (валидация каталога и переиндексация — в сервисе).
     * Без {@code include_report} — прежний 204 (совместимость существующих клиентов);
     * с {@code ?include_report=true} — 200 с {@code benchTasksDir} + {@code index_report}
     * (O03): статус, счётчики и safe-причины пропущенных задач.
     */
    @PutMapping("/projects/{id}/tasks-dir")
    public ResponseEntity<?> setProjectTasksDir(
            @PathVariable UUID id,
            @RequestParam(name = "include_report", defaultValue = "false") boolean includeReport,
            @RequestBody TasksDirRequest request,
            @AuthenticationPrincipal User user
    ) {
        IndexReport report = taskService.setProjectTasksDir(id, request.benchTasksDir(), user.getUsername());
        if (!includeReport) {
            return ResponseEntity.noContent().build();
        }
        return ResponseEntity.ok(new TasksDirReportResponse(request.benchTasksDir(), report));
    }

    // ── маппинг ───────────────────────────────────────────────────────────────

    /** Деталь строится из агрегатов одного сьюта — реестр (listSuites) не сканируем. */
    private SuiteDetailsDto toDetails(SuiteDetailsView view) {
        SuiteSummaryView s = view.summary();
        return new SuiteDetailsDto(
                s.id(), s.name(), lower(s.status()),
                new ShapeDto(s.variantsCount(), s.tasksCount()),
                s.doneCount(), s.okCount(), s.totalCells(),
                s.byCand(), s.avgByCand(), s.nReady(),
                s.verdict() == null ? null : VerdictDto.from(s.verdict()),
                s.projectName(), lower(s.gates()), s.judgeFlow(), s.author(), s.createdAt(),
                view.variants().stream().map(VariantDto::from).toList(),
                view.tasks(),
                view.cells().stream().map(CellDto::from).toList());
    }

    private CellDto cellOf(UUID suiteId, UUID cellId) {
        return suiteService.getSuite(suiteId).cells().stream()
                .filter(cell -> cell.id().equals(cellId))
                .findFirst()
                .map(CellDto::from)
                .orElseThrow(() -> new NotFoundException("Benchmark cell not found: " + cellId));
    }

    static String lower(String value) {
        return value == null ? null : value.toLowerCase(Locale.ROOT);
    }

    // -- DTO (camelCase на проводе; статусы/enum — lowercase, как во всём REST платформы)

    record OverrideRequest(String metricKey, Double score, String comment) {}

    record TasksDirRequest(String benchTasksDir) {}

    /** Ответ PUT tasks-dir с opt-in отчётом (O03); index_report=null при сбросе каталога. */
    record TasksDirReportResponse(String benchTasksDir, IndexReport indexReport) {}

    record ReferenceFileDto(String name, String content) {}

    record TaskReferenceDto(List<ReferenceFileDto> files) {}

    record SuiteRowDto(
            UUID id,
            String name,
            String status,
            ShapeDto shape,
            int doneCount,
            int okCount,
            int total,
            List<Double> byCand,
            List<Double> avgByCand,
            List<Integer> nReady,
            VerdictDto verdict,
            String project,
            String gates,
            String judgeFlow,
            String author,
            Instant createdAt
    ) {
        static SuiteRowDto from(SuiteSummaryView view) {
            return new SuiteRowDto(
                    view.id(),
                    view.name(),
                    lower(view.status()),
                    new ShapeDto(view.variantsCount(), view.tasksCount()),
                    view.doneCount(),
                    view.okCount(),
                    view.totalCells(),
                    view.byCand(),
                    view.avgByCand(),
                    view.nReady(),
                    view.verdict() == null ? null : VerdictDto.from(view.verdict()),
                    view.projectName(),
                    lower(view.gates()),
                    view.judgeFlow(),
                    view.author(),
                    view.createdAt());
        }
    }

    record ShapeDto(int variants, int tasks) {}

    /** margin/delta — форматированные строки с одним знаком («−1.6», «0.0»), wins — «W/M». */
    record VerdictDto(
            String kind,
            Integer glyphOrdinal,
            String margin,
            String wins,
            Integer ties,
            String delta
    ) {
        static VerdictDto from(SuiteSummaryView.VerdictView verdict) {
            return new VerdictDto(
                    verdict.kind(),
                    verdict.glyphOrdinal(),
                    formatScore(verdict.margin()),
                    verdict.wins(),
                    verdict.ties(),
                    formatScore(verdict.delta()));
        }

        private static String formatScore(Double value) {
            if (value == null) {
                return null;
            }
            double rounded = Math.round(value * 10.0) / 10.0;
            if (rounded == 0.0) {
                return "0.0";
            }
            return (rounded < 0 ? "−" : "") + String.format(Locale.ROOT, "%.1f", Math.abs(rounded));
        }
    }

    record SuiteDetailsDto(
            UUID id,
            String name,
            String status,
            ShapeDto shape,
            int doneCount,
            int okCount,
            int total,
            List<Double> byCand,
            List<Double> avgByCand,
            List<Integer> nReady,
            VerdictDto verdict,
            String project,
            String gates,
            String judgeFlow,
            String author,
            Instant createdAt,
            List<VariantDto> variants,
            List<SuiteDetailsView.SuiteTaskView> tasks,
            List<CellDto> cells
    ) {}

    record VariantDto(int ordinal, String key, String label, String flow, String version, String model) {
        static VariantDto from(BenchSuiteConfig.Variant variant) {
            return new VariantDto(
                    variant.ordinal(),
                    variant.key(),
                    variant.label(),
                    variant.flowCanonicalName(),
                    variant.flowVersion(),
                    variant.model());
        }
    }

    record CellDto(
            UUID id,
            UUID taskId,
            String variantKey,
            int attempt,
            String status,
            String errorCode,
            String note,
            UUID runId,
            List<JudgeOutRecord> judgeOut,
            boolean needsHuman,
            Double agg,
            int nUnknown,
            MetricsDto metrics,
            JudgeDto judge
    ) {
        static CellDto from(SuiteDetailsView.CellView cell) {
            return new CellDto(
                    cell.id(),
                    cell.taskId(),
                    cell.variantKey(),
                    cell.attempt(),
                    lower(cell.status()),
                    cell.errorCode(),
                    cell.note(),
                    cell.runId(),
                    cell.judgeOut(),
                    cell.needsHuman(),
                    cell.agg(),
                    cell.nUnknown(),
                    cell.metrics() == null ? null : new MetricsDto(
                            cell.metrics().tokIn(), cell.metrics().tokOut(),
                            cell.metrics().tokCached(), cell.metrics().durationMs()),
                    cell.judge() == null ? null : new JudgeDto(
                            cell.judge().flow(), cell.judge().runId(), cell.judge().cacheHit(),
                            cell.judge().failed(), cell.judge().tokens()));
        }
    }

    record MetricsDto(Long tokIn, Long tokOut, Long tokCached, Long durationMs) {}

    record JudgeDto(String flow, UUID runId, boolean cacheHit, boolean failed, Long tokens) {}

    @ExceptionHandler(ValidationException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiError handleValidation(ValidationException ex) {
        return ex.getErrors() == null
                ? ApiError.of("validation_error", ex.getMessage())
                : ApiError.of("validation_error", ex.getMessage(), Map.of("errors", ex.getErrors()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiError handleUnreadable(HttpMessageNotReadableException ex) {
        return ApiError.of("validation_error", "Request body is required or malformed");
    }

    @ExceptionHandler(NotFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public ApiError handleNotFound(NotFoundException ex) {
        return ApiError.of("not_found", ex.getMessage());
    }

    @ExceptionHandler(ConflictException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public ApiError handleConflict(ConflictException ex) {
        return ApiError.of("conflict", ex.getMessage());
    }
}
