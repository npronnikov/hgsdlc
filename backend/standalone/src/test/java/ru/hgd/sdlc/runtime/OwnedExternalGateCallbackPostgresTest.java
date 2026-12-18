package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.persistence.externalgate.ExternalGateDispatchRecoveryRepositoryImpl;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.RunNodeTransitionTxService;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceRootProvider;
import ru.hgd.sdlc.application.execution.service.OwnedGateInputState;
import ru.hgd.sdlc.application.execution.service.OwnedGateStopFinalization;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopFinalizer;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository;
import ru.hgd.sdlc.application.execution.RunRecoveryTxService;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.support.RevisitCheckpoint;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService.PreparedRevisit;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService.RevisitSelection;
import ru.hgd.sdlc.application.execution.support.RunGitCommandRunner;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ExternalGateHttpRequest;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ExternalGateHttpResponse;
import ru.hgd.sdlc.application.externalgate.port.ExternalHttpTransportPort;
import ru.hgd.sdlc.application.externalgate.port.ExternalHttpTransportPort.ExternalGateTransportException;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateCallbackService;
import ru.hgd.sdlc.application.externalgate.port.out.OwnedExternalGateCallbackRepository;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateCallbackResolver;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateWork;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateWorker;
import ru.hgd.sdlc.application.externalgate.port.out.SecretStorePort;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateCallbackTokenService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateDispatchRecovery;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateDispatchRetry;
import ru.hgd.sdlc.application.externalgate.service.ExternalAdapterRuntimeAccess;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateTerminalDecisionService;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateCompletionTxService;
import ru.hgd.sdlc.bootstrap.ApiApplication;
import ru.hgd.sdlc.bootstrap.ProcessExecutionConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase;
import ru.hgd.sdlc.bootstrap.WorkerWorkspaceFilesystemConfiguration;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
@ActiveProfiles("test")
@SpringBootTest(classes = ApiApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
        "hgsdlc.application.role=api", "hgsdlc.scheduler.enabled=false",
        "hgsdlc.worker.execution-profile-key=external-gate-test"
})
class OwnedExternalGateCallbackPostgresTest {
    @Container static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        WorkerSchemaTestDatabase.migrate(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", DATABASE::getUsername);
        registry.add("spring.datasource.password", DATABASE::getPassword);
    }

    @Autowired MockMvc mvc;
    @Autowired TestRestTemplate http;
    @Autowired ApplicationContext context;
    @Autowired JdbcTemplate jdbc;
    @Autowired AuditTxService audit;
    @Autowired PlatformTransactionManager transactions;
    @Autowired RunWorkerQueueRepository queue;
    @Autowired ExternalGateCallbackService callbacks;
    @SpyBean OwnedExternalGateCallbackRepository callbackStore;
    @Autowired OwnedGateInputRepository gateInputs;
    @Autowired ExternalGateDispatchRetry dispatchRetry;
    @SpyBean RunWakeUseCase wake;
    @SpyBean ExecutionRunRepository runs;
    @MockBean SecretStorePort secrets;
    @MockBean ExternalHttpTransportPort transport;

    @TempDir Path workerWorkspace;
    private AnnotationConfigApplicationContext workerServices;
    private ExternalGateDispatchRecovery recovery;
    private OwnedGateStopFinalization stopTransitions;
    private RunRecoveryTxService runRecovery;
    private OwnedExternalGateCompletionTxService completionTransactions;
    private RevisitWorkspaceService workspace;

    private final UUID runId = UUID.randomUUID();
    private final UUID attemptId = UUID.randomUUID();
    private final UUID gateId = UUID.randomUUID();
    private final UUID workerIncarnation = UUID.randomUUID();
    private final String workerId = "external-gate-" + UUID.randomUUID();
    private final String adapterId = "jenkins@" + UUID.randomUUID();
    private String callbackToken;
    private static final String FLOW = """
            {"failure_node_id":"failed","nodes":[
                {"id":"gate","node_kind":"external_gate","on_success":{"transition":"done"},
                    "on_timeout":{"transition":"failed"}},
                {"id":"done","node_kind":"terminal"},
                {"id":"failed","node_kind":"terminal"}
            ]}
            """;

    @BeforeEach
    void seedWaitingGateOnAnOfflineOwner() {
        // The API commits callbacks while the test controls when the addressed owner processes them.
        // Keep the worker's real transaction services in a separate context sharing the disposable database.
        workerServices = new AnnotationConfigApplicationContext();
        workerServices.setParent(context);
        workerServices.registerBean(WorkspaceRootProvider.class, () -> () -> workerWorkspace.toString(),
                definition -> definition.setPrimary(true));
        workerServices.getBeanFactory().addBeanPostProcessor(new BeanPostProcessor() {
            @Override
            public Object postProcessBeforeInitialization(Object bean, String beanName) {
                if (bean instanceof OwnedExternalGateCompletionTxService || bean instanceof RevisitWorkspaceService) {
                    // Fault injection belongs inside the transactional proxy boundary.
                    return spy(bean);
                }
                return bean;
            }
        });
        workerServices.register(ExternalGateWorkerServicesFixture.class);
        workerServices.refresh();
        recovery = workerServices.getBean(ExternalGateDispatchRecovery.class);
        stopTransitions = workerServices.getBean(OwnedGateStopFinalization.class);
        runRecovery = workerServices.getBean(RunRecoveryTxService.class);
        completionTransactions = workerServices.getBean(OwnedExternalGateCompletionTxService.class);
        workspace = workerServices.getBean(RevisitWorkspaceService.class);

        var teamId = UUID.randomUUID();
        var providerId = UUID.randomUUID();
        var projectId = UUID.randomUUID();
        var bindingId = UUID.randomUUID();
        jdbc.update("INSERT INTO teams(id,name,status,created_at,updated_at) VALUES (?,?,'ACTIVE',now(),now())",
                teamId, "Gate team " + teamId);
        jdbc.update("INSERT INTO scm_providers(id,name,scm_provider,created_at,updated_at) VALUES (?,?,'GITHUB',now(),now())",
                providerId, "Gate SCM " + providerId);
        jdbc.update("""
                INSERT INTO projects(id,name,status,team_id,scm_provider_id,created_at,updated_at)
                VALUES (?,?,'ACTIVE',?,?,now(),now())
                """, projectId, "Gate project " + projectId, teamId, providerId);
        jdbc.update("""
                INSERT INTO run_workers(worker_id,incarnation_id,state,last_heartbeat_at,capacity,endpoint_uri,
                    execution_profile_key,workspace_root)
                VALUES (?,?,'UNREACHABLE',now(),1,'http://worker.invalid:8080','external-gate-test',?)
                """, workerId, workerIncarnation, workerWorkspace.toString());
        jdbc.update("""
                INSERT INTO runs(id,project_id,target_branch,flow_canonical_name,flow_snapshot_json,status,
                    current_node_id,feature_request,created_by,created_at,work_branch,gate_mode,launch_source,worker_id)
                VALUES (?,?,'main','test@1',?,'WAITING_EXTERNAL_GATE','gate','test','actor',now(),?,
                    'REQUIRE_ALL_GATES','RUN_CONSOLE',?)
                """, runId, projectId, FLOW, "gate-" + runId, workerId);
        jdbc.update("""
                INSERT INTO node_executions(id,run_id,node_id,node_kind,attempt_no,status,started_at,current_line)
                VALUES (?,?,'gate','external_gate',1,'WAITING_EXTERNAL_GATE',now(),true)
                """, attemptId, runId);
        when(secrets.resolve("unused")).thenReturn("test-jenkins-secret".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var issued = new ExternalGateCallbackTokenService().issue();
        callbackToken = "Bearer " + issued.plaintext();
        var yaml = "connection:\n  baseUrl: https://jenkins.example.test\n  username: test\njob:\n  path: test\n";
        jdbc.update("""
                INSERT INTO external_adapter_config(id,project_id,provider_type,display_name,status,completion_mode,
                    completion_timeout_seconds,callback_token_hash,callback_token_issued_at,config_yaml,config_sha256,
                    secret_ref,created_at,updated_at)
                VALUES (?,?,'jenkins','Test Jenkins','ACTIVE','CALLBACK',600,?,now(),?,'x','unused',now(),now())
                """, adapterId, projectId, issued.hash(), yaml);
        jdbc.update("""
                INSERT INTO run_external_gate_binding(id,run_id,node_id,adapter_id,config_yaml,config_sha256,
                    binding_source,bound_at,completion_mode,completion_timeout_seconds)
                VALUES (?,?,'gate',?,?,'x','AUTO_SINGLE',now(),'CALLBACK',600)
                """, bindingId, runId, adapterId, yaml);
        jdbc.update("""
                INSERT INTO external_gate_execution(id,run_id,node_execution_id,node_id,binding_id,adapter_id,
                    provider_type,completion_mode,status,deadline_at,started_at,updated_at)
                VALUES (?,?,?,'gate',?,?,'jenkins','CALLBACK','WAITING',now()+interval '10 minutes',now(),now())
                """, gateId, runId, attemptId, bindingId, adapterId);
    }

    @AfterEach
    void closeWorkerServices() {
        if (workerServices != null) {
            workerServices.close();
        }
    }

    @Test
    void callbackCommitsWhileOwnerIsOfflineAndLeavesRunWaiting() throws Exception {
        assertThat(context.getBeansOfType(OwnedExternalGateCallbackResolver.class)).isEmpty();
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM external_gate_execution g JOIN external_gate_exchange e
                      ON e.id=g.terminal_exchange_id WHERE g.id=? AND g.callback_result_json IS NOT NULL
                    """, Integer.class, gateId)).isEqualTo(1);
            return call.callRealMethod();
        }).when(wake).wakeAfterCommit(runId);
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set(HttpHeaders.AUTHORIZATION, callbackToken);
        headers.set("X-HGSDLC-Event-Id", "first");
        var response = http.exchange("/api/external-gates/callback/{runId}/{gateId}", HttpMethod.POST,
                new HttpEntity<>("{\"status\":\"success\",\"details\":{\"tests\":5}}", headers), JsonNode.class, runId, gateId);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(response.getBody().at("/data/result").asText()).isEqualTo("accepted");

        verify(wake).wakeAfterCommit(runId);
        assertThat(context.containsBean("externalGateResolutionService")).isFalse();
        assertThat(jdbc.queryForObject("SELECT status FROM runs WHERE id=?", String.class, runId))
                .isEqualTo("WAITING_EXTERNAL_GATE");
        assertThat(jdbc.queryForObject("""
                SELECT cast(callback_result_json AS jsonb)->>'schema_version'
                FROM external_gate_execution WHERE id=?
                """, String.class, gateId)).isEqualTo("1");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM external_gate_execution g JOIN external_gate_exchange e ON e.id=g.terminal_exchange_id
                WHERE g.id=? AND e.dedupe_key='first' AND e.observation='TERMINAL'
                """, Integer.class, gateId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM external_gate_callback WHERE run_id=? AND execution_id=? AND dedupe_key='first'
                  AND status='success' AND cast(details_json AS jsonb)->>'tests'='5'
                """, Integer.class, runId, gateId)).isEqualTo(1);
    }

    @Test
    void replacementAppliesTheAcceptedCallbackExactlyOnceAfterItsDeadline() throws Exception {
        mvc.perform(post("/api/external-gates/callback/{providerType}", "jenkins")
                .header("Authorization", callbackToken).header("X-HGSDLC-Event-Id", "first")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"gate_id\":\"" + gateId + "\",\"result\":\"SUCCESS\"}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.result").value("accepted"));
        // A v1 callback written before poll provenance was introduced carries no source field.
        jdbc.update("""
                UPDATE external_gate_execution SET callback_result_json=(cast(callback_result_json AS jsonb)-'source')::text,
                    deadline_at=now()-interval '1 second' WHERE id=?
                """, gateId);
        mvc.perform(post("/api/external-gates/callback/{providerType}", "jenkins")
                .header("Authorization", callbackToken).header("X-HGSDLC-Event-Id", "first")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"gate_id\":\"" + gateId + "\",\"result\":\"SUCCESS\"}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.result").value("duplicate"));
        mvc.perform(post("/api/external-gates/callback/{providerType}", "jenkins")
                .header("Authorization", callbackToken).header("X-HGSDLC-Event-Id", "late")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"gate_id\":\"" + gateId + "\",\"result\":\"FAILURE\"}"))
                .andExpect(status().isGone());

        var replacement = new Identity(workerId, UUID.randomUUID());
        jdbc.update("UPDATE run_workers SET incarnation_id=?,state='READY' WHERE worker_id=?",
                replacement.incarnationId(), workerId);
        assertThat(queue.findDispatchable(new Identity(workerId, workerIncarnation), runId)).isEmpty();
        assertThat(queue.findDispatchable(new Identity("other-worker", UUID.randomUUID()), runId)).isEmpty();
        var ownerCallbacks = newOwnerResolver();
        var work = queue.findDispatchable(replacement, runId).orElseThrow().fence();
        assertThat(queue.findDueOwned(workerId, null, 10)).extracting(RunWorkerQueueRepository.DueRun::runId)
                .contains(runId);
        int exchangeCount = jdbc.queryForObject("SELECT count(*) FROM external_gate_exchange WHERE execution_id=?",
                Integer.class, gateId);
        UUID acceptedExchange = jdbc.queryForObject("SELECT terminal_exchange_id FROM external_gate_execution WHERE id=?",
                UUID.class, gateId);
        try (var worker = workerContext()) {
            worker.getBean(OwnedExternalGateWorker.class).poll(work);
        }
        verify(transport, never()).execute(any(), any());
        assertThat(jdbc.queryForObject("SELECT terminal_exchange_id FROM external_gate_execution WHERE id=?",
                UUID.class, gateId)).isEqualTo(acceptedExchange);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM external_gate_exchange WHERE execution_id=?",
                Integer.class, gateId)).isEqualTo(exchangeCount);
        // Simulate exit after the previous incarnation claimed the durable callback but before advancing the Run.
        jdbc.update("UPDATE external_gate_execution SET status='RESOLVING' WHERE id=?", gateId);
        ownerCallbacks.apply(new ru.hgd.sdlc.application.execution.RunWork(runId, workerId, workerIncarnation,
                work.resourceVersion(), work.nodeId(), work.attemptId()));
        assertThat(jdbc.queryForObject("SELECT status FROM runs WHERE id=?", String.class, runId))
                .isEqualTo("WAITING_EXTERNAL_GATE");

        var dispatcher = new OwnedRunDispatcher(replacement, queue, () -> true, Runnable::run, dispatch -> {
            if (dispatch.stage() == RunWorkerQueueRepository.DispatchableRun.Stage.WAITING_EXTERNAL_GATE) {
                ownerCallbacks.apply(dispatch.fence());
            }
        }, stop -> { throw new AssertionError("Expected an External Gate callback"); });
        dispatcher.poll(10);
        dispatcher.wake(runId);
        ownerCallbacks.apply(work);

        assertThat(jdbc.queryForObject("SELECT current_node_id FROM runs WHERE id=?", String.class, runId))
                .isEqualTo("done");
        assertThat(jdbc.queryForObject("SELECT status FROM node_executions WHERE id=?", String.class, attemptId))
                .isEqualTo("SUCCEEDED");
        assertThat(jdbc.queryForObject("SELECT route FROM external_gate_execution WHERE id=?", String.class, gateId))
                .isEqualTo("on_success");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='external_gate_resolved'
                """, Integer.class, runId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='transition_applied'
                """, Integer.class, runId)).isEqualTo(1);

        providerCallback("jenkins", callbackToken, "first", "SUCCESS")
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.result").value("duplicate"));
        genericCallback(runId, callbackToken, "first", "success")
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.result").value("duplicate"));
        genericCallback(runId, callbackToken, "after-resolved", "success").andExpect(status().isGone());
        assertLateCallback("after-resolved");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='transition_applied'
                """, Integer.class, runId)).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void unreadableResultIsDiagnosedOnceAndKeepsItsAcceptedReceipt(boolean futureVersion) {
        assertThat(deliverGenericReceipt("blocked-result", "success")).isEqualTo("accepted");
        var savedResult = jdbc.queryForObject("""
                SELECT callback_result_json FROM external_gate_execution WHERE id=?
                """, String.class, gateId);
        var receiptId = jdbc.queryForObject("""
                SELECT terminal_exchange_id FROM external_gate_execution WHERE id=?
                """, UUID.class, gateId);
        String unreadable = futureVersion ? "{\"schema_version\":2,\"source\":\"FUTURE\"}" : "{broken-json";
        String code = futureVersion ? "UNSUPPORTED_SCHEMA_VERSION" : "INVALID_EXTERNAL_GATE_RESULT";
        jdbc.update("""
                UPDATE external_gate_execution SET callback_result_json=?, deadline_at=now()-interval '1 second'
                WHERE id=?
                """, unreadable, gateId);
        jdbc.update("UPDATE run_workers SET state='READY' WHERE worker_id=?", workerId);

        try (var worker = workerContext()) {
            var dispatcher = gateDispatcher(new Identity(workerId, workerIncarnation), worker.getBean(OwnedExternalGateWorker.class));
            dispatcher.poll(10);
            dispatcher.poll(10);

            assertThat(jdbc.queryForObject("SELECT error_code FROM external_gate_execution WHERE id=?", String.class, gateId))
                    .isEqualTo(code);
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM external_gate_execution
                    WHERE id=? AND callback_result_json=? AND terminal_exchange_id=? AND status='WAITING'
                    """, Integer.class, gateId, unreadable, receiptId)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT status FROM runs WHERE id=?", String.class, runId))
                    .isEqualTo("WAITING_EXTERNAL_GATE");
            assertThat(jdbc.queryForList("""
                    SELECT cast(payload_json AS jsonb)->>'diagnostic_code'
                    FROM audit_events WHERE run_id=? AND event_type='external_gate_result_blocked'
                        AND cast(payload_json AS jsonb)->>'terminal_exchange_id'=?
                    """, String.class, runId, receiptId.toString())).containsExactly(code);
            assertThat(deliverGenericReceipt("blocked-result", "success")).isEqualTo("duplicate");
            verify(transport, never()).execute(any(), any());

            // Restore the supported fixture to verify processing can resume for the same receipt.
            jdbc.update("UPDATE external_gate_execution SET callback_result_json=? WHERE id=?", savedResult, gateId);
            dispatcher.poll(10);
            dispatcher.poll(10);
        }

        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM external_gate_execution
                WHERE id=? AND terminal_exchange_id=? AND status='RESOLVED' AND error_code IS NULL
                """, Integer.class, gateId, receiptId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT current_node_id FROM runs WHERE id=?", String.class, runId))
                .isEqualTo("done");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='external_gate_resolved'
                """, Integer.class, runId)).isEqualTo(1);
    }

    @Test
    void firstProtocolErrorRemainsTheAcceptedResultDuringStop() throws Exception {
        jdbc.update("UPDATE runs SET status='STOPPING' WHERE id=?", runId);
        mvc.perform(post("/api/external-gates/callback/{providerType}", "jenkins")
                .header("Authorization", callbackToken).header("X-HGSDLC-Event-Id", "protocol-error")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"gate_id\":\"" + gateId + "\",\"result\":\"ABORTED\"}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.result").value("accepted"));
        mvc.perform(post("/api/external-gates/callback/{runId}/{gateId}", runId, gateId)
                .header("Authorization", callbackToken).header("X-HGSDLC-Event-Id", "second")
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"success\"}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.result").value("duplicate"));
        assertThat(context.containsBean("externalGateResolutionService")).isFalse();

        assertThat(jdbc.queryForObject("""
                SELECT cast(g.callback_result_json AS jsonb)->>'error_code'
                FROM external_gate_execution g JOIN external_gate_exchange e ON e.id=g.terminal_exchange_id
                WHERE g.id=? AND e.dedupe_key='protocol-error' AND e.observation='ERROR'
                """, String.class, gateId)).isEqualTo("JENKINS_UNKNOWN_RESULT");
        var owner = new Identity(workerId, workerIncarnation);
        jdbc.update("UPDATE run_workers SET state='READY' WHERE worker_id=?", workerId);
        var pendingStop = queue.findDispatchable(owner, runId).orElseThrow();
        assertThat(pendingStop.stage()).isEqualTo(RunWorkerQueueRepository.DispatchableRun.Stage.STOPPING);
        newOwnerResolver().apply(pendingStop.fence());
        assertThat(jdbc.queryForObject("SELECT status FROM runs WHERE id=?", String.class, runId)).isEqualTo("STOPPING");
        assertThat(jdbc.queryForObject("SELECT status FROM node_executions WHERE id=?", String.class, attemptId))
                .isEqualTo("WAITING_EXTERNAL_GATE");
    }

    @Test
    void startupRetainsAcceptedResultInsteadOfMarkingInterruptedDispatchUnknown() throws Exception {
        jdbc.update("UPDATE external_gate_execution SET status='DISPATCHING' WHERE id=?", gateId);
        mvc.perform(post("/api/external-gates/callback/{runId}/{gateId}", runId, gateId)
                .header("Authorization", callbackToken).header("X-HGSDLC-Event-Id", "dispatch-receipt")
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"success\"}"))
                .andExpect(status().isAccepted());
        var replacement = new Identity(workerId, UUID.randomUUID());
        jdbc.update("UPDATE run_workers SET incarnation_id=?,state='STARTING' WHERE worker_id=?",
                replacement.incarnationId(), workerId);

        assertThat(recovery.recoverBeforeReady(replacement)).isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM external_gate_execution WHERE id=?", String.class, gateId))
                .isEqualTo("DISPATCHING");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE run_id=?", Integer.class, runId)).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void callbackAndRecoveryRejectExcludedLineOrEarlierDebugEpoch(boolean retainedLine) {
        assertThat(deliverGenericReceipt("old-debug-callback", "success")).isEqualTo("accepted");
        jdbc.update("UPDATE runs SET debug_continuation_epoch=1, checkpoint_mode='PER_ATTEMPT', resource_version=resource_version+1 WHERE id=?", runId);
        jdbc.update("UPDATE node_executions SET current_line=? WHERE id=?", retainedLine, attemptId);
        jdbc.update("UPDATE external_gate_execution SET debug_continuation_epoch=?, status='DISPATCHING' WHERE id=?",
                retainedLine ? 0 : 1, gateId);
        var owner = new Identity(workerId, workerIncarnation);
        jdbc.update("UPDATE run_workers SET state='READY' WHERE worker_id=?", workerId);
        var work = queue.findOwnedRun(owner, runId).orElseThrow().fence();
        newOwnerResolver().apply(work);
        assertThat(gateStatus()).isEqualTo("DISPATCHING");
        assertThat(jdbc.queryForObject("SELECT status FROM runs WHERE id=?", String.class, runId))
                .isEqualTo("WAITING_EXTERNAL_GATE");
        assertThat(jdbc.queryForObject("SELECT status FROM node_executions WHERE id=?", String.class, attemptId))
                .isEqualTo("WAITING_EXTERNAL_GATE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE run_id=? AND event_type IN ('external_gate_resolved','transition_applied')",
                Integer.class, runId)).isZero();
        if (retainedLine) {
            var replacement = new Identity(workerId, UUID.randomUUID());
            jdbc.update("UPDATE run_workers SET incarnation_id=?,state='STARTING' WHERE worker_id=?", replacement.incarnationId(), workerId);
            assertThat(recovery.recoverBeforeReady(replacement)).isTrue();
            assertThat(gateStatus()).isEqualTo("DISPATCHING");
            assertThat(jdbc.queryForObject("SELECT debug_continuation_epoch FROM external_gate_execution WHERE id=?", Long.class, gateId)).isZero();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void callbackStoreFailureRollsBackBothJournalAndAcceptance(boolean generic) {
        doThrow(new TransientDataAccessResourceException("durable callback store unavailable"))
                .doCallRealMethod().when(callbackStore).saveFirstResult(eq(gateId), any(), any());

        assertThatThrownBy(() -> acceptTerminalCallback(generic, "unavailable"))
                .isInstanceOf(TransientDataAccessResourceException.class);
        assertNoCallbackAdmission();
        assertThat(context.getBeansOfType(OwnedExternalGateCallbackResolver.class)).isEmpty();

        assertThat(acceptTerminalCallback(generic, "unavailable").result())
                .isEqualTo(ExternalGateCallbackService.AcceptResult.ACCEPTED);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM external_gate_execution g JOIN external_gate_exchange e ON e.id=g.terminal_exchange_id
                WHERE g.id=? AND g.callback_result_json IS NOT NULL AND e.dedupe_key='unavailable'
                """, Integer.class, gateId)).isEqualTo(1);
        verify(wake).wakeAfterCommit(runId);
    }

    @Test
    void bearerSchemeIsCaseInsensitiveAndAllowsMultipleSpaces() throws Exception {
        String header = "bearer  " + callbackToken.substring("Bearer ".length());
        providerCallback("jenkins", header, "bearer-case", "SUCCESS")
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.result").value("accepted"));
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM external_gate_execution g JOIN external_gate_exchange e ON e.id=g.terminal_exchange_id
                WHERE g.id=? AND g.callback_result_json IS NOT NULL AND e.dedupe_key='bearer-case'
                """, Integer.class, gateId)).isEqualTo(1);
    }

    @Test
    void missingWrongAndNonBearerCallbackTokensAreUnauthorizedWithoutJournaling() throws Exception {
        String token = callbackToken.substring("Bearer ".length());
        for (String credential : java.util.Arrays.asList(null, "Bearer hgdcb_wrong", "Callback " + token,
                token, "ApiKey hgd_abc")) {
            providerCallback("jenkins", credential, "auth-failure", "SUCCESS")
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.accepted").value(false))
                    .andExpect(jsonPath("$.error").value("invalid callback token"));
            genericCallback(runId, credential, "auth-failure", "success")
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.accepted").value(false))
                    .andExpect(jsonPath("$.error").value("invalid callback token"));
        }
        assertNoCallbackAdmission();
    }

    @Test
    void missingAdapterAndMissingHashHaveSameUnauthorizedResponse() throws Exception {
        // A stored execution may refer to a missing adapter; authentication must not disclose it.
        jdbc.update("UPDATE external_gate_execution SET adapter_id=? WHERE id=?", "jenkins@missing-" + UUID.randomUUID(), gateId);
        providerCallback("jenkins", callbackToken, "missing-adapter", "SUCCESS")
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error").value("invalid callback token"));
        jdbc.update("UPDATE external_gate_execution SET adapter_id=? WHERE id=?", adapterId, gateId);
        // The current adapter has switched to polling. Its token is gone while the execution's pinned mode remains CALLBACK.
        jdbc.update("""
                UPDATE external_adapter_config SET completion_mode='POLLING',callback_token_hash=NULL,callback_token_issued_at=NULL WHERE id=?
                """, adapterId);
        providerCallback("jenkins", callbackToken, "missing-hash", "SUCCESS")
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error").value("invalid callback token"));
        assertNoCallbackAdmission();
    }

    @Test
    void authenticatedTokenCannotCompletePollingOrForeignProject() throws Exception {
        jdbc.update("UPDATE external_gate_execution SET completion_mode='POLLING' WHERE id=?", gateId);
        providerCallback("jenkins", callbackToken, "polling-mode", "SUCCESS").andExpect(status().isConflict());
        genericCallback(runId, callbackToken, "polling-mode", "success").andExpect(status().isConflict());
        jdbc.update("UPDATE external_gate_execution SET completion_mode='CALLBACK' WHERE id=?", gateId);
        UUID foreignProject = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO projects(id,name,status,team_id,scm_provider_id,created_at,updated_at)
                SELECT ?,?,'ACTIVE',team_id,scm_provider_id,now(),now() FROM projects
                WHERE id=(SELECT project_id FROM runs WHERE id=?)
                """, foreignProject, "Foreign callback project " + foreignProject, runId);
        jdbc.update("UPDATE external_adapter_config SET project_id=? WHERE id=?", foreignProject, adapterId);
        providerCallback("jenkins", callbackToken, "foreign-project", "SUCCESS").andExpect(status().isForbidden());
        genericCallback(runId, callbackToken, "foreign-project", "success").andExpect(status().isForbidden());
        assertNoCallbackAdmission();
    }

    @Test
    void pathMismatchesAreCheckedAfterAuthentication() throws Exception {
        UUID wrongRun = UUID.randomUUID();
        providerCallback("gitlab", "Bearer invalid", "provider-path", "SUCCESS").andExpect(status().isUnauthorized());
        genericCallback(wrongRun, "Bearer invalid", "run-path", "success").andExpect(status().isUnauthorized());
        providerCallback("gitlab", callbackToken, "provider-path", "SUCCESS").andExpect(status().isNotFound());
        genericCallback(wrongRun, callbackToken, "run-path", "success").andExpect(status().isNotFound());
        assertNoCallbackAdmission();
    }

    @Test
    void deadlineRejectsFreshCallbackWithoutDurableResult() throws Exception {
        jdbc.update("UPDATE external_gate_execution SET deadline_at=clock_timestamp()-interval '1 second' WHERE id=?", gateId);
        genericCallback(runId, callbackToken, "deadline-late", "success").andExpect(status().isGone());
        assertLateCallback("deadline-late");
        assertNoTerminalCallback();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM external_gate_exchange WHERE execution_id=?", Integer.class, gateId)).isOne();
    }

    @Test
    void providerProgressAndGenericUnknownStatusStayNonTerminal() throws Exception {
        mvc.perform(post("/api/external-gates/callback/{providerType}", "jenkins")
                        .header("Authorization", callbackToken).header("X-HGSDLC-Event-Id", "progress")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"gate_id\":\"" + gateId + "\",\"building\":true}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.result").value("non_terminal"));
        genericCallback(runId, callbackToken, "queued", "queued")
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.result").value("non_terminal"));
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM external_gate_exchange WHERE execution_id=? AND observation='PENDING' AND response_code=202
                """, Integer.class, gateId)).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM external_gate_callback WHERE execution_id=? AND dedupe_key='queued' AND status='queued'
                """, Integer.class, gateId)).isOne();
        assertThat(jdbc.queryForObject("SELECT callback_result_json IS NULL AND terminal_exchange_id IS NULL FROM external_gate_execution WHERE id=?",
                Boolean.class, gateId)).isTrue();
        assertThat(gateStatus()).isEqualTo("WAITING");
        verify(wake, never()).wakeAfterCommit(runId);
    }

    @Test
    void genericFailurePersistsReworkOutcomeWithoutLocalApply() throws Exception {
        genericCallback(runId, callbackToken, "generic-failure", "failure")
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.result").value("accepted"));
        assertThat(jdbc.queryForObject("""
                SELECT cast(g.callback_result_json AS jsonb)->'terminal'->>'outcome'
                FROM external_gate_execution g JOIN external_gate_exchange e ON e.id=g.terminal_exchange_id
                WHERE g.id=? AND e.dedupe_key='generic-failure' AND e.observation='TERMINAL'
                """, String.class, gateId)).isEqualTo("REWORK");
        assertThat(jdbc.queryForObject("SELECT status FROM runs WHERE id=?", String.class, runId)).isEqualTo("WAITING_EXTERNAL_GATE");
        assertThat(gateStatus()).isEqualTo("WAITING");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='transition_applied'",
                Integer.class, runId)).isZero();
        verify(wake).wakeAfterCommit(runId);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void startupRecoversOnlyInterruptedDispatchWithoutResult(boolean interrupted) {
        preparePollingGate();
        jdbc.update("""
                UPDATE external_gate_execution SET status=?,next_poll_at=clock_timestamp()+interval '20 seconds',
                    next_dispatch_at=clock_timestamp()+interval '10 seconds' WHERE id=?
                """, interrupted ? "DISPATCHING" : "WAITING", gateId);
        var before = jdbc.queryForMap("SELECT status,next_poll_at,next_dispatch_at,resource_version FROM external_gate_execution WHERE id=?", gateId);
        var replacement = new Identity(workerId, UUID.randomUUID());
        jdbc.update("UPDATE run_workers SET incarnation_id=?,state='STARTING' WHERE worker_id=?", replacement.incarnationId(), workerId);

        assertThat(recovery.recoverBeforeReady(replacement)).isTrue();
        assertThat(recovery.recoverBeforeReady(replacement)).isTrue();

        if (interrupted) {
            assertThat(gateStatus()).isEqualTo("DELIVERY_UNKNOWN");
            assertThat(jdbc.queryForObject("SELECT error_code='DELIVERY_UNKNOWN' AND next_dispatch_at IS NULL FROM external_gate_execution WHERE id=?",
                    Boolean.class, gateId)).isTrue();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='external_gate_delivery_unknown'",
                    Integer.class, runId)).isOne();
        } else {
            assertThat(jdbc.queryForMap("SELECT status,next_poll_at,next_dispatch_at,resource_version FROM external_gate_execution WHERE id=?", gateId))
                    .isEqualTo(before);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE run_id=?", Integer.class, runId)).isZero();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void staleTriggerObservationCannotReviveTerminalGate(boolean cancelled) {
        jdbc.update("UPDATE external_gate_execution SET status='DISPATCH_PENDING',callback_url=? WHERE id=?",
                "https://api.example.test/callback", gateId);
        jdbc.update("UPDATE run_external_gate_binding SET config_yaml=config_yaml || ? WHERE run_id=?", """
                request:
                  parameters:
                    - name: RETURN_URL
                      value: '${gate.callback_url}'
                      in: body
                """, runId);
        jdbc.update("UPDATE run_workers SET state='READY' WHERE worker_id=?", workerId);
        var owner = new Identity(workerId, workerIncarnation);
        var work = queue.findDispatchable(owner, runId).orElseThrow().fence();
        var posts = new AtomicInteger();
        when(transport.execute(any(), any())).thenAnswer(call -> {
            var request = call.getArgument(0, ExternalGateHttpRequest.class);
            if (request.method().equals("GET")) return new ExternalGateHttpResponse(404, Map.of(), "");
            posts.incrementAndGet();
            assertThat(gateStatus()).isEqualTo("DISPATCHING");
            if (cancelled) {
                jdbc.update("UPDATE runs SET status='STOPPING' WHERE id=?", runId);
                var finalizer = new OwnedRunStopFinalizer(queue, runs, gateInputs, ignored -> Optional.empty(),
                        stopTransitions::finishStoppedCommand, runRecovery::completeOwnedStop, transactions);
                assertThat(finalizer.finishStop(queue.findDispatchable(owner, runId).orElseThrow().fence())).isTrue();
                assertThat(gateStatus()).isEqualTo("CANCELLED");
                return new ExternalGateHttpResponse(201, Map.of("Location", "https://jenkins.example.test/queue/item/42"), "");
            }
            assertThat(deliverGenericReceipt("settled-during-post", "success")).isEqualTo("accepted");
            newOwnerResolver().apply(queue.findOwnedRun(owner, runId).orElseThrow().fence());
            assertThat(gateStatus()).isEqualTo("RESOLVED");
            throw new ExternalGateTransportException("response timeout", true, null);
        });
        try (var worker = workerContext()) {
            worker.getBean(OwnedExternalGateWorker.class).process(work);
            worker.getBean(OwnedExternalGateWorker.class).process(work);
        }
        assertThat(posts.get()).isOne();
        assertThat(gateStatus()).isEqualTo(cancelled ? "CANCELLED" : "RESOLVED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='external_gate_delivery_unknown'",
                Integer.class, runId)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='transition_applied'",
                Integer.class, runId)).isEqualTo(cancelled ? 0 : 1);
    }

    @Test
    void definitelyUnsentTriggerRetriesOnlyAfterItsReservedDueTime() {
        preparePollingGate();
        var posts = new AtomicInteger();
        when(transport.execute(any(), any())).thenAnswer(call -> {
            var request = call.getArgument(0, ExternalGateHttpRequest.class);
            if (request.method().equals("GET")) return new ExternalGateHttpResponse(404, Map.of(), "");
            if (posts.incrementAndGet() == 1) throw new ExternalGateTransportException("connection refused", false, null);
            return new ExternalGateHttpResponse(201, Map.of("Location", "https://jenkins.example.test/queue/item/42"), "");
        });
        var owner = new Identity(workerId, workerIncarnation);
        var work = queue.findDispatchable(owner, runId).orElseThrow().fence();
        try (var worker = workerContext()) {
            var runtime = worker.getBean(OwnedExternalGateWorker.class);
            runtime.process(work);
            assertThat(jdbc.queryForObject("""
                    SELECT status='DISPATCH_PENDING' AND dispatch_attempts=1 AND next_dispatch_at>clock_timestamp()
                    FROM external_gate_execution WHERE id=?
                    """, Boolean.class, gateId)).isTrue();
            runtime.process(work);
            assertThat(posts.get()).isOne();
            jdbc.update("UPDATE external_gate_execution SET next_dispatch_at=clock_timestamp()-interval '1 second' WHERE id=?", gateId);
            runtime.process(queue.findDispatchable(owner, runId).orElseThrow().fence());
        }
        assertThat(posts.get()).isEqualTo(2);
        assertThat(gateStatus()).isEqualTo("WAITING");
        assertThat(jdbc.queryForObject("SELECT dispatch_attempts FROM external_gate_execution WHERE id=?", Integer.class, gateId)).isEqualTo(2);
        assertThat(jdbc.queryForList("""
                SELECT observation FROM external_gate_exchange WHERE execution_id=? AND exchange_type='TRIGGER' ORDER BY sequence_no
                """, String.class, gateId)).containsExactly("ERROR", "ACCEPTED");
    }

    private ExternalGateCallbackService.Accepted acceptTerminalCallback(boolean generic, String eventId) {
        return generic ? callbacks.acceptGeneric(runId, gateId, callbackToken, eventId, "success", null, "{\"status\":\"success\"}")
                : callbacks.accept("jenkins", callbackToken, eventId, "{\"gate_id\":\"" + gateId + "\",\"result\":\"SUCCESS\"}");
    }

    private ResultActions providerCallback(String provider, String authorization, String eventId, String result) throws Exception {
        var request = post("/api/external-gates/callback/{providerType}", provider)
                .header("X-HGSDLC-Event-Id", eventId).contentType(MediaType.APPLICATION_JSON)
                .content("{\"gate_id\":\"" + gateId + "\",\"result\":\"" + result + "\"}");
        if (authorization != null) request.header("Authorization", authorization);
        return mvc.perform(request);
    }

    private ResultActions genericCallback(UUID requestRun, String authorization, String eventId, String result) throws Exception {
        var request = post("/api/external-gates/callback/{runId}/{gateId}", requestRun, gateId)
                .header("X-HGSDLC-Event-Id", eventId).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"" + result + "\"}");
        if (authorization != null) request.header("Authorization", authorization);
        return mvc.perform(request);
    }

    private void assertNoCallbackAdmission() {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM external_gate_exchange WHERE execution_id=?", Integer.class, gateId)).isZero();
        assertNoTerminalCallback();
    }

    private void assertNoTerminalCallback() {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM external_gate_callback WHERE execution_id=?", Integer.class, gateId)).isZero();
        assertThat(jdbc.queryForObject("SELECT callback_result_json IS NULL AND terminal_exchange_id IS NULL FROM external_gate_execution WHERE id=?",
                Boolean.class, gateId)).isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM runs WHERE id=?", String.class, runId)).isEqualTo("WAITING_EXTERNAL_GATE");
        assertThat(gateStatus()).isEqualTo("WAITING");
        verify(wake, never()).wakeAfterCommit(runId);
    }

    private void assertLateCallback(String eventId) {
        assertThat(jdbc.queryForObject("""
                SELECT g.run_id FROM external_gate_exchange e JOIN external_gate_execution g ON g.id=e.execution_id
                WHERE g.id=? AND e.dedupe_key=? AND e.observation='LATE' AND e.response_code=410
                """, UUID.class, gateId, eventId)).isEqualTo(runId);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM external_gate_callback WHERE execution_id=? AND dedupe_key=?",
                Integer.class, gateId, eventId)).isZero();
    }

    @Test
    void concurrentDuplicateDeliveriesWaitForRunThenShareOneReceipt() throws Exception {
        var heldRun = new CountDownLatch(1);
        var concurrentReceivers = new CountDownLatch(2);
        doAnswer(call -> {
            concurrentReceivers.countDown();
            return call.callRealMethod();
        }).when(runs).findByIdForUpdate(runId);

        try (var pool = Executors.newFixedThreadPool(3)) {
            var holder = pool.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(transaction -> {
                jdbc.queryForObject("SELECT id FROM runs WHERE id=? FOR UPDATE", UUID.class, runId);
                heldRun.countDown();
                try {
                    assertThat(concurrentReceivers.await(10, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(stopped);
                }
            }));
            assertThat(heldRun.await(10, TimeUnit.SECONDS)).isTrue();
            var first = pool.submit(() -> deliverGenericReceipt("event-race", "success"));
            var duplicate = pool.submit(() -> deliverGenericReceipt("event-race", "success"));
            holder.get(12, TimeUnit.SECONDS);
            assertThat(List.of(first.get(12, TimeUnit.SECONDS), duplicate.get(12, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("accepted", "duplicate");
        }

        assertThat(jdbc.queryForObject("""
                SELECT e.duplicate_count FROM external_gate_execution g JOIN external_gate_exchange e
                  ON e.id=g.terminal_exchange_id WHERE g.id=? AND e.dedupe_key='event-race'
                """, Integer.class, gateId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM external_gate_exchange WHERE execution_id=?", Integer.class, gateId))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM external_gate_callback WHERE execution_id=?", Integer.class, gateId))
                .isEqualTo(1);
        verify(wake).wakeAfterCommit(runId);
    }

    @Test
    void acceptedFailureWithNoActiveReworkTargetRecordsACrashAndKeepsTheReceipt() throws Exception {
        prepareReworkCallback();
        var owner = new Identity(workerId, workerIncarnation);
        var work = queue.findDispatchable(owner, runId).orElseThrow().fence();
        var resolver = newOwnerResolver();
        resolver.apply(work);
        resolver.apply(work);

        assertThat(jdbc.queryForObject("SELECT status FROM runs WHERE id=?", String.class, runId)).isEqualTo("CRASHED");
        assertThat(jdbc.queryForObject("SELECT error_code FROM runs WHERE id=?", String.class, runId))
                .isEqualTo("EXTERNAL_GATE_TRANSITION_INTERRUPTED");
        assertThat(jdbc.queryForObject("SELECT error_message FROM runs WHERE id=?", String.class, runId))
                .contains("No active successful revisit target: implement");
        assertThat(jdbc.queryForObject("SELECT status FROM node_executions WHERE id=?", String.class, attemptId))
                .isEqualTo("CRASHED");
        assertThat(jdbc.queryForObject("SELECT status FROM external_gate_execution WHERE id=?", String.class, gateId))
                .isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM external_gate_execution g JOIN external_gate_exchange e ON e.id=g.terminal_exchange_id
                WHERE g.id=? AND g.callback_result_json IS NOT NULL AND e.dedupe_key='provider-failure'
                """, Integer.class, gateId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='run_crashed'",
                Integer.class, runId)).isEqualTo(1);
        assertThat(queue.findDispatchable(owner, runId)).isEmpty();
    }

    @Test
    void providerReceiptDeduplicatesAConflictingGenericTerminalDelivery() throws Exception {
        mvc.perform(post("/api/external-gates/callback/{providerType}", "jenkins")
                .header("Authorization", callbackToken).header("X-HGSDLC-Event-Id", "same-event")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"gate_id\":\"" + gateId + "\",\"building\":true}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.result").value("non_terminal"));
        assertThat(deliverGenericReceipt("same-event", "success")).isEqualTo("duplicate");
        assertThat(jdbc.queryForObject("""
                SELECT callback_result_json IS NULL AND terminal_exchange_id IS NULL
                FROM external_gate_execution WHERE id=?
                """, Boolean.class, gateId)).isTrue();
        assertThat(jdbc.queryForObject("SELECT duplicate_count FROM external_gate_exchange WHERE execution_id=?",
                Integer.class, gateId)).isEqualTo(1);
    }

    @Test
    void malformedJenkinsEvidenceClosesTheClaimWithoutRepeatedOutboundExchanges() throws Exception {
        prepareReworkCallback(42);
        when(transport.execute(any(), any())).thenAnswer(call -> {
            var request = call.getArgument(0, ExternalGateHttpRequest.class);
            return request.url().contains("/testReport/")
                    ? new ExternalGateHttpResponse(200, Map.of(), "<html>not a Jenkins report</html>")
                    : new ExternalGateHttpResponse(404, Map.of(), "");
        });
        var owner = new Identity(workerId, workerIncarnation);
        var work = queue.findDispatchable(owner, runId).orElseThrow().fence();
        var resolver = newOwnerResolver();
        resolver.apply(work);
        resolver.apply(work);

        assertThat(jdbc.queryForObject("SELECT status FROM runs WHERE id=?", String.class, runId)).isEqualTo("CRASHED");
        assertThat(jdbc.queryForObject("SELECT error_message FROM runs WHERE id=?", String.class, runId))
                .contains("INVALID_RESPONSE", "Malformed JSON from Jenkins");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM external_gate_exchange WHERE execution_id=? AND direction='OUTBOUND'
                """, Integer.class, gateId)).isEqualTo(3);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void workerFaultAfterClaimLeavesCallbackAvailableWhenRunOrIncarnationChanges(boolean stop) throws Exception {
        prepareReworkCallback();
        var owner = new Identity(workerId, workerIncarnation);
        var work = queue.findDispatchable(owner, runId).orElseThrow().fence();
        doAnswer(call -> {
            if (stop) {
                jdbc.update("UPDATE runs SET status='STOPPING' WHERE id=?", runId);
            } else {
                jdbc.update("UPDATE run_workers SET incarnation_id=? WHERE worker_id=?", UUID.randomUUID(), workerId);
            }
            throw new ConflictException("Revisit preparation failed");
        }).when(workspace).freezeRevisit(any(), eq("implement"), eq(true));
        newOwnerResolver().apply(work);

        assertThat(jdbc.queryForObject("SELECT status FROM runs WHERE id=?", String.class, runId))
                .isEqualTo(stop ? "STOPPING" : "WAITING_EXTERNAL_GATE");
        assertThat(jdbc.queryForObject("SELECT status FROM external_gate_execution WHERE id=?", String.class, gateId))
                .isEqualTo("RESOLVING");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void secretLookupDistinguishesUnavailableStoredSecretFromTransientDatabaseFailure(boolean transientFailure)
            throws Exception {
        prepareReworkCallback();
        var fault = transientFailure ? new TransientDataAccessResourceException("database temporarily unavailable")
                : new IllegalStateException("Secret not found");
        doThrow(fault).when(secrets).resolve("unused");
        var owner = new Identity(workerId, workerIncarnation);
        newOwnerResolver().apply(queue.findDispatchable(owner, runId).orElseThrow().fence());

        assertThat(jdbc.queryForObject("SELECT status FROM runs WHERE id=?", String.class, runId))
                .isEqualTo(transientFailure ? "WAITING_EXTERNAL_GATE" : "CRASHED");
        assertThat(jdbc.queryForObject("SELECT status FROM external_gate_execution WHERE id=?", String.class, gateId))
                .isEqualTo(transientFailure ? "RESOLVING" : "FAILED");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void appliesJenkinsArtifactWhenOptionalTestReportFails(boolean transportFailure) throws Exception {
        prepareReworkCallback(42);
        var target = UUID.randomUUID();
        var commit = "0123456789abcdef0123456789abcdef01234567";
        var ref = "refs/hgsdlc/checkpoints/implement";
        jdbc.update("""
                INSERT INTO node_executions(id,run_id,node_id,node_kind,attempt_no,status,started_at,current_line,
                    pre_attempt_sha,checkpoint_ref)
                VALUES (?,?,'implement','command',1,'SUCCEEDED',now(),true,?,?)
                """, target, runId, commit, ref);
        audit.appendAudit(runId, attemptId, null, "node_execution_started", ActorType.SYSTEM, "runtime", Map.of());
        // Stub Git preparation while retaining the real owner fence, checkpoint validation and final database transaction.
        var checkpoint = new RevisitCheckpoint(target, 0, "implement", commit, ref, List.of());
        var selection = new RevisitSelection(target, 0, List.of(target, attemptId));
        doReturn(checkpoint).when(workspace).freezeRevisit(any(), eq("implement"), eq(true));
        doReturn(new PreparedRevisit(commit, ref, List.of(), List.of(), selection)).when(workspace)
                .prepareOwnedRevisit(any(), eq(attemptId), eq("implement"), eq(true), eq(checkpoint), any());
        when(transport.execute(any(), any())).thenAnswer(call -> {
            var request = call.getArgument(0, ExternalGateHttpRequest.class);
            if (request.url().contains("/artifact/")) {
                return new ExternalGateHttpResponse(200, Map.of(), "{\"code\":\"CONTRACT_FAILED\",\"message\":\"from artifact\"}");
            }
            if (request.url().contains("/testReport/")) {
                if (transportFailure) throw new ExternalGateTransportException("connection timeout", false, null);
                return new ExternalGateHttpResponse(500, Map.of(), "");
            }
            return new ExternalGateHttpResponse(404, Map.of(), "");
        });
        var owner = new Identity(workerId, workerIncarnation);
        var work = queue.findDispatchable(owner, runId).orElseThrow().fence();
        var resolver = newOwnerResolver();
        resolver.apply(work);
        resolver.apply(work);

        assertThat(jdbc.queryForObject("SELECT current_node_id FROM runs WHERE id=?", String.class, runId))
                .isEqualTo("implement");
        assertThat(jdbc.queryForObject("SELECT route FROM external_gate_execution WHERE id=?", String.class, gateId))
                .isEqualTo("on_rework");
        assertThat(jdbc.queryForObject("""
                SELECT cast(step_summary_json AS jsonb)->'reason'->>'code' FROM external_gate_execution WHERE id=?
                """, String.class, gateId)).isEqualTo("CONTRACT_FAILED");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM external_gate_exchange WHERE execution_id=? AND direction='OUTBOUND'
                """, Integer.class, gateId)).isEqualTo(transportFailure ? 2 : 3);
    }

    @Test
    void reworkSessionPolicyAndReceiptSurviveLateTransitionRollbackAndOwnerReplacement() throws Exception {
        prepareReworkCallback(null, "ai", "resume_previous_session", 2);
        var target = UUID.randomUUID();
        var commit = "0123456789abcdef0123456789abcdef01234567";
        var ref = "refs/hgsdlc/checkpoints/implement";
        jdbc.update("""
                INSERT INTO node_executions(id,run_id,node_id,node_kind,attempt_no,status,started_at,current_line,
                    pre_attempt_sha,checkpoint_ref,agent_session_id)
                VALUES (?,?,'implement','ai',1,'SUCCEEDED',now(),true,?,?,'previous-session')
                """, target, runId, commit, ref);
        audit.appendAudit(runId, attemptId, null, "node_execution_started", ActorType.SYSTEM, "runtime", Map.of());
        var checkpoint = new RevisitCheckpoint(target, 0, "implement", commit, ref, List.of());
        var selection = new RevisitSelection(target, 0, List.of(target, attemptId));
        var prepared = new PreparedRevisit(commit, ref, List.of(), List.of(), selection);
        doReturn(checkpoint).when(workspace).freezeRevisit(any(), eq("implement"), eq(true));
        doReturn(prepared).when(workspace).prepareOwnedRevisit(any(), eq(attemptId), eq("implement"),
                eq(true), eq(checkpoint), any());
        var oldOwner = new Identity(workerId, workerIncarnation);
        var fence = queue.findDispatchable(oldOwner, runId).orElseThrow().fence();
        UUID receipt = jdbc.queryForObject("SELECT terminal_exchange_id FROM external_gate_execution WHERE id=?",
                UUID.class, gateId);
        String result = jdbc.queryForObject("SELECT callback_result_json FROM external_gate_execution WHERE id=?",
                String.class, gateId);
        var targetService = org.springframework.test.util.AopTestUtils
                .<ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateCompletionTxService>getUltimateTargetObject(completionTransactions);
        doAnswer(call -> {
            call.callRealMethod();
            throw new TransientDataAccessResourceException("after saving resolved gate and transition");
        }).doCallRealMethod().when(targetService).completeOwnedCallback(any(), any(), any(), any());

        var resolver = newOwnerResolver();
        resolver.apply(fence);
        assertThat(gateStatus()).isEqualTo("RESOLVING");
        assertThat(jdbc.queryForObject("SELECT route FROM external_gate_execution WHERE id=?", String.class, gateId)).isNull();
        assertThat(jdbc.queryForObject("SELECT status FROM runs WHERE id=?", String.class, runId)).isEqualTo("WAITING_EXTERNAL_GATE");
        assertThat(jdbc.queryForObject("SELECT status FROM node_executions WHERE id=?", String.class, attemptId))
                .isEqualTo("WAITING_EXTERNAL_GATE");
        assertThat(jdbc.queryForObject("SELECT current_line FROM node_executions WHERE id=?", Boolean.class, target)).isTrue();
        assertThat(jdbc.queryForObject("SELECT current_line FROM node_executions WHERE id=?", Boolean.class, attemptId)).isTrue();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id=? AND event_type IN ('transition_applied','revisit_requested')
                """, Integer.class, runId)).isZero();
        assertThat(jdbc.queryForObject("SELECT terminal_exchange_id FROM external_gate_execution WHERE id=?",
                UUID.class, gateId)).isEqualTo(receipt);
        assertThat(jdbc.queryForObject("SELECT callback_result_json FROM external_gate_execution WHERE id=?",
                String.class, gateId)).isEqualTo(result);

        var replacement = new Identity(workerId, UUID.randomUUID());
        jdbc.update("UPDATE run_workers SET incarnation_id=? WHERE worker_id=?", replacement.incarnationId(), workerId);
        resolver.apply(fence);
        verify(workspace).prepareOwnedRevisit(any(), eq(attemptId), eq("implement"), eq(true), eq(checkpoint), any());
        var replacementFence = queue.findDispatchable(replacement, runId).orElseThrow().fence();
        resolver.apply(replacementFence);
        resolver.apply(replacementFence);
        assertThat(gateStatus()).isEqualTo("RESOLVED");
        assertThat(jdbc.queryForObject("SELECT route FROM external_gate_execution WHERE id=?", String.class, gateId))
                .isEqualTo("on_rework");
        assertThat(jdbc.queryForObject("SELECT current_node_id FROM runs WHERE id=?", String.class, runId))
                .isEqualTo("implement");
        assertThat(jdbc.queryForObject("SELECT status FROM runs WHERE id=?", String.class, runId)).isEqualTo("QUEUED");
        assertThat(jdbc.queryForObject("SELECT status FROM node_executions WHERE id=?", String.class, attemptId))
                .isEqualTo("SUCCEEDED");
        assertThat(jdbc.queryForObject("SELECT current_line FROM node_executions WHERE id=?", Boolean.class, target)).isFalse();
        assertThat(jdbc.queryForObject("SELECT current_line FROM node_executions WHERE id=?", Boolean.class, attemptId)).isFalse();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id=? AND node_execution_id=? AND event_type='revisit_requested'
                  AND cast(payload_json AS jsonb)->>'source_node_id'='gate'
                  AND cast(payload_json AS jsonb)->>'target_node_id'='implement'
                  AND cast(payload_json AS jsonb)->>'session_policy'='resume_previous_session'
                  AND cast(payload_json AS jsonb)->>'keep_changes'='true'
                """, Integer.class, runId, attemptId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='transition_applied'",
                Integer.class, runId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT terminal_exchange_id FROM external_gate_execution WHERE id=?",
                UUID.class, gateId)).isEqualTo(receipt);
        assertThat(jdbc.queryForObject("SELECT callback_result_json FROM external_gate_execution WHERE id=?",
                String.class, gateId)).isEqualTo(result);
    }

    @Test
    void exhaustedReworkLimitRoutesImplicitFailureWithoutWorkspacePreparation() throws Exception {
        prepareReworkCallback(null, "ai", "resume_previous_session", 2);
        jdbc.update("UPDATE node_executions SET attempt_no=3 WHERE id=?", attemptId);
        for (int attempt = 1; attempt <= 2; attempt++) {
            jdbc.update("""
                    INSERT INTO node_executions(id,run_id,node_id,node_kind,attempt_no,status,started_at,finished_at,current_line)
                    VALUES (?,?,'gate','external_gate',?,'SUCCEEDED',now(),now(),false)
                    """, UUID.randomUUID(), runId, attempt);
        }
        var owner = new Identity(workerId, workerIncarnation);
        var fence = queue.findDispatchable(owner, runId).orElseThrow().fence();
        var resolver = newOwnerResolver();
        resolver.apply(fence);
        resolver.apply(fence);

        assertThat(gateStatus()).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT error_code FROM external_gate_execution WHERE id=?", String.class, gateId))
                .isEqualTo("MAX_LOOP_COUNT_EXCEEDED");
        assertThat(jdbc.queryForObject("SELECT status FROM node_executions WHERE id=?", String.class, attemptId)).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT error_code FROM node_executions WHERE id=?", String.class, attemptId))
                .isEqualTo("MAX_LOOP_COUNT_EXCEEDED");
        assertThat(jdbc.queryForObject("SELECT current_node_id FROM runs WHERE id=?", String.class, runId)).isEqualTo("failed");
        assertThat(jdbc.queryForObject("SELECT status FROM runs WHERE id=?", String.class, runId)).isEqualTo("QUEUED");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='transition_applied'
                  AND cast(payload_json AS jsonb)->>'transition'='implicit_failure'
                  AND cast(payload_json AS jsonb)->>'target_node_id'='failed'
                """, Integer.class, runId)).isEqualTo(1);
        verify(workspace, never()).freezeRevisit(any(), any(), org.mockito.ArgumentMatchers.anyBoolean());
        verify(workspace, never()).prepareOwnedRevisit(any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean(), any(), any());
    }

    @Test
    void permanentCheckpointConflictCrashesRunAndRetainsAcceptedExternalGateResult() throws Exception {
        prepareReworkCallback();
        var target = UUID.randomUUID();
        var commit = "0123456789abcdef0123456789abcdef01234567";
        var ref = "refs/hgsdlc/checkpoints/implement";
        jdbc.update("""
                INSERT INTO node_executions(id,run_id,node_id,node_kind,attempt_no,status,started_at,current_line,
                    pre_attempt_sha,checkpoint_ref)
                VALUES (?,?,'implement','command',1,'SUCCEEDED',now(),true,?,?)
                """, target, runId, commit, ref);
        var checkpoint = new RevisitCheckpoint(target, 0, "implement", commit, ref, List.of());
        doReturn(checkpoint).when(workspace).freezeRevisit(any(), eq("implement"), eq(true));
        doThrow(new ConflictException("Frozen revisit checkpoint changed"))
                .when(workspace).prepareOwnedRevisit(any(), eq(attemptId), eq("implement"), eq(true), eq(checkpoint), any());
        var owner = new Identity(workerId, workerIncarnation);
        var fence = queue.findDispatchable(owner, runId).orElseThrow().fence();
        var resolver = newOwnerResolver();
        resolver.apply(fence);
        resolver.apply(fence);

        assertThat(jdbc.queryForObject("SELECT status FROM runs WHERE id=?", String.class, runId)).isEqualTo("CRASHED");
        assertThat(jdbc.queryForObject("SELECT error_message FROM runs WHERE id=?", String.class, runId))
                .contains("Frozen revisit checkpoint changed");
        assertThat(jdbc.queryForObject("SELECT error_code FROM runs WHERE id=?", String.class, runId))
                .isEqualTo("EXTERNAL_GATE_TRANSITION_INTERRUPTED");
        assertThat(jdbc.queryForObject("SELECT status FROM node_executions WHERE id=?", String.class, attemptId)).isEqualTo("CRASHED");
        assertThat(gateStatus()).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT error_code FROM external_gate_execution WHERE id=?", String.class, gateId))
                .isEqualTo("EXTERNAL_GATE_TRANSITION_INTERRUPTED");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM external_gate_execution g JOIN external_gate_exchange e ON e.id=g.terminal_exchange_id
                WHERE g.id=? AND g.callback_result_json IS NOT NULL AND e.dedupe_key='provider-failure'
                """, Integer.class, gateId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='run_crashed'",
                Integer.class, runId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='transition_applied'",
                Integer.class, runId)).isZero();
        verify(workspace).prepareOwnedRevisit(any(), eq(attemptId), eq("implement"), eq(true), eq(checkpoint), any());
    }

    @Test
    void unauthorizedPollCommitsTechnicalResultBeforeOwnerRoutesImplicitFailure() {
        preparePollingGate();
        jdbc.update("""
                UPDATE external_gate_execution SET status='WAITING',external_phase='BUILD',
                    external_locator='https://jenkins.example.test/job/test/42' WHERE id=?
                """, gateId);
        makePollDue();
        when(transport.execute(any(), any())).thenReturn(new ExternalGateHttpResponse(401, Map.of(), ""));
        var owner = new Identity(workerId, workerIncarnation);
        var fence = queue.findOwnedDueExternalGatePolls(owner, null, 10).getFirst();
        try (var worker = workerContext()) {
            var runtime = worker.getBean(OwnedExternalGateWorker.class);
            runtime.poll(fence);
            assertThat(gateStatus()).isEqualTo("WAITING");
            assertThat(jdbc.queryForObject("SELECT status FROM runs WHERE id=?", String.class, runId))
                    .isEqualTo("WAITING_EXTERNAL_GATE");
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM external_gate_execution g JOIN external_gate_exchange e ON e.id=g.terminal_exchange_id
                    WHERE g.id=? AND g.callback_result_json IS NOT NULL AND e.direction='OUTBOUND'
                      AND e.observation='ERROR' AND e.response_code=401 AND e.error_code='AUTH_FAILURE'
                    """, Integer.class, gateId)).isEqualTo(1);
            runtime.process(fence);
            runtime.process(fence);
        }
        assertThat(gateStatus()).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT error_code FROM external_gate_execution WHERE id=?", String.class, gateId))
                .isEqualTo("AUTH_FAILURE");
        assertThat(jdbc.queryForObject("SELECT status FROM node_executions WHERE id=?", String.class, attemptId)).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT error_code FROM node_executions WHERE id=?", String.class, attemptId))
                .isEqualTo("AUTH_FAILURE");
        assertThat(jdbc.queryForObject("SELECT status FROM runs WHERE id=?", String.class, runId)).isEqualTo("QUEUED");
        assertThat(jdbc.queryForObject("SELECT current_node_id FROM runs WHERE id=?", String.class, runId)).isEqualTo("failed");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='transition_applied'
                  AND cast(payload_json AS jsonb)->>'transition'='implicit_failure'
                """, Integer.class, runId)).isEqualTo(1);
        verify(transport).execute(any(), any());
    }

    @Test
    void timedOutGateAndRunTransitionCommitAtomicallyAfterReplacement() {
        jdbc.update("UPDATE run_workers SET state='READY' WHERE worker_id=?", workerId);
        jdbc.update("UPDATE external_gate_execution SET deadline_at=clock_timestamp()-interval '1 second' WHERE id=?", gateId);
        var owner = new Identity(workerId, workerIncarnation);
        var fence = queue.findDispatchable(owner, runId).orElseThrow().fence();
        var targetService = org.springframework.test.util.AopTestUtils
                .<ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateCompletionTxService>getUltimateTargetObject(completionTransactions);
        doAnswer(call -> {
            call.callRealMethod();
            throw new TransientDataAccessResourceException("after saving timeout transition");
        }).doCallRealMethod().when(targetService).completeOwnedCallback(any(), any(), any(), any());
        try (var worker = workerContext()) {
            var runtime = worker.getBean(OwnedExternalGateWorker.class);
            assertThatThrownBy(() -> runtime.process(fence)).isInstanceOf(TransientDataAccessResourceException.class);
            assertThat(gateStatus()).isEqualTo("WAITING");
            assertThat(jdbc.queryForObject("SELECT route FROM external_gate_execution WHERE id=?", String.class, gateId)).isNull();
            assertThat(jdbc.queryForObject("SELECT status FROM runs WHERE id=?", String.class, runId)).isEqualTo("WAITING_EXTERNAL_GATE");
            assertThat(jdbc.queryForObject("SELECT status FROM node_executions WHERE id=?", String.class, attemptId))
                    .isEqualTo("WAITING_EXTERNAL_GATE");
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM audit_events WHERE run_id=? AND event_type IN ('external_gate_timed_out','transition_applied')
                    """, Integer.class, runId)).isZero();
            var replacement = new Identity(workerId, UUID.randomUUID());
            jdbc.update("UPDATE run_workers SET incarnation_id=? WHERE worker_id=?", replacement.incarnationId(), workerId);
            runtime.process(fence);
            assertThat(gateStatus()).isEqualTo("WAITING");
            var current = queue.findDispatchable(replacement, runId).orElseThrow().fence();
            runtime.process(current);
            runtime.process(current);
        }
        assertThat(gateStatus()).isEqualTo("TIMED_OUT");
        assertThat(jdbc.queryForObject("SELECT route FROM external_gate_execution WHERE id=?", String.class, gateId)).isEqualTo("on_timeout");
        assertThat(jdbc.queryForObject("SELECT status FROM node_executions WHERE id=?", String.class, attemptId)).isEqualTo("SUCCEEDED");
        assertThat(jdbc.queryForObject("SELECT status FROM runs WHERE id=?", String.class, runId)).isEqualTo("QUEUED");
        assertThat(jdbc.queryForObject("SELECT current_node_id FROM runs WHERE id=?", String.class, runId)).isEqualTo("failed");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='transition_applied'
                  AND cast(payload_json AS jsonb)->>'transition'='on_timeout'
                """, Integer.class, runId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='external_gate_timed_out'",
                Integer.class, runId)).isEqualTo(1);
        verify(transport, never()).execute(any(), any());
    }

    private void prepareReworkCallback() throws Exception {
        prepareReworkCallback(null);
    }

    private void prepareReworkCallback(Integer buildNumber) throws Exception {
        prepareReworkCallback(buildNumber, "command", "new_session", 2);
    }

    private void prepareReworkCallback(Integer buildNumber, String targetKind, String sessionPolicy, int maxLoops) throws Exception {
        jdbc.update("UPDATE runs SET flow_snapshot_json=?,checkpoint_mode='PER_ATTEMPT' WHERE id=?", """
                {"failure_node_id":"failed","nodes":[
                    {"id":"implement","node_kind":"%s"},
                    {"id":"gate","node_kind":"external_gate","on_rework":{
                        "transition":"implement","keep_changes":true,"session_policy":"%s","max_loop_count":%d}},
                    {"id":"failed","node_kind":"terminal"}
                ]}
                """.formatted(targetKind, sessionPolicy, maxLoops), runId);
        mvc.perform(post("/api/external-gates/callback/{providerType}", "jenkins")
                .header("Authorization", callbackToken).header("X-HGSDLC-Event-Id", "provider-failure")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"gate_id\":\"" + gateId + "\",\"result\":\"FAILURE\",\"build_number\":" + buildNumber + "}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.result").value("accepted"));
        jdbc.update("UPDATE run_workers SET state='READY' WHERE worker_id=?", workerId);
    }

    @Test
    void onlyTheCurrentOwnerCanSeeADueExternalGateWithoutACallback() {
        preparePollingGate();
        var owner = new Identity(workerId, workerIncarnation);
        assertThat(queue.findDispatchable(owner, runId)).isPresent();
        assertThat(queue.findDispatchable(new Identity(workerId, UUID.randomUUID()), runId)).isEmpty();
        assertThat(queue.findDispatchable(new Identity("other-owner", UUID.randomUUID()), runId)).isEmpty();
        assertThat(queue.findDueOwned(workerId, null, 10)).extracting(RunWorkerQueueRepository.DueRun::runId)
                .containsExactly(runId);
        assertThat(queue.findDueOwned("other-owner", null, 10)).isEmpty();
        jdbc.update("UPDATE external_gate_execution SET status='DELIVERY_UNKNOWN' WHERE id=?", gateId);
        assertThat(queue.findDispatchable(owner, runId)).isEmpty();
        assertThat(queue.findDueOwned(workerId, null, 10)).isEmpty();
        jdbc.update("UPDATE external_gate_execution SET deadline_at=clock_timestamp()-interval '1 second' WHERE id=?",
                gateId);
        assertThat(queue.findDispatchable(owner, runId)).isPresent();
        assertThat(queue.findDueOwned(workerId, null, 10))
                .extracting(RunWorkerQueueRepository.DueRun::runId).containsExactly(runId);
    }

    @Test
    void currentOwnerPersistsTriggerBeforeOnePostAndAppliesItsPollOnce() {
        preparePollingGate();
        var posts = new AtomicInteger();
        var polls = new AtomicInteger();
        when(transport.execute(any(), any())).thenAnswer(call -> {
            var request = call.getArgument(0, ExternalGateHttpRequest.class);
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            if (request.url().contains("/crumbIssuer/")) return new ExternalGateHttpResponse(404, Map.of(), "");
            if (request.method().equals("POST")) {
                posts.incrementAndGet();
                assertThat(gateStatus()).isEqualTo("DISPATCHING");
                assertThat(jdbc.queryForObject("""
                        SELECT count(*) FROM external_gate_exchange WHERE execution_id=? AND exchange_type='TRIGGER'
                          AND observation='PENDING' AND request_headers_json LIKE '%<redacted>%'
                        """, Integer.class, gateId)).isEqualTo(1);
                return new ExternalGateHttpResponse(201, Map.of("Location", "https://jenkins.example.test/queue/item/42"), "");
            }
            int step = polls.incrementAndGet();
            if (step == 1) {
                throw new ExternalGateTransportException("response timeout", true, null);
            }
            if (step == 2) {
                return new ExternalGateHttpResponse(503, Map.of(), "");
            }
            return new ExternalGateHttpResponse(200, Map.of(), step == 3
                    ? "{\"executable\":{\"number\":42,\"url\":\"https://jenkins.example.test/job/test/42\"}}"
                    : "{\"number\":42,\"building\":false,\"result\":\"SUCCESS\"}");
        });
        var owner = new Identity(workerId, workerIncarnation);
        var work = queue.findDispatchable(owner, runId).orElseThrow().fence();
        try (var worker = workerContext()) {
            var runtime = worker.getBean(OwnedExternalGateWorker.class);
            runtime.process(new ru.hgd.sdlc.application.execution.RunWork(runId, "other-worker", UUID.randomUUID(),
                    work.resourceVersion(), work.nodeId(), work.attemptId()));
            assertThat(posts.get()).isZero();
            var dispatcher = gateDispatcher(owner, runtime);
            dispatcher.poll(10);
            dispatcher.poll(10);
            assertThat(gateStatus()).isEqualTo("WAITING");
            assertThat(posts.get()).isEqualTo(1);
            assertThat(polls.get()).isZero();
            makePollDue();
            dispatcher.poll(10);
            dispatcher.wake(runId);
            assertThat(polls.get()).isZero();
            runtime.poll(queue.findOwnedDueExternalGatePolls(owner, null, 10).getFirst());
            assertThat(polls.get()).isEqualTo(1);
            assertThat(gateStatus()).isEqualTo("WAITING");
            makePollDue();
            runtime.poll(queue.findOwnedDueExternalGatePolls(owner, null, 10).getFirst());
            assertThat(gateStatus()).isEqualTo("WAITING");
            makePollDue();
            runtime.poll(queue.findOwnedDueExternalGatePolls(owner, null, 10).getFirst());
            makePollDue();
            runtime.poll(queue.findOwnedDueExternalGatePolls(owner, null, 10).getFirst());
            assertThat(gateStatus()).isEqualTo("WAITING");
            assertThat(queue.findDispatchable(owner, runId)).isPresent();
            dispatcher.poll(10);
        }
        assertThat(polls.get()).isEqualTo(4);
        assertThat(jdbc.queryForList("""
                SELECT observation FROM external_gate_exchange WHERE execution_id=?
                  AND exchange_type IN ('QUEUE_POLL', 'BUILD_POLL') ORDER BY sequence_no
                """, String.class, gateId)).containsExactly("ERROR", "ERROR", "PENDING", "TERMINAL");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM external_gate_exchange WHERE execution_id=? AND exchange_type='QUEUE_POLL'
                  AND observation='ERROR' AND error_code='TRANSPORT_UNREACHABLE' AND response_code IS NULL
                """, Integer.class, gateId)).isEqualTo(1);
        assertThat(gateStatus()).isEqualTo("RESOLVED");
        assertThat(jdbc.queryForObject("SELECT current_node_id FROM runs WHERE id=?", String.class, runId)).isEqualTo("done");
        assertThat(jdbc.queryForObject("""
                SELECT cast(g.callback_result_json AS jsonb)->>'source'
                FROM external_gate_execution g JOIN external_gate_exchange e ON e.id=g.terminal_exchange_id
                WHERE g.id=? AND e.direction='OUTBOUND' AND e.exchange_type='BUILD_POLL'
                """, String.class, gateId)).isEqualTo("POLL");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM external_gate_exchange WHERE execution_id=? AND exchange_type='TRIGGER'
                    AND observation='ACCEPTED' AND response_code=201
                """, Integer.class, gateId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='external_gate_resolved'
                    AND cast(payload_json AS jsonb)->>'resolution_source'='POLL'
                """, Integer.class, runId)).isEqualTo(1);
    }

    @Test
    void liveOwnerReconcilesUnrecordedPostAfterDatabaseRecoversWithoutResendingIt() {
        preparePollingGate();
        var owner = new Identity(workerId, workerIncarnation);
        var posts = new AtomicInteger();
        try (var worker = workerContext()) {
            var dispatcher = gateDispatcher(owner, worker.getBean(OwnedExternalGateWorker.class));
            when(transport.execute(any(), any())).thenAnswer(call -> {
                var request = call.getArgument(0, ExternalGateHttpRequest.class);
                if (request.method().equals("GET")) return new ExternalGateHttpResponse(404, Map.of(), "");
                posts.incrementAndGet();
                dispatcher.poll(10);
                assertThat(gateStatus()).isEqualTo("DISPATCHING");
                doThrow(new TransientDataAccessResourceException("first write during DB outage"))
                        .doThrow(new TransientDataAccessResourceException("second write during DB outage"))
                        .doCallRealMethod().when(runs).findById(runId);
                return new ExternalGateHttpResponse(201,
                        Map.of("Location", "https://jenkins.example.test/queue/item/42"), "");
            });

            assertThatThrownBy(() -> dispatcher.poll(10))
                    .isInstanceOf(TransientDataAccessResourceException.class)
                    .hasMessage("second write during DB outage");
            assertThat(gateStatus()).isEqualTo("DISPATCHING");
            assertThat(queue.findDispatchable(owner, runId)).isPresent();
            dispatcher.poll(10);
            dispatcher.poll(10);
        }

        assertThat(posts.get()).isEqualTo(1);
        assertThat(gateStatus()).isEqualTo("DELIVERY_UNKNOWN");
        assertThat(queue.findDispatchable(owner, runId)).isEmpty();
        assertThat(jdbc.queryForObject("""
                SELECT observation FROM external_gate_exchange WHERE execution_id=? AND exchange_type='TRIGGER'
                """, String.class, gateId)).isEqualTo("DELIVERY_UNKNOWN");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='external_gate_delivery_unknown'
                """, Integer.class, runId)).isEqualTo(1);
        assertThat(dispatchRetry.retryDispatch(gateId, "operator").getStatus().name())
                .isEqualTo("DISPATCH_PENDING");
    }

    @Test
    void ambiguousPostIsNeverResentAndEventuallyTimesOutOnItsOwner() {
        preparePollingGate();
        var posts = new AtomicInteger();
        when(transport.execute(any(), any())).thenAnswer(call -> {
            var request = call.getArgument(0, ExternalGateHttpRequest.class);
            if (request.method().equals("GET")) return new ExternalGateHttpResponse(404, Map.of(), "");
            posts.incrementAndGet();
            throw new ExternalGateTransportException("response timeout", true, null);
        });
        var owner = new Identity(workerId, workerIncarnation);
        var work = queue.findDispatchable(owner, runId).orElseThrow().fence();
        try (var worker = workerContext()) {
            var runtime = worker.getBean(OwnedExternalGateWorker.class);
            runtime.process(work);
            assertThat(gateStatus()).isEqualTo("DELIVERY_UNKNOWN");
            runtime.process(work);
            assertThat(queue.findDispatchable(owner, runId)).isEmpty();
            jdbc.update("UPDATE external_gate_execution SET deadline_at=clock_timestamp()-interval '1 second' WHERE id=?",
                    gateId);
            runtime.process(work);
            runtime.process(work);
        }
        assertThat(posts.get()).isEqualTo(1);
        assertThat(gateStatus()).isEqualTo("TIMED_OUT");
        assertThat(jdbc.queryForObject("SELECT current_node_id FROM runs WHERE id=?", String.class, runId)).isEqualTo("failed");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='external_gate_timed_out'",
                Integer.class, runId)).isEqualTo(1);
    }

    @Test
    void savedPollResultSurvivesItsDeadlineAndTheOldIncarnation() {
        preparePollingGate();
        jdbc.update("""
                UPDATE external_gate_execution SET status='WAITING',external_phase='BUILD',
                    external_locator='https://jenkins.example.test/job/test/42' WHERE id=?
                """, gateId);
        makePollDue();
        when(transport.execute(any(), any())).thenReturn(new ExternalGateHttpResponse(200, Map.of(),
                "{\"number\":42,\"building\":false,\"result\":\"SUCCESS\"}"));
        when(secrets.resolve("unused")).thenReturn("stub".getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .thenThrow(new TransientDataAccessResourceException("after saving the terminal poll"))
                .thenReturn("stub".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var owner = new Identity(workerId, workerIncarnation);
        var first = queue.findOwnedDueExternalGatePolls(owner, null, 10).getFirst();
        try (var worker = workerContext()) {
            var runtime = worker.getBean(OwnedExternalGateWorker.class);
            runtime.poll(first);
            runtime.process(first);
            assertThat(gateStatus()).isEqualTo("RESOLVING");
            var replacement = new Identity(workerId, UUID.randomUUID());
            jdbc.update("UPDATE run_workers SET incarnation_id=? WHERE worker_id=?", replacement.incarnationId(), workerId);
            jdbc.update("UPDATE external_gate_execution SET deadline_at=clock_timestamp()-interval '1 second' WHERE id=?",
                    gateId);
            runtime.process(first);
            assertThat(gateStatus()).isEqualTo("RESOLVING");
            gateDispatcher(replacement, runtime).poll(10);
        }
        assertThat(gateStatus()).isEqualTo("RESOLVED");
        verify(transport).execute(any(), any());
    }

    @Test
    void callbackAcceptedDuringAnUncertainPostWinsAtTheCurrentOwner() {
        jdbc.update("UPDATE external_gate_execution SET status='DISPATCH_PENDING',callback_url=? WHERE id=?",
                "https://api.example.test/callback", gateId);
        jdbc.update("UPDATE run_external_gate_binding SET config_yaml=config_yaml || ? WHERE run_id=?", """
                request:
                  parameters:
                    - name: RETURN_URL
                      value: '${gate.callback_url}'
                      in: body
                """, runId);
        jdbc.update("UPDATE run_workers SET state='READY' WHERE worker_id=?", workerId);
        var posts = new AtomicInteger();
        when(transport.execute(any(), any())).thenAnswer(call -> {
            var request = call.getArgument(0, ExternalGateHttpRequest.class);
            if (request.method().equals("GET")) return new ExternalGateHttpResponse(404, Map.of(), "");
            posts.incrementAndGet();
            assertThat(deliverGenericReceipt("arrived-during-post", "success")).isEqualTo("accepted");
            throw new ExternalGateTransportException("response timeout", true, null);
        });
        var owner = new Identity(workerId, workerIncarnation);
        var work = queue.findDispatchable(owner, runId).orElseThrow().fence();
        try (var worker = workerContext()) {
            worker.getBean(OwnedExternalGateWorker.class).process(work);
            worker.getBean(OwnedExternalGateWorker.class).process(work);
        }
        assertThat(posts.get()).isEqualTo(1);
        assertThat(gateStatus()).isEqualTo("RESOLVED");
        assertThat(jdbc.queryForObject("""
                SELECT e.dedupe_key FROM external_gate_execution g JOIN external_gate_exchange e ON e.id=g.terminal_exchange_id
                WHERE g.id=? AND e.direction='INBOUND'
                """, String.class, gateId)).isEqualTo("arrived-during-post");
    }

    @Test
    void ownerCompletesStopWithoutApplyingOrDiscardingTheAcceptedExternalGateResult() {
        assertThat(deliverGenericReceipt("before-stop", "success")).isEqualTo("accepted");
        jdbc.update("UPDATE run_workers SET state='READY' WHERE worker_id=?", workerId);
        var owner = new Identity(workerId, workerIncarnation);
        var finalizer = new OwnedRunStopFinalizer(queue, runs, gateInputs, work -> Optional.empty(),
                stopTransitions::finishStoppedCommand, runRecovery::completeOwnedStop, transactions);
        var dispatcher = new OwnedRunDispatcher(owner, queue, () -> false, Runnable::run,
                work -> { throw new AssertionError("A stopping Run cannot apply the accepted callback"); },
                stop -> assertThat(finalizer.finishStop(stop)).isTrue());
        dispatcher.poll(10);
        assertThat(gateStatus()).isEqualTo("WAITING");
        jdbc.update("UPDATE runs SET status='STOPPING' WHERE id=?", runId);
        dispatcher.poll(10);
        assertThat(gateStatus()).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("SELECT status FROM runs WHERE id=?", String.class, runId)).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM external_gate_execution g JOIN external_gate_exchange e ON e.id=g.terminal_exchange_id
                WHERE g.id=? AND e.dedupe_key='before-stop' AND g.callback_result_json IS NOT NULL
                """, Integer.class, gateId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='transition_applied'",
                Integer.class, runId)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"STOPPING", "SUPERSEDED_ATTEMPT", "EXPIRED"})
    void manualRetryRejectsAGateThatTheOwnerCanNoLongerDispatch(String reason) {
        jdbc.update("""
                UPDATE external_gate_execution SET status='DELIVERY_UNKNOWN',error_code='DELIVERY_UNKNOWN',
                    dispatch_attempts=1 WHERE id=?
                """, gateId);
        switch (reason) {
            case "STOPPING" -> jdbc.update("UPDATE runs SET status='STOPPING' WHERE id=?", runId);
            case "SUPERSEDED_ATTEMPT" -> jdbc.update("""
                    INSERT INTO node_executions(id,run_id,node_id,node_kind,attempt_no,status,started_at,current_line)
                    VALUES (?,?,'gate','external_gate',2,'WAITING_EXTERNAL_GATE',now(),true)
                    """, UUID.randomUUID(), runId);
            case "EXPIRED" -> jdbc.update("""
                    UPDATE external_gate_execution SET deadline_at=clock_timestamp()-interval '1 second' WHERE id=?
                    """, gateId);
            default -> throw new AssertionError(reason);
        }

        assertThatThrownBy(() -> dispatchRetry.retryDispatch(gateId, "operator"))
                .isInstanceOf(ValidationException.class);
        assertThat(gateStatus()).isEqualTo("DELIVERY_UNKNOWN");
        assertThat(jdbc.queryForObject("SELECT dispatch_attempts FROM external_gate_execution WHERE id=?",
                Integer.class, gateId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='external_gate_dispatch_retried'
                """, Integer.class, runId)).isZero();
    }

    @Test
    void manualRetryQueuesTheCurrentAttemptWhileTheOwnerIsOfflineAndYieldsToItsCallback() {
        jdbc.update("""
                UPDATE external_gate_execution SET status='DELIVERY_UNKNOWN',error_code='DELIVERY_UNKNOWN',
                    dispatch_attempts=1 WHERE id=?
                """, gateId);

        dispatchRetry.retryDispatch(gateId, "operator");
        assertThat(gateStatus()).isEqualTo("DISPATCH_PENDING");
        assertThat(jdbc.queryForObject("SELECT dispatch_attempts FROM external_gate_execution WHERE id=?",
                Integer.class, gateId)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT actor_id FROM audit_events WHERE run_id=? AND event_type='external_gate_dispatch_retried'
                """, String.class, runId)).isEqualTo("operator");

        assertThat(deliverGenericReceipt("after-manual-retry", "success")).isEqualTo("accepted");
        assertThatThrownBy(() -> dispatchRetry.retryDispatch(gateId, "operator"))
                .isInstanceOf(ValidationException.class).hasMessageContaining("callback");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='external_gate_dispatch_retried'
                """, Integer.class, runId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT e.dedupe_key FROM external_gate_execution g JOIN external_gate_exchange e ON e.id=g.terminal_exchange_id
                WHERE g.id=? AND g.callback_result_json IS NOT NULL
                """, String.class, gateId)).isEqualTo("after-manual-retry");
        verify(transport, never()).execute(any(), any());
    }

    private OwnedRunDispatcher gateDispatcher(Identity owner, OwnedExternalGateWorker runtime) {
        return new OwnedRunDispatcher(owner, queue, () -> true, Runnable::run, dispatch -> {
            if (dispatch.stage() == RunWorkerQueueRepository.DispatchableRun.Stage.WAITING_EXTERNAL_GATE) {
                runtime.process(dispatch.fence());
            }
        }, stop -> { throw new AssertionError("Expected External Gate work"); });
    }

    private AnnotationConfigApplicationContext workerContext() {
        var worker = new AnnotationConfigApplicationContext();
        worker.setParent(workerServices);
        worker.register(ExternalGateWorkerFixture.class);
        worker.refresh();
        return worker;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement(proxyTargetClass = true)
    @Import({ExternalGateDispatchRecoveryRepositoryImpl.class, ExternalGateDispatchRecovery.class,
            RunRecoveryTxService.class, OwnedGateStopFinalization.class, OwnedGateInputState.class,
            ExternalAdapterRuntimeAccess.class, ExternalGateTerminalDecisionService.class,
            OwnedExternalGateCompletionTxService.class, RunNodeTransitionTxService.class,
            RevisitWorkspaceService.class, RunGitCommandRunner.class, GitOperationProperties.class,
            RunWorkspacePaths.class, WorkspaceFs.class, RunRepositoryWorkspaceService.class,
            ProcessExecutionConfiguration.class, WorkerWorkspaceFilesystemConfiguration.class})
    static class ExternalGateWorkerServicesFixture {}

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @Import({OwnedExternalGateCallbackResolver.class, OwnedExternalGateWork.class, OwnedExternalGateWorker.class})
    static class ExternalGateWorkerFixture {}

    @Test
    void unresolvedParameterFailsBeforeDispatchAndDoesNotRetry() {
        preparePollingGate();
        jdbc.update("UPDATE run_external_gate_binding SET config_yaml=config_yaml || ? WHERE run_id=?", """
                request:
                  parameters:
                    - name: CUSTOM
                      value: '${env.MISSING_TRIGGER_VALUE}'
                      in: body
                """, runId);

        assertTriggerPreparationFailed("TEMPLATE_VAR_UNRESOLVED");
    }

    @Test
    void unavailableSecretFailsGateInsteadOfSilentRetryLoop() {
        preparePollingGate();
        doThrow(new IllegalStateException("Secret not found")).when(secrets).resolve("unused");

        assertTriggerPreparationFailed("SECRET_UNAVAILABLE");
    }

    private void assertTriggerPreparationFailed(String code) {
        var owner = new Identity(workerId, workerIncarnation);
        var work = queue.findDispatchable(owner, runId).orElseThrow().fence();
        try (var worker = workerContext()) {
            var runtime = worker.getBean(OwnedExternalGateWorker.class);
            runtime.process(work);
            runtime.process(work);
        }
        verify(transport, never()).execute(any(), any());
        assertThat(gateStatus()).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("""
                SELECT error_code=? AND dispatch_attempts=0 AND next_dispatch_at IS NULL
                FROM external_gate_execution WHERE id=?
                """, Boolean.class, code, gateId)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM external_gate_exchange WHERE execution_id=?",
                Integer.class, gateId)).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM node_executions WHERE id=?", String.class, attemptId))
                .isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT error_code FROM node_executions WHERE id=?", String.class, attemptId))
                .isEqualTo(code);
        assertThat(jdbc.queryForObject("SELECT current_node_id FROM runs WHERE id=?", String.class, runId))
                .isEqualTo("failed");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='external_gate_technical_failure'
                """, Integer.class, runId)).isEqualTo(1);
    }

    @Test
    void providerErrorAfterPostDoesNotAutomaticallyStartAnotherJob() {
        preparePollingGate();
        var posts = new AtomicInteger();
        when(transport.execute(any(), any())).thenAnswer(call -> {
            var request = call.getArgument(0, ExternalGateHttpRequest.class);
            if (request.method().equals("GET")) return new ExternalGateHttpResponse(404, Map.of(), "");
            assertThat(request.method()).isEqualTo("POST");
            posts.incrementAndGet();
            assertThat(gateStatus()).isEqualTo("DISPATCHING");
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM external_gate_exchange WHERE execution_id=? AND exchange_type='TRIGGER'
                      AND observation='PENDING'
                    """, Integer.class, gateId)).isEqualTo(1);
            return new ExternalGateHttpResponse(503, Map.of(), "unavailable");
        });
        var owner = new Identity(workerId, workerIncarnation);
        var work = queue.findDispatchable(owner, runId).orElseThrow().fence();
        try (var worker = workerContext()) {
            var runtime = worker.getBean(OwnedExternalGateWorker.class);
            runtime.process(work);
            runtime.process(work);
            assertThat(queue.findDispatchable(owner, runId)).isEmpty();
        }
        assertThat(posts.get()).isEqualTo(1);
        assertThat(gateStatus()).isEqualTo("DELIVERY_UNKNOWN");
        assertThat(jdbc.queryForObject("""
                SELECT error_code='DELIVERY_UNKNOWN' AND dispatch_attempts=1 AND next_dispatch_at IS NULL
                FROM external_gate_execution WHERE id=?
                """, Boolean.class, gateId)).isTrue();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM external_gate_exchange WHERE execution_id=? AND exchange_type='TRIGGER'
                  AND observation='DELIVERY_UNKNOWN' AND response_code=503
                """, Integer.class, gateId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM runs WHERE id=?", String.class, runId))
                .isEqualTo("WAITING_EXTERNAL_GATE");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='external_gate_delivery_unknown'
                """, Integer.class, runId)).isEqualTo(1);
    }

    private void makePollDue() {
        jdbc.update("UPDATE external_gate_execution SET next_poll_at=clock_timestamp()-interval '1 second' WHERE id=?",
                gateId);
    }

    private String gateStatus() {
        return jdbc.queryForObject("SELECT status FROM external_gate_execution WHERE id=?", String.class, gateId);
    }

    private void preparePollingGate() {
        jdbc.update("""
                UPDATE external_adapter_config SET completion_mode='POLLING',
                    callback_token_hash=NULL,callback_token_issued_at=NULL WHERE id=?
                """, adapterId);
        jdbc.update("""
                UPDATE run_external_gate_binding SET completion_mode='POLLING',completion_timeout_seconds=600
                WHERE run_id=?
                """, runId);
        jdbc.update("""
                UPDATE external_gate_execution SET completion_mode='POLLING',status='DISPATCH_PENDING',
                    next_dispatch_at=NULL WHERE id=?
                """, gateId);
        jdbc.update("UPDATE run_workers SET state='READY' WHERE worker_id=?", workerId);
    }

    private String deliverGenericReceipt(String event, String outcome) {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set(HttpHeaders.AUTHORIZATION, callbackToken);
        headers.set("X-HGSDLC-Event-Id", event);
        var response = http.exchange("/api/external-gates/callback/{runId}/{gateId}", HttpMethod.POST,
                new HttpEntity<>("{\"status\":\"" + outcome + "\"}", headers), JsonNode.class, runId, gateId);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        return response.getBody().at("/data/result").asText();
    }

    private OwnedExternalGateCallbackResolver newOwnerResolver() {
        return workerServices.getAutowireCapableBeanFactory().createBean(OwnedExternalGateCallbackResolver.class);
    }

}
