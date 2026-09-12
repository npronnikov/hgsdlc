package ru.hgd.sdlc.application.benchmark.suite;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.port.in.ExecutionStartUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Старт bench-рана: afterCommit (ран-воркер должен видеть зафиксированную строку) →
 * worker-поток: base_pin one-shot → dispatchStartRun. Пин обязан закончиться до тика —
 * taskExecutor.execute сериализует порядок (старт-таска не существует, пока пин идёт).
 *
 * <p>base_pin строго one-shot: детерминизм базы клетки. Воркспейс материализуется синхронно
 * в worker-потоке (ensureWorkspacePrepared идемпотентен по .git, прецедент resumeRun), затем
 * async startRun пропускает клон и идёт в тик. Гварды: ран обязан быть CREATED (иначе работа
 * рана была бы стёрта reset --hard) и audit-маркер base_pin_applied/base_pin_fallback.
 */
@Service
public class BenchRunLauncher {

    public static final String EVENT_APPLIED = "base_pin_applied";
    public static final String EVENT_FALLBACK = "base_pin_fallback";

    private static final Logger log = LoggerFactory.getLogger(BenchRunLauncher.class);

    private final ExecutionStartUseCase executionStartUseCase;
    private final ExecutionRunRepository runRepository;
    private final ExecutionAuditEventRepository auditEventRepository;
    private final RunWorkspaceBootstrap runWorkspaceBootstrap;
    private final RunRepositoryWorkspaceService runRepositoryWorkspaceService;
    private final RunBranchSyncService runBranchSyncService;
    private final AuditTxService auditTxService;
    private final JsonPayloads jsonPayloads;
    private final TaskExecutor taskExecutor;

    public BenchRunLauncher(
            ExecutionStartUseCase executionStartUseCase,
            ExecutionRunRepository runRepository,
            ExecutionAuditEventRepository auditEventRepository,
            RunWorkspaceBootstrap runWorkspaceBootstrap,
            RunRepositoryWorkspaceService runRepositoryWorkspaceService,
            RunBranchSyncService runBranchSyncService,
            AuditTxService auditTxService,
            JsonPayloads jsonPayloads,
            TaskExecutor taskExecutor
    ) {
        this.executionStartUseCase = executionStartUseCase;
        this.runRepository = runRepository;
        this.auditEventRepository = auditEventRepository;
        this.runWorkspaceBootstrap = runWorkspaceBootstrap;
        this.runRepositoryWorkspaceService = runRepositoryWorkspaceService;
        this.runBranchSyncService = runBranchSyncService;
        this.auditTxService = auditTxService;
        this.jsonPayloads = jsonPayloads;
        this.taskExecutor = taskExecutor;
    }

    public void startWithBasePin(UUID runId, String basePinSha) {
        Runnable start = () -> {
            try {
                applyBasePinQuietly(runId, basePinSha);
                executionStartUseCase.dispatchStartRun(runId);
            } catch (RuntimeException ex) {
                log.error("bench_run_start_failed run_id={}", runId, ex);
            }
        };
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    taskExecutor.execute(start);
                }
            });
            return;
        }
        taskExecutor.execute(start);
    }

    private void applyBasePinQuietly(UUID runId, String basePinSha) {
        try {
            applyBasePinOnce(runId, basePinSha);
        } catch (RuntimeException ex) {
            // клон мог упасть — ран уже помечен failRun, старт ничего не сделает
            log.warn("bench_base_pin_failed run_id={} error={}", runId, ex.getMessage());
        }
    }

    private void applyBasePinOnce(UUID runId, String basePinSha) {
        if (basePinSha == null || basePinSha.isBlank()) {
            return;
        }
        RunEntity run = runRepository.findById(runId).orElse(null);
        if (run == null || run.getStatus() != RunStatus.CREATED) {
            return;
        }
        if (auditEventRepository.existsByRunIdAndEventType(runId, EVENT_APPLIED)
                || auditEventRepository.existsByRunIdAndEventType(runId, EVENT_FALLBACK)) {
            return;
        }
        if (run.getBaseHeadSha() == null) {
            runWorkspaceBootstrap.ensureWorkspacePrepared(run);
            run = runRepository.findById(runId).orElse(null);
            if (run == null || run.getStatus() != RunStatus.CREATED) {
                return;
            }
        }
        Map<String, Object> appliedShas = new LinkedHashMap<>();
        List<Map<String, Object>> fallbacks = new java.util.ArrayList<>();
        List<RunRepositoryWorkspace> repositories = runRepositoryWorkspaceService.repositoriesForRun(run);
        for (RunRepositoryWorkspace repository : repositories) {
            try {
                if (!runBranchSyncService.isCommitObjectId(run, repository, basePinSha)) {
                    fallbacks.add(jsonPayloads.mapOf("alias", repository.alias(), "reason", "revision_missing"));
                    continue;
                }
                runBranchSyncService.resetWorkBranchToCommit(run, repository, repository.workBranch(), basePinSha);
                appliedShas.put(repository.alias(), basePinSha);
            } catch (RunBranchSyncService.BranchSyncException ex) {
                if ("REVISION_MISSING".equals(ex.errorCode())) {
                    fallbacks.add(jsonPayloads.mapOf("alias", repository.alias(), "reason", "revision_missing"));
                    continue;
                }
                throw ex;
            }
        }
        boolean applied = !appliedShas.isEmpty();
        if (!applied) {
            log.warn("base_pin_fallback run_id={} reason=revision_missing work_branch={}", runId, run.getWorkBranch());
        }
        auditTxService.appendAudit(
                runId, null, null,
                applied ? EVENT_APPLIED : EVENT_FALLBACK,
                ActorType.SYSTEM, "runtime",
                jsonPayloads.mapOf(
                        "applied", applied,
                        "shas", appliedShas,
                        "work_branch", run.getWorkBranch(),
                        "fallbacks", fallbacks
                ));
    }
}
