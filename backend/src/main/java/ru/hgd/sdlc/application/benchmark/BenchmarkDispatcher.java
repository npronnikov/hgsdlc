package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.benchmark.BenchGatePolicyService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.port.in.ExecutionApproveUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCancelUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionStartUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Separate benchmark queue. It prepares each alias from the source Run's local B before any workflow tick. */
@Component
@RequiredArgsConstructor
public class BenchmarkDispatcher {
    private static final Logger log = LoggerFactory.getLogger(BenchmarkDispatcher.class);

    private final JdbcTemplate jdbc;
    private final BenchmarkBasketService baskets;
    private final ExecutionRunRepository runs;
    private final RunRepositoryRepository repositories;
    private final RunWorkspacePaths paths;
    private final RunStateTxService runState;
    private final ExecutionStartUseCase execution;
    private final ExecutionCancelUseCase cancellation;
    private final ExecutionApproveUseCase approvals;
    private final ExecutionGateInstanceRepository gates;
    private final ObjectMapper json;
    @org.springframework.beans.factory.annotation.Autowired
    private ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission startupAdmission;

    private record QueuedCase(UUID id, UUID benchmarkRunId, UUID sourceRunId, UUID candidateRunId,
                              String manifestJson, String featureRequest, String challengerFlow,
                              String gateMode, UUID projectId, String aliasesJson) {}

    private TransactionTemplate ownedCancellationTransaction;

    @Autowired
    void configureCancellationTransaction(PlatformTransactionManager transactionManager) {
        ownedCancellationTransaction = new TransactionTemplate(transactionManager);
        ownedCancellationTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Value("${hgsdlc.worker.schema-v2.enabled:false}")
    private boolean ownerSchemaEnabled;

    @Scheduled(fixedDelayString = "${benchmark.dispatch-interval-ms:5000}",
            initialDelayString = "${benchmark.dispatch-initial-delay-ms:15000}")
    public void tick() {
        if (ownerSchemaEnabled) {
            return;
        }
        if (startupAdmission != null && !startupAdmission.isReady()) return;
        for (QueuedCase candidate : pending()) {
            try { prepareAndLaunch(candidate); }
            catch (RuntimeException ex) {
                log.error("benchmark_case_prepare_failed case_id={}", candidate.id(), ex);
            }
        }
        for (QueuedCase candidate : active()) {
            try { poll(candidate); }
            catch (RuntimeException ex) { log.error("benchmark_case_poll_failed case_id={}", candidate.id(), ex); }
        }
        finishRuns();
    }

    public void cancelCase(UUID caseId, User actor) {
        if (ownerSchemaEnabled) {
            UUID candidate = ownedCancellationTransaction.execute(ignored -> cancelOwnedCase(caseId));
            if (candidate != null) {
                cancellation.cancelRun(candidate, actor);
            }
            return;
        }
        List<QueuedCase> rows = jdbc.query("""
                SELECT c.id, c.benchmark_run_id, c.source_run_id, c.candidate_run_id,
                       c.source_manifest_json, c.feature_request, b.challenger_flow, b.gate_mode,
                       b.project_id, b.config_json AS repository_aliases_json
                FROM benchmark_run_cases c JOIN benchmark_runs b ON b.id=c.benchmark_run_id
                WHERE c.id=?
                """, (rs, row) -> map(rs), caseId);
        if (rows.isEmpty()) throw new NotFoundException("Benchmark case not found: " + caseId);
        QueuedCase item = rows.getFirst();
        int queued = jdbc.update("UPDATE benchmark_run_cases SET status='CANCELLED', finished_at=?, dispatch_lease_until=NULL, resource_version=resource_version+1 WHERE id=? AND status IN ('PENDING','PREPARING')",
                Timestamp.from(Instant.now()), caseId);
        if (queued == 1) {
            if (item.candidateRunId() != null) cancellation.cancelRun(item.candidateRunId(), actor);
            return;
        }
        if (item.candidateRunId() == null) throw new ConflictException("Benchmark case cannot be cancelled in its current state");
        String status = caseStatus(caseId);
        if (!List.of("RUNNING", "ASSISTANCE_REQUIRED").contains(status)) {
            throw new ConflictException("Benchmark case cannot be cancelled in its current state");
        }
        cancellation.cancelRun(item.candidateRunId(), actor);
    }

    private UUID cancelOwnedCase(UUID caseId) {
        record Parent(UUID id, String status) {}
        // Serialize sibling cancellations before either transaction changes its case.
        var parents = jdbc.query("""
                SELECT id, status FROM benchmark_runs
                WHERE id = (SELECT benchmark_run_id FROM benchmark_run_cases WHERE id=?)
                FOR UPDATE
                """, (row, index) -> new Parent(row.getObject("id", UUID.class), row.getString("status")), caseId);
        if (parents.isEmpty()) {
            throw new NotFoundException("Benchmark case not found: " + caseId);
        }
        var parent = parents.getFirst();
        if (!"RUNNING".equals(parent.status())) {
            throw new ConflictException("Benchmark case cannot be cancelled in its current state");
        }
        var linked = jdbc.queryForList("""
                SELECT candidate_run_id FROM benchmark_run_cases
                WHERE id=? AND benchmark_run_id=? AND candidate_run_id IS NOT NULL
                    AND status IN ('PREPARING','RUNNING','ASSISTANCE_REQUIRED')
                """, UUID.class, caseId, parent.id());
        if (!linked.isEmpty()) {
            return linked.getFirst();
        }
        var now = Timestamp.from(Instant.now());
        int cancelled = jdbc.update("""
                UPDATE benchmark_run_cases
                SET status='CANCELLED', finished_at=?, dispatch_lease_until=NULL, resource_version=resource_version+1
                WHERE id=? AND benchmark_run_id=? AND status='PENDING'
                    AND candidate_run_id IS NULL AND candidate_run_uuid IS NULL
                """, now, caseId, parent.id());
        if (cancelled != 1) {
            throw new ConflictException("Benchmark case cannot be cancelled in its current state");
        }
        jdbc.update("""
                UPDATE benchmark_runs
                SET status='CANCELLED', finished_at=?, resource_version=resource_version+1
                WHERE id=? AND NOT EXISTS (
                    SELECT 1 FROM benchmark_run_cases c
                    WHERE c.benchmark_run_id=benchmark_runs.id AND c.status<>'CANCELLED')
                """, now, parent.id());
        return null;
    }

    private List<QueuedCase> pending() {
        return jdbc.query("""
                SELECT c.id, c.benchmark_run_id, c.source_run_id, c.candidate_run_id,
                       c.source_manifest_json, c.feature_request, b.challenger_flow, b.gate_mode,
                       b.project_id, b.config_json AS repository_aliases_json
                FROM benchmark_run_cases c JOIN benchmark_runs b ON b.id=c.benchmark_run_id
                WHERE b.status='RUNNING' AND c.status IN ('PENDING','PREPARING')
                  AND (c.dispatch_lease_until IS NULL OR c.dispatch_lease_until < ?)
                ORDER BY b.started_at, c.ordinal
                """, (rs, row) -> map(rs), Timestamp.from(Instant.now()));
    }

    private List<QueuedCase> active() {
        return jdbc.query("""
                SELECT c.id, c.benchmark_run_id, c.source_run_id, c.candidate_run_id,
                       c.source_manifest_json, c.feature_request, b.challenger_flow, b.gate_mode,
                       b.project_id, b.config_json AS repository_aliases_json
                FROM benchmark_run_cases c JOIN benchmark_runs b ON b.id=c.benchmark_run_id
                WHERE b.status='RUNNING' AND c.status IN ('RUNNING','ASSISTANCE_REQUIRED')
                ORDER BY b.started_at, c.ordinal
                """, (rs, row) -> map(rs));
    }

    private static QueuedCase map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new QueuedCase(rs.getObject("id", UUID.class), rs.getObject("benchmark_run_id", UUID.class),
                rs.getObject("source_run_id", UUID.class), rs.getObject("candidate_run_id", UUID.class),
                rs.getString("source_manifest_json"), rs.getString("feature_request"),
                rs.getString("challenger_flow"), rs.getString("gate_mode"),
                rs.getObject("project_id", UUID.class), rs.getString("repository_aliases_json"));
    }

    private void prepareAndLaunch(QueuedCase item) {
        UUID token = UUID.randomUUID();
        int claimed = jdbc.update("""
                UPDATE benchmark_run_cases SET status='PREPARING', dispatch_token=?, dispatch_lease_until=?,
                    resource_version=resource_version+1
                WHERE id=? AND status IN ('PENDING','PREPARING')
                  AND (dispatch_lease_until IS NULL OR dispatch_lease_until < ?)
                """, token, Timestamp.from(Instant.now().plus(15, ChronoUnit.MINUTES)), item.id(), Timestamp.from(Instant.now()));
        if (claimed == 0) return;
        UUID candidateId = item.candidateRunId();
        try {
            if (item.sourceRunId() == null) throw new IOException("Source Run was explicitly purged");
            RunEntity source = runs.findById(item.sourceRunId())
                    .orElseThrow(() -> new IOException("Source Run was explicitly purged"));
            JsonNode config = json.readTree(item.aliasesJson());
            List<String> aliases = json.convertValue(config.path("repository_aliases"),
                    json.getTypeFactory().constructCollectionType(List.class, String.class));
            Map<String, Object> env = config.path("env").isObject()
                    ? json.convertValue(config.path("env"),
                            json.getTypeFactory().constructMapType(Map.class, String.class, Object.class))
                    : Map.of();
            Map<String, String> externalGateBindings = config.path("external_gate_bindings").isObject()
                    ? json.convertValue(config.path("external_gate_bindings"),
                            json.getTypeFactory().constructMapType(Map.class, String.class, String.class))
                    : Map.of();
            var health = baskets.health(source.getId(), aliases);
            String changeReason = baskets.manifestChangeReason(item.manifestJson(), health);
            if (changeReason != null) {
                throw new IOException("Source Run workspace changed: " + changeReason);
            }
            JsonNode manifest = json.readTree(item.manifestJson());
            if (candidateId == null) {
                List<UUID> existing = jdbc.query("SELECT id FROM runs WHERE work_branch=? AND launch_source='BENCHMARK'",
                        (rs, row) -> rs.getObject(1, UUID.class), branch(item.id()));
                if (!existing.isEmpty()) candidateId = existing.getFirst();
            }
            if (candidateId == null) {
                Map<String, String> branches = repositories.findByRunIdOrderBySelectionOrderAscAliasAsc(source.getId()).stream()
                        .collect(java.util.stream.Collectors.toMap(
                                ru.hgd.sdlc.domain.execution.RunRepositoryEntity::getAlias,
                                ru.hgd.sdlc.domain.execution.RunRepositoryEntity::getTargetBranch));
                CreateRunCommand command = new CreateRunCommand(item.projectId(), source.getTargetBranch(),
                        item.challengerFlow(), item.featureRequest(), RunLaunchSource.BENCHMARK.apiValue(),
                        "isolated_attempt_sessions", "local", "require_all_gates", branch(item.id()),
                        env, List.of(), false, null, null, aliases, Map.of(),
                        flowRepositoryAlias(json, source, aliases), branches, config.path("run_model").asText(null),
                        false, List.of(), List.of(), externalGateBindings);
                candidateId = execution.createRun(command, null).getId();
            }
            jdbc.update("UPDATE benchmark_run_cases SET candidate_run_id=?, candidate_run_uuid=? WHERE id=? AND dispatch_token=?",
                    candidateId, candidateId, item.id(), token);
            if ("CANCELLED".equals(caseStatus(item.id()))) {
                cancellation.cancelRun(candidateId, null);
                return;
            }
            RunEntity candidate = runs.findById(candidateId)
                    .orElseThrow(() -> new IOException("Candidate Run is unavailable"));
            if (!candidate.isBenchmarkProtected() || candidate.getStatus() != RunStatus.CREATED) {
                throw new IOException("Candidate Run is not protected or already started");
            }
            Path sourceRoot = paths.resolveRunWorkspaceRoot(source);
            Path candidateRoot = paths.resolveRunWorkspaceRoot(candidate);
            for (String alias : aliases) {
                String base = manifest.path("repositories").path(alias).path("base_sha").asText(null);
                if (base == null) throw new IOException("B[" + alias + "] is missing from frozen manifest");
                Path sourceRepo = sourceRoot.resolve(alias);
                Path candidateRepo = candidateRoot.resolve(alias);
                prepareAlias(sourceRepo, candidateRepo, base, branch(item.id()));
                repositories.recordBaseHeadSha(candidateId, alias, base);
            }
            int released = jdbc.update("UPDATE benchmark_run_cases SET status='RUNNING', candidate_status='CREATED', started_at=?, dispatch_lease_until=NULL, resource_version=resource_version+1 WHERE id=? AND dispatch_token=? AND status='PREPARING'",
                    Timestamp.from(Instant.now()), item.id(), token);
            if (released == 1) execution.dispatchStartRun(candidateId);
            else if ("CANCELLED".equals(caseStatus(item.id()))) cancellation.cancelRun(candidateId, null);
        } catch (Exception ex) {
            int failed = jdbc.update("UPDATE benchmark_run_cases SET status='FAILED', error_code='PREPARATION_FAILED', error_message=?, dispatch_lease_until=NULL, finished_at=?, resource_version=resource_version+1 WHERE id=? AND dispatch_token=? AND status='PREPARING'",
                    ex.getMessage(), Timestamp.from(Instant.now()), item.id(), token);
            if (failed == 1 && candidateId != null) {
                RunEntity candidate = runs.findById(candidateId).orElse(null);
                if (candidate != null && candidate.getStatus() == RunStatus.CREATED) {
                    runState.failRun(candidateId, "BENCHMARK_PREPARATION_FAILED", ex.getMessage() == null ? "Candidate preparation failed" : ex.getMessage());
                }
            }
            throw new IllegalStateException(ex);
        }
    }

    private void poll(QueuedCase item) {
        if (item.candidateRunId() == null) {
            fail(item.id(), "CANDIDATE_MISSING", "Candidate Run link is missing");
            return;
        }
        RunEntity candidate = runs.findById(item.candidateRunId()).orElse(null);
        if (candidate == null) {
            fail(item.id(), "CANDIDATE_PURGED", "Candidate Run was explicitly purged");
            return;
        }
        RunStatus status = candidate.getStatus();
        jdbc.update("UPDATE benchmark_run_cases SET candidate_status=? WHERE id=?", status.name(), item.id());
        if (status == RunStatus.CREATED) {
            execution.dispatchStartRun(candidate.getId());
        } else if (status == RunStatus.COMPLETED) {
            jdbc.update("UPDATE benchmark_run_cases SET status='EVIDENCE_PENDING', candidate_status='COMPLETED', finished_at=? WHERE id=? AND status IN ('RUNNING','ASSISTANCE_REQUIRED')",
                    Timestamp.from(Instant.now()), item.id());
        } else if (status == RunStatus.FAILED || status == RunStatus.CANCELLED || status == RunStatus.CRASHED) {
            jdbc.update("UPDATE benchmark_run_cases SET status=?, candidate_status=?, error_code=?, error_message=?, finished_at=? WHERE id=?",
                    status.name(), status.name(), candidate.getErrorCode(), candidate.getErrorMessage(), Timestamp.from(Instant.now()), item.id());
        } else if (status == RunStatus.WAITING_GATE && "AUTOMATIC".equals(item.gateMode())) {
            handleAutomaticGate(item, candidate);
        } else if ("ASSISTANCE_REQUIRED".equals(caseStatus(item.id())) && status != RunStatus.WAITING_GATE) {
            jdbc.update("UPDATE benchmark_run_cases SET status='RUNNING', assistance_gate_id=NULL WHERE id=? AND status='ASSISTANCE_REQUIRED'",
                    item.id());
        }
    }

    private void handleAutomaticGate(QueuedCase item, RunEntity candidate) {
        for (var gate : gates.findByRunIdOrderByOpenedAtDesc(candidate.getId())) {
            if (gate.getClosedAt() != null) continue;
            if (gate.getGateKind() == GateKind.AI_CLARIFICATION && gate.getStatus() == GateStatus.AWAITING_INPUT) {
                jdbc.update("""
                        UPDATE benchmark_run_cases
                        SET status='ASSISTANCE_REQUIRED', health_reason=?, assistance_gate_id=?
                        WHERE id=? AND status IN ('RUNNING','ASSISTANCE_REQUIRED')
                          AND EXISTS (SELECT 1 FROM gate_instances g WHERE g.id=? AND g.closed_at IS NULL)
                        """, "AI clarification requires a human answer", gate.getId(), item.id(), gate.getId());
                return;
            }
            if (gate.getGateKind() == GateKind.HUMAN_INPUT && gate.getStatus() == GateStatus.AWAITING_INPUT) {
                jdbc.update("UPDATE benchmark_run_cases SET status='ASSISTANCE_REQUIRED', health_reason=?, assistance_gate_id=NULL WHERE id=? AND status IN ('RUNNING','ASSISTANCE_REQUIRED')",
                        "Required human input cannot be generated from a validated default", item.id());
                return;
            }
            if (gate.getGateKind() == GateKind.HUMAN_APPROVAL
                    && gate.getStatus() == GateStatus.AWAITING_ASSIGNEE_DECISION) {
                jdbc.update("UPDATE benchmark_run_cases SET status='RUNNING', assistance_gate_id=NULL WHERE id=? AND status='ASSISTANCE_REQUIRED'",
                        item.id());
                approvals.approveGate(gate.getId(), new ApproveGateCommand(gate.getResourceVersion(),
                        "Benchmark automatic approval", List.of()), BenchGatePolicyService.benchmarkSystemUser());
                approvals.dispatchProcessRunStep(candidate.getId(), candidate.getDebugContinuationEpoch());
                return;
            }
        }
    }

    private String caseStatus(UUID id) {
        return jdbc.queryForObject("SELECT status FROM benchmark_run_cases WHERE id=?", String.class, id);
    }

    private void fail(UUID id, String code, String message) {
        jdbc.update("UPDATE benchmark_run_cases SET status='FAILED', error_code=?, error_message=?, dispatch_lease_until=NULL, finished_at=?, resource_version=resource_version+1 WHERE id=? AND status IN ('PENDING','PREPARING','RUNNING','ASSISTANCE_REQUIRED')",
                code, message == null ? code : message, Timestamp.from(Instant.now()), id);
    }

    private void finishRuns() {
        record Completion(UUID id, long version) {}
        List<Completion> completed = jdbc.query("""
                SELECT id, resource_version FROM benchmark_runs
                WHERE status='RUNNING' AND NOT EXISTS (
                    SELECT 1 FROM benchmark_run_cases c WHERE c.benchmark_run_id=benchmark_runs.id
                      AND c.status IN ('PENDING','PREPARING','RUNNING','ASSISTANCE_REQUIRED','EVIDENCE_PENDING','EVIDENCE_COLLECTING','JUDGING'))
                """, (rs, row) -> new Completion(rs.getObject("id", UUID.class), rs.getLong("resource_version")));
        for (Completion run : completed) {
            // Retry increments the parent version. A stale completion must not close its new work.
            jdbc.update("""
                    UPDATE benchmark_runs SET status='COMPLETED', finished_at=?, resource_version=resource_version+1
                    WHERE id=? AND status='RUNNING' AND resource_version=? AND NOT EXISTS (
                        SELECT 1 FROM benchmark_run_cases c WHERE c.benchmark_run_id=benchmark_runs.id
                          AND c.status IN ('PENDING','PREPARING','RUNNING','ASSISTANCE_REQUIRED','EVIDENCE_PENDING','EVIDENCE_COLLECTING','JUDGING'))
                    """, Timestamp.from(Instant.now()), run.id(), run.version());
        }
    }

    private static String branch(UUID caseId) { return "benchmark/" + caseId; }

    static String flowRepositoryAlias(ObjectMapper json, RunEntity source, List<String> aliases) throws IOException {
        String saved = null;
        if (source.getLaunchParamsJson() != null && !source.getLaunchParamsJson().isBlank()) {
            JsonNode launch = json.readTree(source.getLaunchParamsJson());
            saved = launch.path("flowRepositoryAlias").asText(null);
            if (saved == null || saved.isBlank()) saved = launch.path("flow_repository_alias").asText(null);
        }
        return saved != null && aliases.contains(saved) ? saved : aliases.getFirst();
    }

    static void prepareAlias(Path sourceRepo, Path candidateRepo, String base, String branch) throws IOException {
        if (base == null || !base.matches("[0-9a-fA-F]{40,64}")) throw new IOException("B is missing or invalid");
        if (!Files.exists(candidateRepo)) {
            gitClone(sourceRepo, candidateRepo);
            git(candidateRepo, "checkout", "-B", branch, base);
        }
        String head = git(candidateRepo, "rev-parse", "HEAD");
        if (!base.equalsIgnoreCase(head)) throw new IOException("Candidate HEAD differs from frozen B");
    }

    private static void gitClone(Path source, Path destination) throws IOException {
        Files.createDirectories(destination.getParent());
        command(List.of("git", "clone", "--local", "--no-hardlinks", "--no-checkout",
                source.toString(), destination.toString()));
    }

    private static String git(Path repository, String... args) throws IOException {
        var command = new java.util.ArrayList<String>();
        command.add("git");
        command.add("-C");
        command.add(repository.toString());
        command.addAll(List.of(args));
        return command(command);
    }

    private static String command(List<String> command) throws IOException {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        try {
            if (!process.waitFor(2, TimeUnit.MINUTES)) {
                process.destroyForcibly();
                throw new IOException("Local Git preparation timed out");
            }
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            if (process.exitValue() != 0) throw new IOException("Local Git preparation failed: " + output);
            return output;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("Local Git preparation interrupted", ex);
        }
    }
}
