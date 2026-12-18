package ru.hgd.sdlc.application.benchmark;

import ru.hgd.sdlc.application.execution.support.BenchmarkGateContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.port.in.ExecutionApproveUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCancelUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionStartUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.shared.ConflictException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

class BenchmarkDispatcherLifecycleTest {
    @TempDir Path root;
    JdbcTemplate jdbc;
    UUID benchmarkId = UUID.randomUUID(), caseId = UUID.randomUUID(), sourceId = UUID.randomUUID();
    UUID candidateId = UUID.randomUUID(), projectId = UUID.randomUUID();
    RunEntity source, candidate;
    ExecutionRunRepository runs;
    RunRepositoryRepository repositories;
    RunWorkspacePaths paths;
    BenchmarkBasketService baskets;
    ExecutionStartUseCase execution;
    RunStateTxService state = mock(RunStateTxService.class);
    ExecutionCancelUseCase cancellation = mock(ExecutionCancelUseCase.class);
    ExecutionApproveUseCase approvals = mock(ExecutionApproveUseCase.class);
    ExecutionGateInstanceRepository gates = mock(ExecutionGateInstanceRepository.class);
    BenchmarkDispatcher dispatcher;

    @BeforeEach
    void setUp() throws Exception {
        Path sourceRoot = Files.createDirectories(root.resolve("source"));
        Path repo = Files.createDirectories(sourceRoot.resolve("code"));
        git(repo, "init");
        Files.writeString(repo.resolve("source.txt"), "source");
        git(repo, "add", ".");
        git(repo, "-c", "user.name=Test", "-c", "user.email=test@example.com", "commit", "-m", "initial");
        String base = git(repo, "rev-parse", "HEAD");
        jdbc = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:benchmark-dispatch-model-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", ""));
        jdbc.execute("CREATE ALIAS clock_timestamp FOR 'java.time.OffsetDateTime.now()'");
        jdbc.execute("""
                CREATE TABLE benchmark_runs(id UUID PRIMARY KEY, project_id UUID, challenger_flow VARCHAR,
                    gate_mode VARCHAR, config_json CLOB, status VARCHAR, started_at TIMESTAMP WITH TIME ZONE,
                    finished_at TIMESTAMP WITH TIME ZONE, resource_version BIGINT DEFAULT 0)
                """);
        jdbc.execute("""
                CREATE TABLE benchmark_run_cases(id UUID PRIMARY KEY, benchmark_run_id UUID, ordinal INT,
                    source_run_id UUID, candidate_run_id UUID, candidate_run_uuid UUID, source_manifest_json CLOB,
                    feature_request CLOB, status VARCHAR, candidate_status VARCHAR, dispatch_token UUID,
                    dispatch_lease_until TIMESTAMP WITH TIME ZONE, started_at TIMESTAMP WITH TIME ZONE,
                    finished_at TIMESTAMP WITH TIME ZONE, error_code VARCHAR, error_message CLOB, health_reason VARCHAR,
                    assistance_gate_id UUID,
                    resource_version BIGINT DEFAULT 0)
                """);
        jdbc.execute("CREATE TABLE runs(id UUID, work_branch VARCHAR, launch_source VARCHAR)");
        jdbc.execute("CREATE TABLE gate_instances(id UUID PRIMARY KEY, closed_at TIMESTAMP WITH TIME ZONE)");

        ObjectMapper json = new ObjectMapper();
        var config = json.createObjectNode();
        config.putArray("repository_aliases").add("code");

        String manifest = json.writeValueAsString(Map.of("repositories", Map.of("code", Map.of("base_sha", base))));
        jdbc.update("INSERT INTO benchmark_runs(id,project_id,challenger_flow,gate_mode,config_json,status) VALUES(?,?,?,?,?,?)",
                benchmarkId, projectId, "challenger@1", "MANUAL", config.toString(), "RUNNING");
        jdbc.update("INSERT INTO benchmark_run_cases(id,benchmark_run_id,ordinal,source_run_id,source_manifest_json,feature_request,status) VALUES(?,?,?,?,?,?,?)",
                caseId, benchmarkId, 1, sourceId, manifest, "Feature", "PENDING");
        source = RunEntity.builder().id(sourceId).targetBranch("main").build();
        candidate = RunEntity.builder().id(candidateId).status(RunStatus.CREATED).benchmarkProtected(true).build();
        runs = mock(ExecutionRunRepository.class);
        when(runs.findById(sourceId)).thenReturn(Optional.of(source));
        when(runs.findById(candidateId)).thenReturn(Optional.of(candidate));
        repositories = mock(RunRepositoryRepository.class);
        when(repositories.findByRunIdOrderBySelectionOrderAscAliasAsc(sourceId)).thenReturn(List.of());
        paths = mock(RunWorkspacePaths.class);
        when(paths.resolveRunWorkspaceRoot(source)).thenReturn(sourceRoot);
        when(paths.resolveRunWorkspaceRoot(candidate)).thenReturn(root.resolve("candidate"));
        baskets = mock(BenchmarkBasketService.class);
        when(baskets.health(sourceId, List.of("code"))).thenReturn(
                new BenchmarkSourceHealth(Instant.now(), "HEALTHY", null, Map.of()));
        execution = mock(ExecutionStartUseCase.class);
        when(execution.createRun(any(), isNull())).thenReturn(candidate);
        dispatcher = new BenchmarkDispatcher(jdbc, baskets, runs, repositories, paths, state,
                execution, cancellation, approvals, gates, json);
    }

    @Test
    void staleCompletionCannotCloseRunReopenedForEvidenceRetry() {
        jdbc.update("UPDATE benchmark_run_cases SET status='EVIDENCE_FAILED'");
        JdbcTemplate racing = spy(jdbc);
        doAnswer(call -> {
            // A retry commits after finishRuns selected the completed parent, before its UPDATE.
            jdbc.update("UPDATE benchmark_run_cases SET status='EVIDENCE_PENDING'");
            jdbc.update("UPDATE benchmark_runs SET status='RUNNING', resource_version=resource_version+1");
            return call.callRealMethod();
        }).when(racing).update(contains("SET status='COMPLETED'"), any(Object[].class));
        BenchmarkDispatcher finisher = new BenchmarkDispatcher(racing, baskets, runs, repositories, paths, state,
                execution, cancellation, approvals, gates, new ObjectMapper());

        finisher.tick();

        assertEquals("RUNNING", jdbc.queryForObject("SELECT status FROM benchmark_runs", String.class));
        assertEquals("EVIDENCE_PENDING", jdbc.queryForObject("SELECT status FROM benchmark_run_cases", String.class));
    }

    @Test
    void cancellationDuringCreationNeverDispatchesOrRevivesCase() {
        when(execution.createRun(any(), isNull())).thenAnswer(call -> {
            dispatcher.cancelCase(caseId, null);
            assertEquals("CANCELLED", status());
            return candidate;
        });
        dispatcher.tick();
        assertEquals("CANCELLED", status());
        verify(execution, never()).dispatchStartRun(any());
        verify(cancellation).cancelRun(candidateId, null);
        verify(state, never()).failRun(any(), any(), any());
    }

    @Test
    void cancellationAfterCheckoutCannotBeOverwrittenByPreparationCompletion() {
        doAnswer(call -> { dispatcher.cancelCase(caseId, null); return null; })
                .when(repositories).recordBaseHeadSha(eq(candidateId), eq("code"), any());
        dispatcher.tick();
        assertEquals("CANCELLED", status());
        verify(execution, never()).dispatchStartRun(any());
    }

    @Test
    void cancelledPendingCaseNeverCreatesCandidate() {
        dispatcher.cancelCase(caseId, null);
        dispatcher.tick();
        assertEquals("CANCELLED", status());
        verifyNoInteractions(execution);
    }

    @Test
    void ownedPendingSiblingCancellationsFinishTheirParentOnce() throws Exception {
        UUID siblingCase = UUID.randomUUID();
        jdbc.update("INSERT INTO benchmark_run_cases(id,benchmark_run_id,ordinal,status) VALUES(?,?,2,'PENDING')",
                siblingCase, benchmarkId);
        try (var context = ownedCancellationContext(); var executor = Executors.newFixedThreadPool(2)) {
            var ownedDispatcher = context.getBean(BenchmarkDispatcher.class);
            var ready = new CountDownLatch(2);
            var start = new CountDownLatch(1);
            var first = executor.submit(() -> {
                ready.countDown();
                assertTrue(start.await(5, TimeUnit.SECONDS));
                ownedDispatcher.cancelCase(caseId, null);
                return null;
            });
            var second = executor.submit(() -> {
                ready.countDown();
                assertTrue(start.await(5, TimeUnit.SECONDS));
                ownedDispatcher.cancelCase(siblingCase, null);
                return null;
            });
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
        }

        assertEquals(List.of("CANCELLED", "CANCELLED"), jdbc.queryForList(
                "SELECT status FROM benchmark_run_cases WHERE benchmark_run_id=? ORDER BY ordinal",
                String.class, benchmarkId));
        assertEquals("CANCELLED", jdbc.queryForObject("SELECT status FROM benchmark_runs WHERE id=?",
                String.class, benchmarkId));
        assertEquals(1L, jdbc.queryForObject("SELECT resource_version FROM benchmark_runs WHERE id=?",
                Long.class, benchmarkId));
        verifyNoInteractions(execution, cancellation);
    }

    @Test
    void cancellingLastPendingCaseFinishesParentWithMixedOutcomes() {
        jdbc.update("INSERT INTO benchmark_run_cases(id,benchmark_run_id,ordinal,status) VALUES(?,?,2,'JUDGED')",
                UUID.randomUUID(), benchmarkId);
        jdbc.update("INSERT INTO benchmark_run_cases(id,benchmark_run_id,ordinal,status) VALUES(?,?,3,'FAILED')",
                UUID.randomUUID(), benchmarkId);
        try (var context = ownedCancellationContext()) {
            context.getBean(BenchmarkDispatcher.class).cancelCase(caseId, null);
        }

        assertEquals("CANCELLED", status());
        assertEquals("COMPLETED", jdbc.queryForObject("SELECT status FROM benchmark_runs WHERE id=?",
                String.class, benchmarkId));
    }

    @Test
    void ownedPendingCancellationRejectsACaseWithCandidateHistory() {
        jdbc.update("UPDATE benchmark_run_cases SET candidate_run_uuid=? WHERE id=?", candidateId, caseId);
        try (var context = ownedCancellationContext()) {
            var ownedDispatcher = context.getBean(BenchmarkDispatcher.class);
            assertThrows(ConflictException.class, () -> ownedDispatcher.cancelCase(caseId, null));
        }

        assertEquals("PENDING", status());
        assertEquals("RUNNING", jdbc.queryForObject("SELECT status FROM benchmark_runs WHERE id=?",
                String.class, benchmarkId));
        verifyNoInteractions(execution, cancellation);
    }

    private AnnotationConfigApplicationContext ownedCancellationContext() {
        var context = new AnnotationConfigApplicationContext();
        context.registerBean(RuntimeStartupAdmission.class);
        context.registerBean(PlatformTransactionManager.class, () -> new JdbcTransactionManager(jdbc.getDataSource()));
        context.registerBean(BenchmarkDispatcher.class, () -> dispatcher);
        context.refresh();
        return context;
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void expiredPreparationRecoversExistingCandidateWithoutCreatingAnother(boolean linkSaved) {
        if (linkSaved) jdbc.update("UPDATE benchmark_run_cases SET candidate_run_id=?", candidateId);
        jdbc.update("INSERT INTO runs VALUES(?,?,?)", candidateId, "benchmark/" + caseId, "BENCHMARK");
        lease("PREPARING", Instant.now().minusSeconds(1));
        doAnswer(call -> { candidate.setStatus(RunStatus.RUNNING); return null; })
                .when(execution).dispatchStartRun(candidateId);
        dispatcher.tick();
        dispatcher.tick();
        assertEquals("RUNNING", status());
        assertEquals(candidateId, jdbc.queryForObject("SELECT candidate_run_id FROM benchmark_run_cases", UUID.class));
        verify(execution, never()).createRun(any(), any());
        verify(execution).dispatchStartRun(candidateId);
    }

    @Test
    void livePreparationLeaseIsNotStolen() {
        lease("PREPARING", Instant.now().plusSeconds(600));
        dispatcher.tick();
        assertEquals("PREPARING", status());
        verifyNoInteractions(execution);
    }

    @Test
    void stalePreparationFailureCannotFailCaseOrCandidateOwnedByNewWorker() {
        doAnswer(call -> {
            jdbc.update("UPDATE benchmark_run_cases SET dispatch_token=?, status='RUNNING'", UUID.randomUUID());
            candidate.setStatus(RunStatus.RUNNING);
            throw new IllegalStateException("old worker failed after takeover");
        }).when(repositories).recordBaseHeadSha(eq(candidateId), eq("code"), any());
        dispatcher.tick();
        assertEquals("RUNNING", status());
        verify(state, never()).failRun(any(), any(), any());
    }

    @Test
    void stalePreparationCompletionCannotDispatchAfterLeaseTakeover() {
        doAnswer(call -> {
            jdbc.update("UPDATE benchmark_run_cases SET dispatch_token=?, status='RUNNING'", UUID.randomUUID());
            candidate.setStatus(RunStatus.RUNNING);
            return null;
        }).when(repositories).recordBaseHeadSha(eq(candidateId), eq("code"), any());
        dispatcher.tick();
        assertEquals("RUNNING", status());
        verify(execution, never()).dispatchStartRun(any());
    }

    @Test
    void automaticApprovalIsAppliedOnceAndDispatchesNextStep() {
        active("AUTOMATIC");
        var gate = gate(GateKind.HUMAN_APPROVAL, GateStatus.AWAITING_ASSIGNEE_DECISION);
        when(gates.findByRunIdOrderByOpenedAtDesc(candidateId)).thenReturn(List.of(gate));
        doAnswer(call -> { gate.setClosedAt(Instant.now()); return null; })
                .when(approvals).approveGate(eq(gate.getId()), any(), any());
        dispatcher.tick();
        dispatcher.tick();
        verify(approvals).approveGate(eq(gate.getId()), argThat(command -> command.expectedGateVersion() == 7),
                argThat(user -> "benchmark-system".equals(user.getUsername())));
        verify(approvals).dispatchProcessRunStep(candidateId, 0);
    }

    @Test
    void requiredInputWaitsForHumanThenReturnsToRunningAndEvidence() {
        active("AUTOMATIC");
        var gate = gate(GateKind.HUMAN_INPUT, GateStatus.AWAITING_INPUT);
        when(gates.findByRunIdOrderByOpenedAtDesc(candidateId)).thenReturn(List.of(gate));
        dispatcher.tick();
        assertEquals("ASSISTANCE_REQUIRED", status());
        assertEquals("RUNNING", jdbc.queryForObject("SELECT status FROM benchmark_runs", String.class));
        verifyNoInteractions(approvals);
        gate.setClosedAt(Instant.now());
        candidate.setStatus(RunStatus.RUNNING);
        dispatcher.tick();
        assertEquals("RUNNING", status());
        candidate.setStatus(RunStatus.COMPLETED);
        dispatcher.tick();
        assertEquals("EVIDENCE_PENDING", status());
        verifyNoInteractions(approvals);
    }

    @Test
    void manualModeDoesNotApproveOrGenerateInput() {
        active("MANUAL");
        dispatcher.tick();
        assertEquals("RUNNING", status());
        verifyNoInteractions(approvals, gates);
    }

    @Test
    void automaticClarificationAssistanceFollowsCurrentGateAndContinuesAfterAnswer() {
        active("AUTOMATIC");
        candidate.setLaunchSource(RunLaunchSource.BENCHMARK);
        var policy = new BenchGatePolicyService(jdbc);
        var human = User.builder().id(UUID.randomUUID()).username("operator").enabled(true).build();
        var first = gate(GateKind.AI_CLARIFICATION, GateStatus.AWAITING_INPUT);
        var second = gate(GateKind.AI_CLARIFICATION, GateStatus.AWAITING_INPUT);
        jdbc.update("INSERT INTO gate_instances(id) VALUES(?)", first.getId());
        when(gates.findByRunIdOrderByOpenedAtDesc(candidateId)).thenReturn(List.of(first));
        assertFalse(policy.isClarificationAllowed(BenchmarkGateContext.fromRun(candidate), first.getId(), human));

        dispatcher.tick();
        assertEquals("ASSISTANCE_REQUIRED", status());
        assertTrue(policy.isClarificationAllowed(BenchmarkGateContext.fromRun(candidate), first.getId(), human));
        assertFalse(policy.isClarificationAllowed(BenchmarkGateContext.fromRun(candidate), first.getId(), BenchGatePolicyService.benchmarkSystemUser()));

        first.setClosedAt(Instant.now());
        jdbc.update("UPDATE gate_instances SET closed_at=now() WHERE id=?", first.getId());
        jdbc.update("INSERT INTO gate_instances(id) VALUES(?)", second.getId());
        when(gates.findByRunIdOrderByOpenedAtDesc(candidateId)).thenReturn(List.of(second, first));
        assertFalse(policy.isClarificationAllowed(BenchmarkGateContext.fromRun(candidate), second.getId(), human));
        dispatcher.tick();
        assertEquals("ASSISTANCE_REQUIRED", status());
        assertFalse(policy.isClarificationAllowed(BenchmarkGateContext.fromRun(candidate), first.getId(), human));
        assertTrue(policy.isClarificationAllowed(BenchmarkGateContext.fromRun(candidate), second.getId(), human));

        second.setClosedAt(Instant.now());
        jdbc.update("UPDATE gate_instances SET closed_at=now() WHERE id=?", second.getId());
        candidate.setStatus(RunStatus.QUEUED);
        dispatcher.tick();
        assertEquals("RUNNING", status());
        assertFalse(policy.isClarificationAllowed(BenchmarkGateContext.fromRun(candidate), second.getId(), human));

        candidate.setStatus(RunStatus.COMPLETED);
        dispatcher.tick();
        assertEquals("EVIDENCE_PENDING", status());
        verifyNoInteractions(approvals);
    }

    @Test
    void manualClarificationAllowsHumanImmediatelyAndCancellationRevokesIt() {
        active("MANUAL");
        candidate.setLaunchSource(RunLaunchSource.BENCHMARK);
        var policy = new BenchGatePolicyService(jdbc);
        var human = User.builder().id(UUID.randomUUID()).username("operator").enabled(true).build();
        var clarification = gate(GateKind.AI_CLARIFICATION, GateStatus.AWAITING_INPUT);
        assertTrue(policy.isClarificationAllowed(BenchmarkGateContext.fromRun(candidate), clarification.getId(), human));
        assertFalse(policy.isClarificationAllowed(BenchmarkGateContext.fromRun(candidate), clarification.getId(), BenchGatePolicyService.benchmarkSystemUser()));
        dispatcher.tick();
        assertEquals("RUNNING", status());
        verifyNoInteractions(approvals, gates);

        doAnswer(call -> {
            candidate.setStatus(RunStatus.CANCELLED);
            return null;
        }).when(cancellation).cancelRun(candidateId, human);
        dispatcher.cancelCase(caseId, human);
        dispatcher.tick();
        assertEquals("CANCELLED", status());
        assertFalse(policy.isClarificationAllowed(BenchmarkGateContext.fromRun(candidate), clarification.getId(), human));
        verify(cancellation).cancelRun(candidateId, human);
    }

    private GateInstanceEntity gate(GateKind kind, GateStatus status) {
        return GateInstanceEntity.builder().id(UUID.randomUUID()).runId(candidateId)
                .gateKind(kind).status(status).resourceVersion(7).build();
    }

    private void active(String mode) {
        jdbc.update("UPDATE benchmark_runs SET gate_mode=?", mode);
        jdbc.update("UPDATE benchmark_run_cases SET status='RUNNING', candidate_run_id=?", candidateId);
        candidate.setStatus(RunStatus.WAITING_GATE);
    }

    private void lease(String status, Instant until) {
        jdbc.update("UPDATE benchmark_run_cases SET status=?, dispatch_token=?, dispatch_lease_until=?",
                status, UUID.randomUUID(), Timestamp.from(until));
    }

    private String status() {
        return jdbc.queryForObject("SELECT status FROM benchmark_run_cases WHERE id=?", String.class, caseId);
    }
    private static String git(Path dir, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of("git", "-C", dir.toString()));
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).trim();
        assertEquals(0, process.waitFor(), output);
        return output;
    }
}
