package ru.hgd.sdlc.benchmark;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogFiles;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogLookup;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogReader;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogService;
import ru.hgd.sdlc.application.benchmark.BenchmarkLocalJudgeLogReader;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Entry;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.project.port.in.ProjectAccess;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
@Import(RuntimeIntegrationTestConfig.class)
class BenchmarkAuthorizationIntegrationTest extends RuntimeIntegrationTestBase {
    @Autowired WorkerRegistrationSession worker;
    UUID basket, definition, run, caseId, evaluation, recommendation;
    Path caseRoot;
    UUID projectId;
    UUID configuratorId;
    String admin, member, outsider, configurator;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        Project project = createProject("https://example.invalid/repository.git");
        projectId = project.getId();
        admin = loginAsAdmin();
        String name = "benchmark-member-" + UUID.randomUUID();
        createTeamUser(name, "test-password", TeamRole.QA, project.getTeamId());
        member = login(name, "test-password");
        var otherTeam = createTeam("benchmark-other-" + UUID.randomUUID());
        name = "benchmark-outsider-" + UUID.randomUUID();
        createTeamUser(name, "test-password", TeamRole.QA, otherTeam.getId());
        outsider = login(name, "test-password");
        name = "benchmark-configurator-" + UUID.randomUUID();
        var user = createTeamUser(name, "test-password", TeamRole.QA, otherTeam.getId());
        user.setGlobalRole(GlobalRole.FLOW_CONFIGURATOR);
        user.setRoles(Set.of(Role.FLOW_CONFIGURATOR, Role.QA));
        userRepository.save(user);
        configuratorId = user.getId();
        configurator = login(name, "test-password");
        basket = UUID.randomUUID(); definition = UUID.randomUUID(); run = UUID.randomUUID();
        caseId = UUID.randomUUID(); evaluation = UUID.randomUUID(); recommendation = UUID.randomUUID();
        UUID config = UUID.randomUUID(), snapshot = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO benchmark_baskets(id,project_id,reference_flow,repository_aliases_json,created_by,created_at,updated_at) VALUES(?,?,'reference@1','[\"code\"]','test',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)", basket, project.getId());
        jdbcTemplate.update("INSERT INTO benchmarks(id,project_id,basket_id,config_json,created_by,created_at,updated_at) VALUES(?,?,?,'{}','test',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)", definition, project.getId(), basket);
        jdbcTemplate.update("""
                INSERT INTO benchmark_runs(id,project_id,basket_id,benchmark_id,reference_flow,challenger_flow,
                    comparison_mode,gate_mode,status,config_json,created_by,created_at)
                VALUES(?,?,?,?,'reference@1','candidate@1','FINAL','AUTOMATIC','RUNNING','{}','test',CURRENT_TIMESTAMP)
                """, run, project.getId(), basket, definition);
        jdbcTemplate.update("""
                INSERT INTO benchmark_run_cases(id,benchmark_run_id,ordinal,source_run_uuid,source_manifest_json,
                    feature_request,status,availability_status,worker_id) VALUES(?,?,1,?,'{}','secret feature','PENDING','HEALTHY',?)
                """, caseId, run, UUID.randomUUID(), worker.identity().workerId());
        jdbcTemplate.update("""
                INSERT INTO benchmark_judge_configs(id,benchmark_run_id,name,model,instruction,skills_json,subagents_json,
                    schema_json,schema_hash,created_at) VALUES(?,?,'judge','model','instruction','[]','[]','{}','hash',CURRENT_TIMESTAMP)
                """, config, run);
        jdbcTemplate.update("UPDATE benchmark_runs SET judge_config_id=? WHERE id=?", config, run);
        jdbcTemplate.update("""
                INSERT INTO benchmark_evaluations(id,run_case_id,judge_config_id,attempt_no,status,schema_hash,model,
                    instruction_hash,skills_json,subagents_json,created_at)
                VALUES(?,?,?,1,'VALID','hash','model','hash','[]','[]',CURRENT_TIMESTAMP)
                """, evaluation, caseId, config);
        caseRoot = Path.of(worker.workspaceRoot()).resolve("benchmark-evidence").resolve(run.toString()).resolve("case-1");
        Files.createDirectories(caseRoot.resolve("judge"));
        Files.writeString(caseRoot.resolve("judge/attempt-1.stdout.log"), "private judge log\n");
        jdbcTemplate.update("INSERT INTO benchmark_case_evidence(id,run_case_id,root_path,manifest_json,manifest_sha256,created_at) VALUES(?,?,?,'{}','hash',CURRENT_TIMESTAMP)", UUID.randomUUID(), caseId, caseRoot.toString());
        jdbcTemplate.update("INSERT INTO benchmark_comparison_snapshots(id,benchmark_run_id,version_no,schema_hash,evaluation_ids_json,summary_json,created_at) VALUES(?,?,1,'hash','[]','{}',CURRENT_TIMESTAMP)", snapshot, run);
        jdbcTemplate.update("INSERT INTO benchmark_recommendations(id,benchmark_run_id,comparison_snapshot_id,recommended_flow,reason,created_at) VALUES(?,?,?,'candidate@1','better',CURRENT_TIMESTAMP)", recommendation, run, snapshot);
    }

    @ParameterizedTest
    @ValueSource(strings = {"run", "report", "case", "log", "cancel", "retry", "decision", "deleteRun", "deleteDefinition"})
    void teamMemberAndOtherTeamCannotReadOrMutateBenchmarks(String endpoint) throws Exception {
        var before = snapshot();
        for (String token : List.of(member, outsider)) {
            mockMvc.perform(request(endpoint, run, caseId, evaluation, recommendation)
                    .header("Authorization", "Bearer " + token)).andExpect(status().isForbidden());
            assertEquals(before, snapshot(), endpoint + " must have no side effects");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"case", "log", "cancel", "retry", "decision"})
    void identifiersFromAnotherBenchmarkCannotBeSubstituted(String endpoint) throws Exception {
        UUID otherRun = UUID.randomUUID(), otherCase = UUID.randomUUID(), otherEvaluation = UUID.randomUUID();
        UUID otherRecommendation = UUID.randomUUID(), otherSnapshot = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO benchmark_runs(id,project_id,basket_id,benchmark_id,reference_flow,challenger_flow,
                    comparison_mode,gate_mode,status,config_json,created_by,created_at)
                SELECT ?,project_id,basket_id,benchmark_id,reference_flow,challenger_flow,comparison_mode,gate_mode,
                    status,config_json,created_by,created_at FROM benchmark_runs WHERE id=?
                """, otherRun, run);
        jdbcTemplate.update("INSERT INTO benchmark_run_cases(id,benchmark_run_id,ordinal,source_run_uuid,source_manifest_json,feature_request,status,availability_status,worker_id) VALUES(?,?,1,?,'{}','other','PENDING','HEALTHY',?)", otherCase, otherRun, UUID.randomUUID(), worker.identity().workerId());
        jdbcTemplate.update("""
                INSERT INTO benchmark_evaluations(id,run_case_id,judge_config_id,attempt_no,status,schema_hash,model,instruction_hash,skills_json,subagents_json,created_at)
                SELECT ?,?,judge_config_id,1,status,schema_hash,model,instruction_hash,skills_json,subagents_json,created_at FROM benchmark_evaluations WHERE id=?
                """, otherEvaluation, otherCase, evaluation);
        jdbcTemplate.update("INSERT INTO benchmark_comparison_snapshots(id,benchmark_run_id,version_no,schema_hash,evaluation_ids_json,summary_json,created_at) VALUES(?,?,1,'hash','[]','{}',CURRENT_TIMESTAMP)", otherSnapshot, otherRun);
        jdbcTemplate.update("INSERT INTO benchmark_recommendations(id,benchmark_run_id,comparison_snapshot_id,reason,created_at) VALUES(?,?,?,'other',CURRENT_TIMESTAMP)", otherRecommendation, otherRun, otherSnapshot);
        var before = snapshot();
        mockMvc.perform(request(endpoint, run, endpoint.equals("log") ? caseId : otherCase, otherEvaluation, otherRecommendation)
                .header("Authorization", "Bearer " + admin)).andExpect(status().isNotFound());
        assertEquals(before, snapshot());
    }

    @Test
    void unauthenticatedRequestsCannotReadOrMutateBenchmarks() throws Exception {
        var before = snapshot();
        for (String endpoint : List.of("report", "log", "cancel", "retry", "decision", "deleteRun")) {
            mockMvc.perform(request(endpoint, run, caseId, evaluation, recommendation))
                    .andExpect(status().isUnauthorized());
        }
        assertEquals(before, snapshot());
    }

    @Test
    void platformOperatorsCanReadAnotherTeamsProjectAccordingToGlobalRolePolicy() throws Exception {
        for (String token : List.of(admin, configurator)) {
            mockMvc.perform(request("report", run, caseId, evaluation, recommendation).header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.run.id").value(run.toString()));
            mockMvc.perform(request("log", run, caseId, evaluation, recommendation).header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.content").value("private judge log\n"));
        }
    }

    @Test
    void registryAllowsPlatformOperatorsAndReturnsOnlySummaryFields() throws Exception {
        for (String token : List.of(member, outsider)) {
            mockMvc.perform(get("/api/benchmark/benchmarks/registry").header("Authorization", "Bearer " + token))
                    .andExpect(status().isForbidden());
        }
        for (String token : List.of(admin, configurator)) {
            mockMvc.perform(get("/api/benchmark/benchmarks/registry").header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.benchmarks[?(@.id == '" + definition + "')].runCount")
                            .value(org.hamcrest.Matchers.hasItem(1)))
                    .andExpect(jsonPath("$.data.benchmarks[?(@.id == '" + definition + "')].runCaseCount")
                            .value(org.hamcrest.Matchers.hasItem(1)))
                    .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("secret feature"))));
        }
    }

    @Test
    void authorizedMutationsActuallyReachTheServices() throws Exception {
        mockMvc.perform(request("cancel", run, caseId, evaluation, recommendation).header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk());
        assertEquals("CANCELLED", jdbcTemplate.queryForObject("SELECT status FROM benchmark_run_cases WHERE id=?", String.class, caseId));
        mockMvc.perform(request("decision", run, caseId, evaluation, recommendation).header("Authorization", "Bearer " + configurator))
                .andExpect(status().isOk());
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM benchmark_user_decisions", Integer.class));
        mockMvc.perform(request("deleteRun", run, caseId, evaluation, recommendation).header("Authorization", "Bearer " + admin))
                .andExpect(status().isNoContent());
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM benchmark_runs", Integer.class));
    }

    @Test
    void archivedProjectRejectsLaunchAndKeepsExistingBenchmarkRuns() throws Exception {
        var projectId = jdbcTemplate.queryForObject("SELECT project_id FROM benchmarks WHERE id=?", UUID.class, definition);
        jdbcTemplate.update("UPDATE projects SET status='ARCHIVED' WHERE id=?", projectId);
        var before = snapshot();

        mockMvc.perform(post("/api/benchmark/benchmarks/" + definition + "/runs")
                        .header("Authorization", "Bearer " + admin)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"resourceVersion\":0,\"basketVersion\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.message").value("Project is archived and cannot be launched: " + projectId));

        assertEquals(before, snapshot());
    }

    @Test
    void basketCopyReplaysTheAcceptedSnapshotButChecksTheCurrentPlatformRole() throws Exception {
        String path = "/api/benchmark/baskets/" + basket + "/copy";
        String key = UUID.randomUUID().toString();
        var first = mockMvc.perform(post(path).header("Authorization", "Bearer " + configurator)
                        .header("Idempotency-Key", key))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        var replay = mockMvc.perform(post(path).header("Authorization", "Bearer " + configurator)
                        .header("Idempotency-Key", key))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        assertEquals(objectMapper.readTree(first).path("data"), objectMapper.readTree(replay).path("data"));
        assertEquals(2, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM benchmark_baskets", Integer.class));
        assertEquals(configuratorId, jdbcTemplate.queryForObject(
                "SELECT actor_user_id FROM idempotency_keys WHERE idempotency_key=?", UUID.class, key));
        assertEquals(201, jdbcTemplate.queryForObject(
                "SELECT response_status FROM idempotency_keys WHERE idempotency_key=?", Integer.class, key));

        jdbcTemplate.update("UPDATE idempotency_keys SET actor_user_id=NULL,response_status=NULL WHERE idempotency_key=?", key);
        mockMvc.perform(post(path).header("Authorization", "Bearer " + configurator).header("Idempotency-Key", key))
                .andExpect(status().isCreated());

        User user = userRepository.findById(configuratorId).orElseThrow();
        user.setGlobalRole(null);
        user.setRole(Role.QA);
        user.setRoles(Set.of(Role.QA));
        userRepository.save(user);
        mockMvc.perform(post(path).header("Authorization", "Bearer " + configurator).header("Idempotency-Key", key))
                .andExpect(status().isForbidden());
        assertEquals(2, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM benchmark_baskets", Integer.class));
    }

    @Test
    void usesCaseOwnerAndChecksIncarnationAfterSourcePurge() throws Exception {
        assertNull(jdbcTemplate.queryForObject("SELECT source_run_id FROM benchmark_run_cases WHERE id=?", UUID.class, caseId));
        Files.writeString(caseRoot.resolve("judge/attempt-1.stderr.log"), "still on the case volume");
        var owner = worker.identity();
        var beans = new StaticListableBeanFactory();
        var registry = mock(WorkerRegistryRepository.class);
        var session = mock(WorkerRegistrationSession.class);
        var auth = mock(ProjectAccess.class);
        var actor = mock(User.class);
        var remote = mock(BenchmarkJudgeLogReader.class);
        beans.addBean("remoteOwner", remote);
        when(session.identity()).thenReturn(owner);
        when(session.canAccessOwnedWorkspace()).thenReturn(true);
        var registration = new Registration(owner, URI.create("http://worker.invalid"), worker.workspaceRoot(), "local", 1);
        when(registry.findByWorkerId(owner.workerId())).thenReturn(Optional.of(
                new Entry(registration, State.READY, Instant.now(), 0, false, null)));
        var lookup = new BenchmarkJudgeLogLookup(jdbcTemplate, auth);
        var local = new BenchmarkJudgeLogFiles(lookup, session, registry);
        var service = new BenchmarkJudgeLogService(lookup, beans.getBeanProvider(BenchmarkJudgeLogReader.class),
                beans.getBeanProvider(BenchmarkLocalJudgeLogReader.class));

        service.read(run, caseId, evaluation, "stderr", 0, "Bearer provided");
        verify(remote).readLog(owner.workerId(), run, caseId, evaluation, "stderr", 0, "Bearer provided");
        var location = lookup.locateAuthorized(run, caseId, evaluation, "stderr", 0, actor);
        verify(auth).requireProjectView(projectId, actor);
        assertEquals("still on the case volume", local.readOwned(run, location, owner, "stderr", 0).content());
        assertThrows(RunWorkerUnavailableException.class, () -> local.readOwned(run, location,
                new Identity(owner.workerId(), UUID.randomUUID()), "stderr", 0));

        when(registry.findByWorkerId(owner.workerId())).thenReturn(Optional.of(
                new Entry(registration, State.DRAINING, Instant.now(), 0, false, null)));
        assertEquals("still on the case volume", local.readOwned(run, location, owner, "stderr", 0).content());

        var noRemote = new StaticListableBeanFactory();
        var apiWithoutTransport = new BenchmarkJudgeLogService(lookup,
                noRemote.getBeanProvider(BenchmarkJudgeLogReader.class),
                noRemote.getBeanProvider(BenchmarkLocalJudgeLogReader.class));
        assertThrows(RunWorkerUnavailableException.class,
                () -> apiWithoutTransport.read(run, caseId, evaluation, "stderr", 0));

        jdbcTemplate.update("UPDATE benchmark_case_evidence SET root_path=? WHERE run_case_id=?", worker.workspaceRoot(), caseId);
        var redirected = lookup.locateAuthorized(run, caseId, evaluation, "stderr", 0, actor);
        assertThrows(ValidationException.class, () -> local.readOwned(run, redirected, owner, "stderr", 0));
    }

    @Autowired BenchmarkJudgeLogService judgeLogs;

    @Test
    void readsOnlyTheRequestedEvaluationLogInBoundedChunks() throws Exception {
        jdbcTemplate.update("UPDATE benchmark_evaluations SET attempt_no=2,status='RUNNING' WHERE id=?", evaluation);
        Files.writeString(caseRoot.resolve("judge/attempt-2.stdout.log"), "first\nsecond\n");
        Files.writeString(caseRoot.resolve("judge/attempt-2.stderr.log"), "warning\n");
        var first = judgeLogs.read(run, caseId, evaluation, "stdout", 0);
        assertEquals("first\nsecond\n", first.content());
        assertEquals(13, first.offset());
        assertTrue(first.running());
        assertEquals("", judgeLogs.read(run, caseId, evaluation, "stdout", first.offset()).content());
        assertEquals("warning\n", judgeLogs.read(run, caseId, evaluation, "stderr", 0).content());
        assertThrows(NotFoundException.class, () -> judgeLogs.read(UUID.randomUUID(), caseId, evaluation, "stdout", 0));
        assertThrows(ValidationException.class, () -> judgeLogs.read(run, caseId, evaluation, "prompt", 0));
        assertThrows(ValidationException.class, () -> judgeLogs.read(run, caseId, evaluation, "stdout", -1));
    }

    private MockHttpServletRequestBuilder request(String endpoint, UUID runId, UUID caseUuid, UUID evaluationId, UUID recommendationId) {
        String path = "/api/benchmark/runs/" + runId;
        return switch (endpoint) {
            case "run" -> get(path);
            case "report" -> get(path + "/report");
            case "case" -> get(path + "/cases/" + caseUuid);
            case "log" -> get(path + "/cases/" + caseUuid + "/evaluations/" + evaluationId + "/log");
            case "cancel" -> post(path + "/cases/" + caseUuid + "/cancel");
            case "retry" -> post(path + "/cases/" + caseUuid + "/judge/retry");
            case "decision" -> post(path + "/recommendations/" + recommendationId + "/decisions")
                    .contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"RECOMMEND\"}");
            case "deleteRun" -> delete(path);
            case "deleteDefinition" -> delete("/api/benchmark/benchmarks/" + definition);
            default -> throw new IllegalArgumentException(endpoint);
        };
    }

    private List<List<Map<String, Object>>> snapshot() {
        return List.of("benchmark_runs", "benchmark_run_cases", "benchmark_evaluations", "benchmark_user_decisions",
                "benchmarks", "benchmark_case_evidence", "benchmark_recommendations")
                .stream().map(table -> jdbcTemplate.queryForList("SELECT * FROM " + table + " ORDER BY id")).toList();
    }
}
