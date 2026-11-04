package ru.hgd.sdlc.application.benchmark.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.benchmark.BenchTaskService;
import ru.hgd.sdlc.application.benchmark.eval.BenchWorkspaceFactsCollector.WorkspaceFacts;
import ru.hgd.sdlc.application.benchmark.port.out.BenchJudgeCacheRepository;
import ru.hgd.sdlc.application.benchmark.port.out.BenchSuiteRepository;
import ru.hgd.sdlc.application.benchmark.port.result.JudgeOutRecord;
import ru.hgd.sdlc.application.benchmark.suite.BenchRunLauncher;
import ru.hgd.sdlc.application.benchmark.suite.BenchSuiteConfig;
import ru.hgd.sdlc.application.benchmark.suite.BenchWorkBranches;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.command.UserFilePayload;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCancelUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionStartUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.support.ActiveArtifactVersionResolver;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.ArtifactPathResolver;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.benchmark.BenchCellEntity;
import ru.hgd.sdlc.domain.benchmark.BenchCellStatus;
import ru.hgd.sdlc.domain.benchmark.BenchJudgeCacheEntity;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteEntity;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Судья EVALUATING-клетки: кэш (попадание — ран не создаётся) → judge-ран (обычный запуск
 * launchSource=BENCHMARK, user=null, ветка bench-judge/…, вход — userFiles-пак: снимок задачи
 * + дифф кандидата с UTF-8-обрезкой + проекция фактов) → вердикт judge-out.json → DONE.
 * Ретраи ≤2 (бюджет per-JVM; провал судьи персистится judge_failed=true — итога у клетки нет).
 */
@Service
public class BenchJudgeService {
    @org.springframework.beans.factory.annotation.Autowired
    private ActiveArtifactVersionResolver activeArtifactVersions;

    public static final String ERROR_CONFIG_MISSING = "config_missing";
    public static final String ERROR_RUN_MISSING = "run_missing";

    public static final int MAX_RETRIES = 2;
    public static final int MAX_ATTEMPTS = 1 + MAX_RETRIES;

    public static final String REASON_VERDICT_MISSING = "verdict_missing";
    public static final String REASON_VERDICT_CHECKSUM_MISMATCH = "verdict_checksum_mismatch";
    public static final String REASON_PLANNING_FAILED = "judge_planning_failed";
    public static final String REASON_FACTS_COLLECTION_FAILED = "facts_collection_failed";

    // лимит userFiles рана (10): судейский пак = snapshot + вложения + diff-candidate + facts
    private static final int MAX_JUDGE_ATTACHMENT_FILES = 10 - 3;
    // маркер фазы после провала сбора фактов: без него resetBudgetIfFreshPhase сносит бюджет
    // ретраев (packHash==null) и провал сбора ретраится бесконечно
    private static final String FACTS_ERROR_PACK_HASH = "facts-error";

    // зависший судейский ран отменяется, клетка идёт по пути провала/ретрая
    private static final Duration EVAL_TIMEOUT = Duration.ofHours(2);

    private static final Logger log = LoggerFactory.getLogger(BenchJudgeService.class);

    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory())
            .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);

    private static final String AI_SESSION_MODE_ISOLATED = "isolated_attempt_sessions";
    private static final String PUBLISH_MODE_LOCAL = "local";
    private static final String GATE_MODE_SKIP_ALL = "skip_all_gates";
    // лимит userFiles рана — в DECODED-байтах, не chars: мультибайт-дифф шире в UTF-8 до 2-4x
    private static final int MAX_DIFF_FILE_BYTES = 5 * 1024 * 1024;
    private static final String TRUNCATION_MARKER = "\n[truncated: file limit exceeded]\n";
    private static final byte[] TRUNCATION_MARKER_BYTES = TRUNCATION_MARKER.getBytes(StandardCharsets.UTF_8);
    private static final int MAX_VERDICT_READ_BYTES = 1024 * 1024;

    private final BenchSuiteRepository suiteRepository;
    private final ExecutionRunRepository runRepository;
    private final BenchJudgeCacheRepository cacheRepository;
    private final ExecutionStartUseCase executionStartUseCase;
    private final ExecutionCancelUseCase executionCancelUseCase;
    private final BenchRunLauncher runLauncher;
    private final ProjectRepositoryRefRepository projectRepositoryRefRepository;
    private final ExecutionArtifactVersionRepository artifactVersionRepository;
    private final ArtifactPathResolver artifactPathResolver;
    private final WorkspaceFs workspaceFs;
    private final WorkspacePort workspacePort;
    private final BenchWorkspaceFactsCollector factsCollector;
    private final ClockPort clockPort;
    private final TransactionTemplate transactionTemplate;

    private final Map<UUID, Integer> judgeAttempts = new ConcurrentHashMap<>();

    public BenchJudgeService(
            BenchSuiteRepository suiteRepository,
            ExecutionRunRepository runRepository,
            BenchJudgeCacheRepository cacheRepository,
            ExecutionStartUseCase executionStartUseCase,
            ExecutionCancelUseCase executionCancelUseCase,
            BenchRunLauncher runLauncher,
            ProjectRepositoryRefRepository projectRepositoryRefRepository,
            ExecutionArtifactVersionRepository artifactVersionRepository,
            ArtifactPathResolver artifactPathResolver,
            WorkspaceFs workspaceFs,
            WorkspacePort workspacePort,
            BenchWorkspaceFactsCollector factsCollector,
            ClockPort clockPort,
            TransactionTemplate transactionTemplate
    ) {
        this.suiteRepository = suiteRepository;
        this.runRepository = runRepository;
        this.cacheRepository = cacheRepository;
        this.executionStartUseCase = executionStartUseCase;
        this.executionCancelUseCase = executionCancelUseCase;
        this.runLauncher = runLauncher;
        this.projectRepositoryRefRepository = projectRepositoryRefRepository;
        this.artifactVersionRepository = artifactVersionRepository;
        this.artifactPathResolver = artifactPathResolver;
        this.workspaceFs = workspaceFs;
        this.workspacePort = workspacePort;
        this.factsCollector = factsCollector;
        this.clockPort = clockPort;
        this.transactionTemplate = transactionTemplate;
    }

    // ── конвейер клетки ───────────────────────────────────────────────────────

    /** Сброс бюджета ретраев (ручной перезапуск судьи). */
    public void resetAttempts(UUID cellId) {
        judgeAttempts.remove(cellId);
    }

    /** @return true — клетка перешла в терминал/менялась. */
    public boolean evaluate(BenchCellEntity snapshot) {
        BenchCellEntity cell = suiteRepository.findCellById(snapshot.getId()).orElse(null);
        if (cell == null || cell.getStatus() != BenchCellStatus.EVALUATING) {
            return false;
        }
        BenchSuiteEntity suite = suiteRepository.findSuiteById(cell.getSuiteId()).orElse(null);
        BenchSuiteConfig config = suite == null ? null : BenchSuiteConfig.readMetaQuietly(suite.getConfigJson());
        BenchSuiteConfig.TaskSnapshot task = config == null ? null : config.taskOf(cell.getTaskId());
        if (task == null) {
            log.warn("bench_cell_config_missing cell_id={}", cell.getId());
            failCell(cell.getId(), ERROR_CONFIG_MISSING);
            return true;
        }
        if (cell.getJudgeRunId() == null) {
            resetBudgetIfFreshPhase(cell);
            return launchOrCache(cell, suite, config, task);
        }
        return collect(cell, suite, task);
    }

    // свежая судейская фаза (judge_pack_hash сброшен перезапуском/первой оценкой) — бюджет заново
    private void resetBudgetIfFreshPhase(BenchCellEntity cell) {
        if (cell.getJudgePackHash() == null) {
            judgeAttempts.remove(cell.getId());
        }
    }

    private boolean launchOrCache(
            BenchCellEntity cell,
            BenchSuiteEntity suite,
            BenchSuiteConfig config,
            BenchSuiteConfig.TaskSnapshot task
    ) {
        RunEntity run = runRepository.findById(cell.getRunId()).orElse(null);
        if (run == null) {
            failCell(cell.getId(), ERROR_RUN_MISSING);
            return true;
        }
        // eager-факты ДО tx: git-сбор не держит соединение
        WorkspaceFacts facts;
        try {
            facts = factsCollector.collect(run);
        } catch (RuntimeException ex) {
            // ошибка сбора ≠ пустой дифф: вслепую не судим и в кэш под пустым диффом не пишем —
            // attempt-fail с ретраем, после бюджета judge_failed
            log.error("bench_facts_collection_failed run_id={}", run.getId(), ex);
            updateCell(cell.getId(),
                    fresh -> fresh.getStatus() == BenchCellStatus.EVALUATING,
                    fresh -> fresh.setJudgePackHash(FACTS_ERROR_PACK_HASH));
            return handleJudgeFailure(cell.getId(), REASON_FACTS_COLLECTION_FAILED);
        }
        String judgeFlowPin = suite.getJudgeFlow() == null ? "" : suite.getJudgeFlow();
        String model = config.judge() == null ? null : config.judge().model();
        String cacheKey = cacheKey(
                task.taskHash(),
                facts.diffChecksum(),
                facts.projectionJson(),
                judgePinWithModel(judgeFlowPin, model));
        Optional<List<JudgeOutRecord>> cached = lookup(cacheKey, judgeFlowPin);
        // кэш-вердикт обязан выполнять контракт задачи: несовпадение ключей = промах, ран заново
        if (cached.isPresent() && contractSatisfied(cached.get(), task)) {
            return updateCell(cell.getId(),
                    fresh -> fresh.getStatus() == BenchCellStatus.EVALUATING && fresh.getJudgeRunId() == null,
                    fresh -> {
                        fresh.setJudgePackHash(cacheKey);
                        fresh.setJudgeOut(BenchJudgeOut.toJson(cached.get()));
                        fresh.setJudgeCacheHit(true);
                        fresh.setJudgeFailed(false);
                        fresh.setStatus(BenchCellStatus.DONE);
                    });
        }
        int attemptNo = judgeAttempts.getOrDefault(cell.getId(), 0) + 1;
        String key = cacheKey;
        updateCell(cell.getId(),
                fresh -> fresh.getStatus() == BenchCellStatus.EVALUATING,
                fresh -> fresh.setJudgePackHash(key));
        RunEntity judgeRun = launch(cell, suite, config, task, facts, attemptNo);
        if (judgeRun == null) {
            return handleJudgeFailure(cell.getId(), REASON_PLANNING_FAILED);
        }
        return true;
    }

    private boolean collect(BenchCellEntity cell, BenchSuiteEntity suite, BenchSuiteConfig.TaskSnapshot task) {
        RunEntity judgeRun = runRepository.findById(cell.getJudgeRunId()).orElse(null);
        if (judgeRun == null) {
            return handleJudgeFailure(cell.getId(), "judge_run_missing");
        }
        if (!judgeRun.getStatus().isTerminal()) {
            Instant createdAt = judgeRun.getCreatedAt();
            if (createdAt != null && clockPort.now().isAfter(createdAt.plus(EVAL_TIMEOUT))) {
                log.warn("bench_judge_eval_timeout cell_id={} judge_run_id={}", cell.getId(), judgeRun.getId());
                cancelQuietly(judgeRun.getId());
                return handleJudgeFailure(cell.getId(), "judge_timeout");
            }
            return false;
        }
        JudgeOutcome outcome = collectTerminal(judgeRun);
        if (outcome == null) {
            return false;
        }
        if (!outcome.failed()) {
            if (task.metrics() != null) {
                try {
                    BenchJudgeOut.enforceContract(outcome.verdict(), task.metrics());
                } catch (ValidationException ex) {
                    // контракт нарушен = провал попытки судьи → ретрай как у verdict_invalid
                    return handleJudgeFailure(cell.getId(), "verdict_invalid: " + ex.getMessage());
                }
            }
            boolean applied = updateCell(cell.getId(),
                    fresh -> fresh.getStatus() == BenchCellStatus.EVALUATING,
                    fresh -> {
                        fresh.setJudgeOut(BenchJudgeOut.toJson(outcome.verdict()));
                        fresh.setJudgeFailed(false);
                        fresh.setJudgeCacheHit(false);
                        fresh.setStatus(BenchCellStatus.DONE);
                    });
            if (applied) {
                try {
                    save(cell.getJudgePackHash(), suite.getJudgeFlow(), outcome.verdict());
                } catch (RuntimeException ex) {
                    // Кэш — оптимизация: same key ⇒ same verdict, проигранная гонка записи
                    // не должна валить тик и терять сброс бюджета ретраев.
                    log.warn("bench_judge_cache_save_failed cell_id={} reason={}", cell.getId(), ex.getMessage());
                } finally {
                    judgeAttempts.remove(cell.getId());
                }
            }
            return applied;
        }
        log.warn("bench_judge_failed cell_id={} reason={}", cell.getId(), outcome.failureReason());
        return handleJudgeFailure(cell.getId(), outcome.failureReason());
    }

    // ретраи ≤2: бюджет считается по провалам, judge_failed персистится только после исчерпания
    private boolean handleJudgeFailure(UUID cellId, String reason) {
        int used = judgeAttempts.merge(cellId, 1, Integer::sum);
        if (retryAllowed(used)) {
            updateCell(cellId,
                    fresh -> fresh.getStatus() == BenchCellStatus.EVALUATING,
                    fresh -> fresh.setJudgeRunId(null));
            return true;
        }
        log.warn("bench_judge_gave_up cell_id={} reason={}", cellId, reason);
        boolean terminal = updateCell(cellId,
                fresh -> fresh.getStatus() == BenchCellStatus.EVALUATING,
                fresh -> {
                    fresh.setJudgeFailed(true);
                    fresh.setStatus(BenchCellStatus.DONE);
                });
        // wf_68069663 #2/#5 (мемори-лик): бюджет исчерпан = терминал, DONE-клетку evaluate()
        // игнорирует — счётчик в карте singleton-бина мёртв и обязан уйти вместе с попытками.
        // remove после updateCell: при OptimisticLockingFailure бюджет не «воскресает»
        judgeAttempts.remove(cellId);
        return terminal;
    }

    private void failCell(UUID cellId, String errorCode) {
        // терминал FAILED мимо бюджета ретраев: зависшая mid-budget запись (провалы до
        // config_missing/run_missing) тоже мёртва — wf_68069663 #2/#5, иначе вечно в карте
        judgeAttempts.remove(cellId);
        updateCellQuietly(cellId,
                fresh -> fresh.getStatus() == BenchCellStatus.EVALUATING,
                fresh -> {
                    fresh.setStatus(BenchCellStatus.FAILED);
                    fresh.setErrorCode(errorCode);
                });
    }

    private void cancelQuietly(UUID runId) {
        try {
            executionCancelUseCase.cancelRun(runId, null);
        } catch (RuntimeException ex) {
            log.warn("bench_judge_run_cancel_failed run_id={} error={}", runId, ex.getMessage());
        }
    }

    /** Судейские ретраи ≤2: attemptNo — номер последней законченной попытки. */
    private static boolean retryAllowed(int attemptNo) {
        return attemptNo < MAX_ATTEMPTS;
    }

    // ── запуск judge-рана ─────────────────────────────────────────────────────

    /** Запуск judge-рана (кэш уже проверен вызывающим). null = планирование не удалось. */
    private RunEntity launch(
            BenchCellEntity cell,
            BenchSuiteEntity suite,
            BenchSuiteConfig config,
            BenchSuiteConfig.TaskSnapshot task,
            WorkspaceFacts facts,
            int judgeAttempt
    ) {
        RunEntity judgeRun;
        try {
            judgeRun = executionStartUseCase.createRun(
                    judgeRunCommand(cell, suite, config, task, facts, judgeAttempt), null);
        } catch (RuntimeException ex) {
            log.warn("bench_judge_planning_failed cell_id={} error={}", cell.getId(), ex.getMessage());
            return null;
        }
        Integer linked = transactionTemplate.execute(
                status -> suiteRepository.casLinkCellJudgeRun(cell.getId(), judgeRun.getId()));
        if (linked == null || linked == 0) {
            // клетка отменена/перелинкована между createRun и линком — ран-сирота не нужен
            cancelQuietly(judgeRun.getId());
            return null;
        }
        runLauncher.startWithBasePin(judgeRun.getId(), TextUtil.trimToNull(task.baseSha()));
        return judgeRun;
    }

    /** Судейский ран терминален: вердикт | провал (reason) | ещё идёт (null). */
    public JudgeOutcome collectTerminal(RunEntity judgeRun) {
        RunStatus status = judgeRun.getStatus();
        if (!status.isTerminal()) {
            return null;
        }
        if (status != RunStatus.COMPLETED) {
            return new JudgeOutcome("judge_run_" + status.name().toLowerCase(java.util.Locale.ROOT), null);
        }
        return extractVerdict(judgeRun);
    }

    public record JudgeOutcome(String failureReason, List<JudgeOutRecord> verdict) {

        public boolean failed() {
            return failureReason != null;
        }
    }

    private CreateRunCommand judgeRunCommand(
            BenchCellEntity cell,
            BenchSuiteEntity suite,
            BenchSuiteConfig config,
            BenchSuiteConfig.TaskSnapshot task,
            WorkspaceFacts facts,
            int judgeAttempt
    ) {
        BenchSuiteConfig.Judge judge = config.judge();
        if (judge == null || TextUtil.trimToNull(judge.flowCanonicalName()) == null) {
            throw new ValidationException("bench suite has no judge flow configured: " + suite.getId());
        }
        String alias = requireSingleMainAlias(suite.getProjectId());
        return new CreateRunCommand(
                suite.getProjectId(),
                task.baseRef(),
                judge.flowCanonicalName(),
                featureRequest(task),
                RunLaunchSource.BENCHMARK.apiValue(),
                AI_SESSION_MODE_ISOLATED,
                PUBLISH_MODE_LOCAL,
                GATE_MODE_SKIP_ALL,
                BenchWorkBranches.judgeWorkBranch(suite.getId(), cell.getId(), judgeAttempt),
                Map.of(),
                List.of(),
                false,
                null,
                null,
                List.of(alias),
                Map.of(),
                alias,
                Map.of(alias, task.baseRef()),
                judge.model(),
                false,
                List.of(),
                buildUserFiles(cell, suite, task, facts),
                Map.of());
    }

    private String requireSingleMainAlias(UUID projectId) {
        List<ProjectRepositoryEntity> repositories =
                projectRepositoryRefRepository.findByProjectIdOrderByAliasAsc(projectId);
        if (repositories.size() != 1 || !"main".equals(repositories.getFirst().getAlias())) {
            throw new ValidationException("bench judge requires a single-repository project with alias 'main': "
                    + projectId + " (repositories found: " + repositories.size() + ")");
        }
        return repositories.getFirst().getAlias();
    }

    List<UserFilePayload> buildUserFiles(
            BenchCellEntity cell,
            BenchSuiteEntity suite,
            BenchSuiteConfig.TaskSnapshot task,
            WorkspaceFacts facts
    ) {
        List<UserFilePayload> files = new ArrayList<>();
        files.add(userFile("task-snapshot.yaml", taskSnapshotYaml(task)));
        // каждое вложение — свой файл рана: пачка base64 в одном снимке пробивает пер-файловый лимит 5MB
        List<BenchSuiteConfig.Attachment> attachments = packAttachments(cell, suite, task);
        if (attachments.size() > MAX_JUDGE_ATTACHMENT_FILES) {
            log.warn("bench_judge_pack_attachments_capped cell_id={} kept={} dropped={}",
                    cell.getId(), MAX_JUDGE_ATTACHMENT_FILES,
                    attachments.size() - MAX_JUDGE_ATTACHMENT_FILES);
            attachments = attachments.subList(0, MAX_JUDGE_ATTACHMENT_FILES);
        }
        for (BenchSuiteConfig.Attachment attachment : attachments) {
            // '/' запрещён в user-file ране: reference/etalon.md → reference__etalon.md
            files.add(new UserFilePayload(BenchTaskService.packFileName(attachment.name()),
                    attachment.contentBase64()));
        }
        if (facts.diff() != null && !facts.diff().isBlank()) {
            files.add(userFile("diff-candidate.txt", truncateDiff(facts.diff())));
        }
        files.add(userFile("facts.json", facts.projectionJson()));
        return files;
    }

    /**
     * Вложения + эталон (имена с префиксом reference/) в пак судьи: байты — из таблицы
     * (один запрос по suite_id+task_id); в config_json только имена. Legacy-сьюты до выноса
     * байтов из config_json читаются полным парсом конфига.
     */
    private List<BenchSuiteConfig.Attachment> packAttachments(
            BenchCellEntity cell, BenchSuiteEntity suite, BenchSuiteConfig.TaskSnapshot task) {
        if (task.attachments() == null || task.attachments().isEmpty()) {
            return List.of();
        }
        List<BenchSuiteRepository.SuiteTaskAttachment> rows =
                suiteRepository.findSuiteTaskAttachments(cell.getSuiteId(), cell.getTaskId());
        if (!rows.isEmpty()) {
            return rows.stream()
                    .map(row -> new BenchSuiteConfig.Attachment(row.fileName(), row.contentBase64()))
                    .toList();
        }
        BenchSuiteConfig full = BenchSuiteConfig.readQuietly(suite.getConfigJson());
        BenchSuiteConfig.TaskSnapshot fullTask = full == null ? null : full.taskOf(cell.getTaskId());
        return fullTask == null || fullTask.attachments() == null
                ? List.of()
                : fullTask.attachments();
    }

    String featureRequest(BenchSuiteConfig.TaskSnapshot task) {
        List<BenchSuiteConfig.JudgeMetric> metrics = task == null ? null : task.metrics();
        boolean contract = metrics != null && !metrics.isEmpty();
        StringBuilder prompt = new StringBuilder("Ты — судья бенчмарка-эксперимента. Дано: задача"
                + " (task-snapshot.yaml), дифф кандидата"
                + " (diff-candidate.txt), машинные факты (facts.json); вложения задачи приложены"
                + " отдельными файлами. Эталонное решение = 5 — максимум шкалы.\n\n"
                + "Правила:\n"
                + "1. Шкала каждой метрики 0–5, ЭТАЛОН = 5. Все оценки ≤ 5.\n");
        if (contract) {
            prompt.append("2. Состав метрик фиксирован контрактом ниже: выставь РОВНО эти ключи;")
                    .append(" лишний или недостающий ключ = провал вердикта.\n");
        } else {
            prompt.append("2. Состав метрик задаёшь ТЫ: ключи по-русски, осмысленные для этой задачи")
                    .append(" (например: «соответствие заданию», «качество кода», «тесты»)")
                    .append(". Фиксированного набора нет.\n");
        }
        prompt.append("3. facts.json содержит run_status: если он не \"completed\", запуск кандидата")
                .append(" не завершён (fail/crash/cancel) и дифф может быть частичным — всем метрикам ставь")
                .append(" score=null и reason=run_not_finalized, кроме метрик, которые реально оцениваемы")
                .append(" по имеющемуся диффу.\n")
                .append("4. score = null, если данных нет; тогда заполни reason: no_etalon (нет эталона)")
                .append(" или run_not_finalized (запуск не завершён).\n")
                .append("5. Каждое отклонение от 5 обязано иметь комментарий с указанием файла/строки.\n")
                .append("6. Если метрику не оценить без решения человека (спорное требование, вкусовщина,")
                .append(" недостающая информация) — поставь ей \"needs_human\": true: платформа подсветит")
                .append(" клетку и откроет форму ручного решения.\n")
                .append("7. Запиши produced-артефакт judge-out.json: [{\"key\": \"...\", \"score\": 0..5|null,")
                .append(" \"comment\": \"...\", \"reason\": \"no_etalon|run_not_finalized\",")
                .append(" \"needs_human\": true|false}]. Ключи метрик не повторяй.\n")
                .append("Эталонное решение приложено файлами reference__* — это чеклист покрытых")
                .append(" требований, а НЕ образец реализации: сравнивать похожесть кода нельзя.")
                .append(" Для каждого поведения, которое закрывает эталон, проверь, что дифф кандидата")
                .append(" закрывает эквивалент; отсутствие эквивалента снижает оценку соответствующей")
                .append(" метрики с обоснованием в comment.\n");
        if (contract) {
            prompt.append("Контракт метрик (ключ — что проверять):\n");
            for (BenchSuiteConfig.JudgeMetric metric : metrics) {
                prompt.append("- ").append(metric.key()).append(" — ").append(metric.what()).append('\n');
            }
        }
        prompt.append("Задача: ").append(task == null ? "" : task.title()).append('\n');
        return prompt.toString();
    }

    /** Снимок задачи без base64-вложений (вложения идут отдельными файлами рана); имена — для ориентира. */
    private String taskSnapshotYaml(BenchSuiteConfig.TaskSnapshot task) {
        Map<String, Object> snapshot = new java.util.LinkedHashMap<>();
        snapshot.put("task_key", task.taskKey());
        snapshot.put("title", task.title());
        snapshot.put("base_ref", task.baseRef());
        snapshot.put("base_sha", task.baseSha());
        snapshot.put("task_hash", task.taskHash());
        snapshot.put("instruction", task.instruction());
        if (task.metrics() != null && !task.metrics().isEmpty()) {
            List<Map<String, String>> metrics = new ArrayList<>();
            for (BenchSuiteConfig.JudgeMetric metric : task.metrics()) {
                metrics.add(Map.of("key", metric.key(), "what", metric.what()));
            }
            snapshot.put("judge_metrics", metrics);
        }
        snapshot.put("attachments", task.attachments() == null
                ? List.of()
                : task.attachments().stream().map(BenchSuiteConfig.Attachment::name).toList());
        try {
            return YAML.writeValueAsString(snapshot);
        } catch (Exception ex) {
            throw new IllegalStateException("task snapshot yaml write failed", ex);
        }
    }

    // откат на границу символа: разрез посреди мультибайтной последовательности
    // даёт U+FFFD, который ре-кодируется шире и пробивает лимит
    public static String truncateDiff(String diff) {
        byte[] bytes = diff.getBytes(StandardCharsets.UTF_8);
        int cut = MAX_DIFF_FILE_BYTES - TRUNCATION_MARKER_BYTES.length;
        if (bytes.length <= cut) {
            return diff;
        }
        while (cut > 0 && (bytes[cut] & 0xC0) == 0x80) {
            cut--;
        }
        return new String(bytes, 0, cut, StandardCharsets.UTF_8) + TRUNCATION_MARKER;
    }

    private static UserFilePayload userFile(String name, String content) {
        return new UserFilePayload(name, Base64.getEncoder().encodeToString(content.getBytes(StandardCharsets.UTF_8)));
    }

    // ── извлечение вердикта ───────────────────────────────────────────────────

    private JudgeOutcome extractVerdict(RunEntity judgeRun) {
        ArtifactVersionEntity artifact = (judgeRun.usesPerAttemptCheckpoints()
                ? activeArtifactVersions.latestActiveByKey(judgeRun.getId(),
                        artifactPathResolver.artifactKeyForPath(BenchJudgeOut.ARTIFACT_PATH))
                : artifactVersionRepository.findFirstByRunIdAndArtifactKeyOrderByCreatedAtDesc(
                        judgeRun.getId(), artifactPathResolver.artifactKeyForPath(BenchJudgeOut.ARTIFACT_PATH)))
                .filter(candidate -> candidate.getKind() == ArtifactKind.PRODUCED)
                .orElse(null);
        if (artifact == null) {
            return new JudgeOutcome(REASON_VERDICT_MISSING, null);
        }
        Path path = Path.of(artifact.getPath());
        if (!judgeRun.usesPerAttemptCheckpoints() || artifact.getScope() != ArtifactScope.PROJECT) {
            String actualChecksum = workspaceFs.fileChecksumOrNull(path);
            if (actualChecksum == null || !actualChecksum.equals(artifact.getChecksum())) {
                return new JudgeOutcome(REASON_VERDICT_CHECKSUM_MISMATCH, null);
            }
        }
        // trusted root = родитель файла (native open открывает директорию-корень)
        try {
            WorkspacePort.SecureReadResult read =
                    workspacePort.readFileSecurely(path.getParent(), path, MAX_VERDICT_READ_BYTES);
            if (read.size() > MAX_VERDICT_READ_BYTES || read.content().length == 0) {
                return new JudgeOutcome("verdict_invalid: not readable", null);
            }
            return new JudgeOutcome(null, BenchJudgeOut.parseJson(new String(read.content(), StandardCharsets.UTF_8)));
        } catch (IOException ex) {
            log.warn("bench_judge_verdict_read_failed path={} error={}", path, ex.getMessage());
            return new JudgeOutcome("verdict_invalid: not readable", null);
        } catch (ValidationException ex) {
            return new JudgeOutcome("verdict_invalid: " + ex.getMessage(), null);
        }
    }

    // ── кэш судьи ─────────────────────────────────────────────────────────────

    private static boolean contractSatisfied(
            List<JudgeOutRecord> verdict, BenchSuiteConfig.TaskSnapshot task) {
        if (task.metrics() == null) {
            return true;
        }
        try {
            BenchJudgeOut.enforceContract(verdict, task.metrics());
            return true;
        } catch (ValidationException ex) {
            return false;
        }
    }

    /** Ключ = sha256(task_hash + дифф кандидата + проекция фактов + judge_flow@model). */
    public String cacheKey(String taskHash, String diffChecksum, String projectionJson, String judgePinWithModel) {
        String key = ChecksumUtil.sha256(String.join(
                ChecksumUtil.sha256(safe(taskHash)),
                ChecksumUtil.sha256(safe(diffChecksum)),
                ChecksumUtil.sha256(safe(projectionJson)),
                ChecksumUtil.sha256(safe(judgePinWithModel))));
        return "sha256:" + key;
    }

    /** Попадание → verdict из кэша, judge-ран не создаётся; повреждённая запись — не попадание. */
    public Optional<List<JudgeOutRecord>> lookup(String cacheKey, String judgeFlow) {
        if (cacheKey == null || cacheKey.isBlank() || judgeFlow == null || judgeFlow.isBlank()) {
            return Optional.empty();
        }
        return cacheRepository.findByTaskHashAndJudgeFlow(cacheKey, judgeFlow)
                .flatMap(entity -> {
                    try {
                        return Optional.of(BenchJudgeOut.parseJson(entity.getVerdict()));
                    } catch (RuntimeException ex) {
                        return Optional.empty();
                    }
                });
    }

    public void save(String cacheKey, String judgeFlow, List<JudgeOutRecord> verdict) {
        if (cacheKey == null || cacheKey.isBlank() || judgeFlow == null || judgeFlow.isBlank()) {
            return;
        }
        // Одна TX на find→delete→insert: иначе конкурентный читатель между коммитами
        // видит пустой кэш (или запись дважды реинсертится после падения delete).
        transactionTemplate.executeWithoutResult(status -> {
            cacheRepository.findByTaskHashAndJudgeFlow(cacheKey, judgeFlow).ifPresent(existing ->
                    cacheRepository.deleteByTaskHashAndJudgeFlow(cacheKey, judgeFlow));
            cacheRepository.save(BenchJudgeCacheEntity.builder()
                    .id(UUID.randomUUID())
                    .taskHash(cacheKey)
                    .judgeFlow(judgeFlow)
                    .verdict(BenchJudgeOut.toJson(verdict))
                    .createdAt(clockPort.now())
                    .build());
        });
    }

    /** Инвалидация при ручном перезапуске судьи (rerunJudge): запись удаляется, прогон заново. */
    public void invalidate(String cacheKey, String judgeFlow) {
        if (cacheKey != null && !cacheKey.isBlank()) {
            cacheRepository.deleteByTaskHashAndJudgeFlow(cacheKey, judgeFlow);
        }
    }

    public static String judgePinWithModel(String judgeFlowPin, String model) {
        return safe(judgeFlowPin) + "@" + (model == null || model.isBlank() ? "default" : model);
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    // ── tx-хелпер клетки: гард → мутация → save → bool ────────────────────────

    private boolean updateCell(UUID cellId, Predicate<BenchCellEntity> guard, Consumer<BenchCellEntity> change) {
        return Boolean.TRUE.equals(transactionTemplate.execute(status -> {
            BenchCellEntity fresh = suiteRepository.findCellById(cellId).orElse(null);
            if (fresh == null || !guard.test(fresh)) {
                return false;
            }
            change.accept(fresh);
            suiteRepository.saveCell(fresh);
            return true;
        }));
    }

    private void updateCellQuietly(UUID cellId, Predicate<BenchCellEntity> guard, Consumer<BenchCellEntity> change) {
        try {
            updateCell(cellId, guard, change);
        } catch (OptimisticLockingFailureException ex) {
            log.warn("bench_cell_fail_mark_conflict cell_id={}", cellId);
        }
    }
}
