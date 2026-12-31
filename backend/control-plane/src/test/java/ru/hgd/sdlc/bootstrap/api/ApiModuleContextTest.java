package ru.hgd.sdlc.bootstrap.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.actuate.beans.BeansEndpoint;
import org.springframework.boot.actuate.web.mappings.servlet.DispatcherServletsMappingDescriptionProvider;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ApplicationContext;
import org.springframework.data.repository.core.support.RepositoryFactoryInformation;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.application.assistant.port.out.AssistantEventPublisher;
import ru.hgd.sdlc.application.execution.port.in.DebugContinuationOptions;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.application.execution.port.out.AiNodeExecutionSettings;
import ru.hgd.sdlc.application.execution.port.out.RunGitIdentitySettings;
import ru.hgd.sdlc.application.execution.port.out.RunEventPublisher;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerAdapter;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceRootProvider;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;
import ru.hgd.sdlc.application.execution.service.RunWorkerWakeRouter;
import ru.hgd.sdlc.application.serverstate.port.out.LocalWorkerObservability;
import ru.hgd.sdlc.eventstream.PostgresNotificationReceiver;
import ru.hgd.sdlc.eventstream.RunEventFeed;
import ru.hgd.sdlc.eventstream.AssistantNotificationFeed;
import ru.hgd.sdlc.scheduler.SchedulerEngine;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.execution.port.out.DebugContinuationRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.FailureSnapshotRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunCreationRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkspaceCleanupLogRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.RecoveryProblem;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.RecoveryProblemCode;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.DebugContinuationRequest;
import ru.hgd.sdlc.application.execution.service.FrozenDebugContinuation;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.ReworkCheckpointReader;
import ru.hgd.sdlc.application.project.port.in.ProjectAccess;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.ExecutionSettingsSnapshotReader;
import ru.hgd.sdlc.application.settings.port.out.ScmProviderConfigRepository;
import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;
import ru.hgd.sdlc.bootstrap.ApiApplication;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.publication.PublicationApproval;
import ru.hgd.sdlc.domain.publication.PublicationDecision;
import ru.hgd.sdlc.domain.publication.PublicationEntityType;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.execution.DebugContinuationEntity;
import ru.hgd.sdlc.domain.execution.DebugContinuationStatus;
import ru.hgd.sdlc.domain.execution.FailureSnapshotOperationEntity;
import ru.hgd.sdlc.domain.execution.FailureSnapshotStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.RunWorkspaceCleanupLogEntity;
import ru.hgd.sdlc.domain.execution.WorkspaceCleanupReason;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.domain.webhook.OutboundHookRecordEntity;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import javax.sql.DataSource;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ApiModuleContextTest {
    @Test
    void productionMainStartsApiWithAuthAndWorkerDirectory() throws Exception {
        assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "PostgreSQL requires Docker");
        try (var database = new PostgreSQLContainer<>("postgres:16-alpine")) {
            database.start();
            assertProductionMainStartsApiWithAuthAndWorkerDirectory(database);
            assertProductionMainCanonicalizesRoleWithSchedulerDisabled(database);
        }
    }

    private static void assertProductionMainStartsApiWithAuthAndWorkerDirectory(PostgreSQLContainer<?> database) throws Exception {
        var application = SpringApplication.from(ApiApplication::main).run(
                "--server.address=127.0.0.1",
                "--runtime.external-gate.secret-store-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                "--server.port=0",
                "--spring.datasource.url=" + database.getJdbcUrl(),
                "--spring.datasource.username=" + database.getUsername(),
                "--spring.datasource.password=" + database.getPassword(),
                "--spring.jpa.hibernate.ddl-auto=validate",
                "--spring.config.import=classpath:scm-defaults.properties",
                "--hgsdlc.worker.execution-profile-key=api-context",
                "--hgsdlc.worker.operator-recovery-enabled=true",
                "--management.endpoint.health.probes.enabled=true",
                "--management.endpoint.health.group.readiness.include=readinessState,db,workerWriterFence",
                "--app.version=99.1.0",
                "--auth.initialization.mode=seed",
                "--auth.seed-users[0].username=role_test_admin",
                "--auth.seed-users[0].display-name=Role test admin",
                "--auth.seed-users[0].password=role-test-password",
                "--auth.seed-users[0].global-role=ADMIN",
                "--auth.seed-users[1].username=role_test_member",
                "--auth.seed-users[1].display-name=Role test member",
                "--auth.seed-users[1].password=role-test-password",
                "--auth.seed-users[1].team-role=TEAM_MEMBER",
                "--auth.seed-users[2].username=role_test_po",
                "--auth.seed-users[2].display-name=Role test product owner",
                "--auth.seed-users[2].password=role-test-password",
                "--auth.seed-users[2].team-role=PRODUCT_OWNER");
        try (var context = (ServletWebServerApplicationContext) application.getApplicationContext()) {
            assertSharedApiComposition(context);
            assertThat(context.getBeansOfType(SchedulerEngine.class)).hasSize(1);
            assertThat(context.getBean(SchedulerEngine.class).isRunning()).isTrue();
            assertThat(context.getBean(JobRegistry.class).registrations()).isEmpty();
            assertThat(context.getBeansOfType(ScheduledJobHandler.class).values())
                    .extracting(ScheduledJobHandler::job)
                    .containsExactlyInAnyOrder(SchedulerJobName.RUN_SCHEDULE_DISPATCH,
                            SchedulerJobName.CATALOG_PR_QUEUE, SchedulerJobName.ASSISTANT_CHAT_EXPIRY,
                            SchedulerJobName.SYSTEM_DATA_PRUNE, SchedulerJobName.BENCHMARK_REPORT,
                            SchedulerJobName.USER_ACTIVITY_CLEANUP,
                            SchedulerJobName.NOTIFICATION_DELIVERY, SchedulerJobName.SCHEDULER_WORKER_SYNC,
                            SchedulerJobName.RUN_RETENTION_PURGE);
            assertThat(context.getEnvironment().getRequiredProperty("hgsdlc.application.role")).isEqualTo("api");
            var loader = ApiApplication.class.getClassLoader();
            assertThat(loader.getResource("ru/hgd/sdlc/domain/execution/RunEntity.class")).isNotNull();
            assertThat(loader.getResource("ru/hgd/sdlc/bootstrap/HgdSdlcApplication.class")).isNull();
            assertThat(loader.getResource("ru/hgd/sdlc/adapters/plugin/shared/WorkerRunProcesses.class")).isNull();

            String base = "http://127.0.0.1:" + context.getWebServer().getPort();
            var http = new TestRestTemplate();
            var mapper = context.getBean(ObjectMapper.class);
            var readiness = http.getForEntity(base + "/actuator/health/readiness", String.class);
            assertThat(readiness.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(mapper.readTree(readiness.getBody()).path("status").asText()).isEqualTo("UP");

            var headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            var session = http.postForEntity(base + "/api/auth/login", new HttpEntity<>("""
                    {"username":"role_test_admin","password":"role-test-password"}
                    """, headers), String.class);
            assertThat(session.getStatusCode()).isEqualTo(HttpStatus.OK);
            String token = mapper.readTree(session.getBody()).at("/data/token").asText();
            assertThat(token).isNotBlank();
            headers.setBearerAuth(token);

            var internalOwnerHeaders = new HttpHeaders();
            internalOwnerHeaders.setBearerAuth(token);
            internalOwnerHeaders.set("X-HGSDLC-Worker-Protocol-Version", "1");
            internalOwnerHeaders.set("X-HGSDLC-Worker-Id", "addressed-worker");
            internalOwnerHeaders.set("X-HGSDLC-Worker-Incarnation", UUID.randomUUID().toString());
            var ownerDisk = http.exchange(base + "/internal/worker/observability/disk", HttpMethod.GET,
                    new HttpEntity<>(internalOwnerHeaders), String.class);
            assertThat(ownerDisk.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(ownerDisk.getHeaders().getFirst("X-HGSDLC-Worker-Protocol-Version")).isNull();
            assertThat(mapper.readTree(ownerDisk.getBody()).path("status").asText()).isEqualTo("error");
            assertThat(mapper.readTree(ownerDisk.getBody()).at("/error/code").asText()).isEqualTo("not_found");
            assertThat(mapper.readTree(ownerDisk.getBody()).at("/error/message").asText())
                    .contains("internal/worker/observability/disk");

            var directory = http.exchange(base + "/api/runtime/server-state/workers", HttpMethod.GET,
                    new HttpEntity<>(headers), String.class);
            assertThat(directory.getStatusCode()).isEqualTo(HttpStatus.OK);
            var body = mapper.readTree(directory.getBody()).path("data");
            assertThat(body.path("selection_required").asBoolean()).isTrue();
            assertThat(body.path("workers").isEmpty()).isTrue();

            var repair = http.exchange(base + "/api/settings/catalog/repair", HttpMethod.PUT,
                    new HttpEntity<>("{}", headers), String.class);
            assertThat(repair.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(mapper.readTree(repair.getBody()).at("/data/status").asText()).isEqualTo("completed");
            var invalidRepair = http.exchange(base + "/api/settings/catalog/repair", HttpMethod.PUT,
                    new HttpEntity<>("""
                            {"mode":"invalid"}
                            """, headers), String.class);
            assertThat(invalidRepair.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

            var unavailableLogs = http.exchange(base + "/api/app-logs/stream?worker_id=offline-worker",
                    HttpMethod.GET, new HttpEntity<>(headers), String.class);
            assertThat(unavailableLogs.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

            var acp = http.exchange(base + "/api/runtime/acp/processes?worker_id=offline-worker",
                    HttpMethod.GET, new HttpEntity<>(headers), String.class);
            assertThat(acp.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

            var cleanup = http.exchange(base + "/api/runtime/workspace-cleanup",
                    HttpMethod.GET, new HttpEntity<>(headers), String.class);
            assertThat(cleanup.getStatusCode()).isEqualTo(HttpStatus.OK);
            var cleanupData = mapper.readTree(cleanup.getBody()).path("data");
            assertThat(cleanupData.path("log").isArray()).isTrue();
            assertThat(cleanupData.path("disk").isNull()).isTrue();

            var updatedRuntime = http.exchange(base + "/api/settings/runtime", HttpMethod.PUT,
                    new HttpEntity<>("""
                            {"server_metric_interval_seconds":25}
                            """, headers), String.class);
            assertThat(updatedRuntime.getStatusCode()).as("Runtime settings %s", updatedRuntime.getBody())
                    .isEqualTo(HttpStatus.OK);
            var runtimeSettings = http.exchange(base + "/api/settings/runtime", HttpMethod.GET,
                    new HttpEntity<>(headers), String.class);
            assertThat(runtimeSettings.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(mapper.readTree(runtimeSettings.getBody()).at("/data/server_metric_interval_seconds").asInt())
                    .isEqualTo(25);

            var version = http.exchange(base + "/api/system/version", HttpMethod.GET,
                    new HttpEntity<>(headers), String.class);
            assertThat(version.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(mapper.readTree(version.getBody()).at("/data/version").asText()).isEqualTo("99.1.0");

            HttpHeaders teamMember = assertTeamAndUserManagement(http, mapper, base, headers);

            var purgePreview = http.postForEntity(base + "/api/runs/purge", new HttpEntity<>("""
                    {"delete_before":"1990-01-01T00:00:00Z","dry_run":true}
                    """, headers), String.class);
            assertThat(purgePreview.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(mapper.readTree(purgePreview.getBody()).at("/data/candidate_run_count").asInt(-1)).isZero();

            UUID projectId = createLaunchInputs(context);
            assertLaunchProfiles(http, mapper, base, headers, projectId);
            assertSettingsCatalogAndApiKeys(http, mapper, base, headers, projectId);
            assertMcpSettings(http, mapper, base, headers, projectId);
            var overview = http.exchange(base + "/api/overview", HttpMethod.GET, new HttpEntity<>(headers), String.class);
            assertThat(overview.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(mapper.readTree(overview.getBody()).at("/data/metrics/active_runs").isIntegralNumber()).isTrue();
            var analytics = http.exchange(base + "/api/analytics/options", HttpMethod.GET, new HttpEntity<>(headers), String.class);
            assertThat(analytics.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertScmProviderSettings(http, mapper, base, headers);
            assertScheduleManagement(http, mapper, base, headers, projectId);
            var adapterSettings = http.exchange(base + "/api/projects/" + projectId
                    + "/external-gates/adapters/callback-info", HttpMethod.GET, new HttpEntity<>(headers), String.class);
            assertThat(adapterSettings.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(mapper.readTree(adapterSettings.getBody()).at("/data/public_base_url").isTextual()).isTrue();
            var projects = http.exchange(base + "/api/projects", HttpMethod.GET, new HttpEntity<>(headers), String.class);
            assertThat(projects.getStatusCode()).isEqualTo(HttpStatus.OK);
            var project = mapper.readTree(projects.getBody()).at("/data/0");
            assertThat(project.path("id").asText()).isEqualTo(projectId.toString());
            assertThat(project.at("/repositories/0/alias").asText()).isEqualTo("main");

            var flows = http.exchange(base + "/api/flows", HttpMethod.GET, new HttpEntity<>(headers), String.class);
            assertThat(flows.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(mapper.readTree(flows.getBody()).at("/data/0/canonical_name").asText()).isEqualTo("flow@1.0");
            var flow = http.exchange(base + "/api/flows/flow", HttpMethod.GET, new HttpEntity<>(headers), String.class);
            assertThat(flow.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(mapper.readTree(flow.getBody()).at("/data/canonical_name").asText()).isEqualTo("flow@1.0");

            var preflight = http.postForEntity(base + "/api/runs/model-preflight", new HttpEntity<>(
                    """
                    {"project_id":"%s","flow_canonical_name":"flow@1.0"}
                    """.formatted(projectId), headers), String.class);
            assertThat(preflight.getStatusCode()).as("Model preflight response %s", preflight.getBody())
                    .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(mapper.readTree(preflight.getBody()).at("/error/code").asText())
                    .isEqualTo("CODING_AGENT_MODEL_CATALOG_UNAVAILABLE");

            createPreflightFlow(context);
            var mcp = http.postForEntity(base + "/api/runs/mcp-preflight", new HttpEntity<>(
                    """
                    {"project_id":"%s","flow_canonical_name":"preflight@1.0"}
                    """.formatted(projectId), headers), String.class);
            assertThat(mcp.getStatusCode()).as("MCP preflight response %s", mcp.getBody()).isEqualTo(HttpStatus.OK);
            var mcpIssue = mapper.readTree(mcp.getBody()).at("/data/0");
            assertThat(mcpIssue.path("node_id").asText()).isEqualTo("build");
            assertThat(mcpIssue.path("code").asText()).isEqualTo("MCP_REF_NOT_FOUND");

            var externalGate = http.exchange(base + "/api/runs/external-gate-preflight"
                    + "?project_id=" + projectId + "&flow_canonical_name=preflight@1.0",
                    HttpMethod.GET, new HttpEntity<>(headers), String.class);
            assertThat(externalGate.getStatusCode()).as("External gate preflight response %s", externalGate.getBody())
                    .isEqualTo(HttpStatus.OK);
            var missingGate = mapper.readTree(externalGate.getBody()).at("/data/0");
            assertThat(missingGate.path("node_id").asText()).isEqualTo("gate");
            assertThat(missingGate.path("adapter_type").asText()).isEqualTo("jenkins");
            assertThat(missingGate.path("status").asText()).isEqualTo("missing");
            assertThat(missingGate.path("active_adapters")).isEmpty();

            headers.set("Idempotency-Key", UUID.randomUUID().toString());
            var launch = http.postForEntity(base + "/api/runs", new HttpEntity<>("""
                    {"project_id":"%s","flow_canonical_name":"flow@1.0","feature_request":"Run a check",
                     "ai_session_mode":"isolated_attempt_sessions","publish_mode":"local"}
                    """.formatted(projectId), headers), String.class);
            assertThat(launch.getStatusCode()).as("Run launch response %s", launch.getBody())
                    .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(mapper.readTree(launch.getBody()).at("/error/code").asText())
                    .isEqualTo("run_worker_unavailable");

            try (var connection = context.getBean(DataSource.class).getConnection();
                    var statement = connection.createStatement();
                    var counts = statement.executeQuery("""
                            SELECT (SELECT COUNT(*) FROM runs), (SELECT COUNT(*) FROM idempotency_keys)
                            """)) {
                assertThat(counts.next()).isTrue();
                assertThat(counts.getLong(1)).isZero();
                assertThat(counts.getLong(2)).isZero();
            }

            assertAgentCatalogAuthoring(http, mapper, base, headers);

            UUID runId = UUID.randomUUID();
            String workerId = "read-test-worker";
            var registration = new Registration(new Identity(workerId, UUID.randomUUID()),
                    URI.create("http://worker.test"), "/tmp/api-read-test", "api-context", 1);
            assertThat(context.getBean(WorkerRegistryRepository.class).insertStarting(registration)).isTrue();
            assertBenchmarkReads(context, http, mapper, base, headers, teamMember, projectId, workerId);
            var transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            var runs = context.getBean(OwnedRunCreationRepository.class);
            transactions.executeWithoutResult(status -> runs.insertRun(RunEntity.builder().id(runId).projectId(projectId)
                    .status(RunStatus.CREATED).flowCanonicalName("flow@1.0").targetBranch("main")
                    .flowSnapshotJson("{}").currentNodeId("complete").featureRequest("Run a check")
                    .createdBy("role_test_admin").createdAt(Instant.now()).build(), workerId));
            assertCleanupLog(context.getBean(RunWorkspaceCleanupLogRepository.class), http, mapper, base, teamMember,
                    runId, workerId);
            assertOutboundWebhooks(context, http, mapper, base, headers, teamMember, projectId, runId);
            var detail = http.exchange(base + "/api/runs/" + runId, HttpMethod.GET,
                    new HttpEntity<>(headers), String.class);
            assertThat(detail.getStatusCode()).as("Run detail response %s", detail.getBody()).isEqualTo(HttpStatus.OK);
            var runDetail = mapper.readTree(detail.getBody()).path("data");
            assertThat(runDetail.path("run_id").asText()).isEqualTo(runId.toString());
            assertThat(runDetail.path("worker_id").asText()).isEqualTo(workerId);

            var launchParams = http.exchange(base + "/api/runs/" + runId + "/launch-params", HttpMethod.GET,
                    new HttpEntity<>(headers), String.class);
            assertThat(launchParams.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(mapper.readTree(launchParams.getBody()).at("/data/feature_request").asText())
                    .isEqualTo("Run a check");

            var runCount = http.exchange(base + "/api/runs/count?project_id=" + projectId, HttpMethod.GET,
                    new HttpEntity<>(headers), String.class);
            assertThat(runCount.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(mapper.readTree(runCount.getBody()).at("/data/count").asLong()).isEqualTo(1);

            var audit = http.exchange(base + "/api/runs/" + runId + "/audit", HttpMethod.GET,
                    new HttpEntity<>(headers), String.class);
            assertThat(audit.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(mapper.readTree(audit.getBody()).path("data").isEmpty()).isTrue();

            String cancelUrl = base + "/api/runs/" + runId + "/cancel";
            var unauthenticated = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(cancelUrl))
                    .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.discarding());
            assertThat(unauthenticated.statusCode()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
            for (int attempt = 0; attempt < 2; attempt++) {
                var cancel = http.postForEntity(cancelUrl, new HttpEntity<>(headers), String.class);
                assertThat(cancel.getStatusCode()).as("Cancel response %s", cancel.getBody())
                        .isEqualTo(HttpStatus.ACCEPTED);
                assertThat(mapper.readTree(cancel.getBody()).at("/data/status").asText()).isEqualTo("stopping");
            }
            var stopAudit = http.exchange(base + "/api/runs/" + runId + "/audit", HttpMethod.GET,
                    new HttpEntity<>(headers), String.class);
            var events = mapper.readTree(stopAudit.getBody()).path("data");
            assertThat(events).hasSize(1);
            assertThat(events.get(0).path("event_type").asText()).isEqualTo("run_stop_requested");
            assertThat(events.get(0).path("actor_id").asText()).isEqualTo("role_test_admin");

            UUID publishingId = UUID.randomUUID();
            transactions.executeWithoutResult(status -> runs.insertRun(RunEntity.builder().id(publishingId)
                    .projectId(projectId).status(RunStatus.RUNNING).flowCanonicalName("flow@1.0")
                    .targetBranch("main").flowSnapshotJson("{}").debugMode(true).publishStatus(RunPublishStatus.RUNNING)
                    .currentNodeId("complete").featureRequest("Run a check").createdBy("role_test_admin")
                    .createdAt(Instant.now()).build(), workerId));
            var publishingCancel = http.postForEntity(base + "/api/runs/" + publishingId + "/cancel",
                    new HttpEntity<>(headers), String.class);
            assertThat(publishingCancel.getStatusCode()).as("Cancel publishing response %s", publishingCancel.getBody())
                    .isEqualTo(HttpStatus.CONFLICT);
            assertThat(mapper.readTree(publishingCancel.getBody()).at("/error/message").asText())
                    .isEqualTo("PUBLISH_ALREADY_STARTED");

            var external = http.exchange(base + "/api/runs/" + runId + "/external-gates", HttpMethod.GET,
                    new HttpEntity<>(headers), String.class);
            assertThat(external.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(mapper.readTree(external.getBody()).at("/data").isEmpty()).isTrue();
            UUID unknown = UUID.randomUUID();
            var retryExternal = http.postForEntity(base + "/api/external-gates/executions/" + unknown
                    + "/retry-dispatch", new HttpEntity<>(headers), String.class);
            assertThat(retryExternal.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(mapper.readTree(retryExternal.getBody()).at("/error/message").asText())
                    .isEqualTo("External gate execution not found: " + unknown);

            assertWorkerShutdownAndDrain(context.getBean(WorkerRegistryRepository.class), http, mapper,
                    base, headers);
            assertFailureSnapshotReceipts(context, http, mapper, base, headers, runId);
            assertDebugContinuationReceipts(context, http, mapper, base, headers, runId);
            assertRunContinuation(context, http, mapper, base, headers, projectId, transactions);
            checkPublicationModeration(context, http, mapper, base, headers);
            assertWorkerRecovery(context.getBean(WorkerRegistryRepository.class), http, mapper, base, headers, teamMember);
        }
    }

    private static void assertProductionMainCanonicalizesRoleWithSchedulerDisabled(PostgreSQLContainer<?> database)
            throws Exception {
        var application = SpringApplication.from(ApiApplication::main).run(
                "--hgsdlc.application.role= API ",
                "--hgsdlc.scheduler.enabled=false",
                "--hgsdlc.worker.local-wake-enabled=true",
                "--hgsdlc.worker.local-control-enabled=true",
                "--hgsdlc.worker.operator-recovery-enabled=true",
                "--server.address=127.0.0.1", "--server.port=0",
                "--spring.datasource.url=" + database.getJdbcUrl(),
                "--spring.datasource.username=" + database.getUsername(),
                "--spring.datasource.password=" + database.getPassword(),
                "--spring.jpa.hibernate.ddl-auto=validate",
                "--spring.config.import=classpath:scm-defaults.properties",
                "--hgsdlc.worker.execution-profile-key=api-context",
                "--app.version=99.1.0",
                "--auth.initialization.mode=seed",
                "--runtime.external-gate.secret-store-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=");
        try (var context = (ServletWebServerApplicationContext) application.getApplicationContext()) {
            assertSharedApiComposition(context);
            assertThat(context.getBeansOfType(SchedulerEngine.class)).isEmpty();
            assertThat(context.getBeansOfType(ScheduledJobHandler.class)).isEmpty();
            assertThat(context.getBean(JobRegistry.class).registrations()).isEmpty();
        }
    }

    private static void assertSharedApiComposition(ServletWebServerApplicationContext context) throws Exception {
        assertThat(context.getEnvironment().getRequiredProperty("hgsdlc.application.role")).isEqualTo("api");
        assertThat(context.getBeansOfType(RuntimeStartupAdmission.class)).hasSize(1);
        assertThat(context.getBeansOfType(ProjectAccess.class)).containsOnlyKeys("projectAuthorization");
        assertThat(context.getBean(RuntimeStartupAdmission.class).isReady()).isTrue();
        assertThat(context.getBeansOfType(DataSource.class)).containsOnlyKeys("dataSource");
        assertThat(context.getBeansOfType(EntityManagerFactory.class)).containsOnlyKeys("entityManagerFactory");
        var entities = context.getBean(EntityManagerFactory.class).getMetamodel().getEntities();
        // журнал действий читает и пишет свои строки через JDBC (AuditStore): в persistence unit платформы его нет
        assertThat(entities).hasSize(51);
        assertThat(context.getBeansOfType(PlatformTransactionManager.class)).containsOnlyKeys("transactionManager");
        assertThat(context.getBeansOfType(RepositoryFactoryInformation.class).values()).hasSize(50)
                .extracting(factory -> factory.getRepositoryInformation().getRepositoryInterface())
                .doesNotHaveDuplicates();
        var loader = ApiApplication.class.getClassLoader();
        assertThat(loader.getResource("ru/hgd/sdlc/application/execution/service/WorkerRegistrationSession.class")).isNull();
        assertThat(loader.getResource("ru/hgd/sdlc/application/execution/service/OwnedStepTransitions.class")).isNull();
        assertThat(loader.getResource("ru/hgd/sdlc/application/scheduling/WorkerSchedulerReceiver.class")).isNull();
        assertThat(context.getBeansOfType(LocalWorkerObservability.class)).isEmpty();
        assertThat(context.getBeansOfType(RunEventPublisher.class)).hasSize(1);
        assertThat(context.getBeansOfType(RunWorkerAdapter.class).values())
                .singleElement().isInstanceOf(RunWorkerWakeRouter.class);
        assertThat(context.getBeansOfType(DebugContinuationOptions.class)).containsOnlyKeys("routedDebugContinuationOptions");
        assertThat(context.getBeansOfType(ReworkCheckpointReader.class)).containsOnlyKeys("apiGateReworkCheckpointReader");
        assertThat(context.getBeansOfType(AssistantEventPublisher.class)).hasSize(1);
        assertThat(context.getBeansOfType(PostgresNotificationReceiver.class)).hasSize(1);
        assertThat(context.getBeansOfType(RunEventFeed.class)).hasSize(1);
        assertThat(context.getBeansOfType(AssistantNotificationFeed.class)).hasSize(1);
        assertThat(context.getBeansOfType(AcpProcessSettings.class)).isEmpty();
        assertThat(context.getBeansOfType(AiNodeExecutionSettings.class)).isEmpty();
        assertThat(context.getBeansOfType(RunGitIdentitySettings.class)).containsOnlyKeys("runGitIdentitySettings");
        var settings = context.getBean(SettingsService.class).getRuntimeSettings();
        assertThat(context.getBean(RunGitIdentitySettings.class).runtimeGitIdentity())
                .isEqualTo(new RunGitIdentitySettings.Identity(settings.localGitUsername(), settings.localGitEmail()));
        assertThat(context.getBeansOfType(WorkspaceRootProvider.class)).isEmpty();
        assertThat(context.getBeansOfType(ExecutionSettingsSnapshotReader.class)).isEmpty();
        assertThat(context.getBeansOfType(ScheduledTaskHolder.class)).allSatisfy((name, holder) ->
                assertThat(holder.getScheduledTasks()).isEmpty());
        assertThat(context.containsBean("localWorkerWakeSecurity")).isFalse();
        assertThat(context.containsBean("workerDrainSecurity")).isFalse();
        assertThat(context.containsBean("schedulerPrivateSecurity")).isFalse();
        var mappings = context.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
        assertThat(mappings.getHandlerMethods().values()).noneMatch(handler ->
                handler.getBeanType().getPackageName().startsWith("ru.hgd.sdlc.adapters.internal.worker"));

        if ("true".equals(System.getenv("HGSDLC_TEST_COMPOSITION_INVENTORY"))) {
            var mapper = context.getBean(ObjectMapper.class);
            var mode = "api,scheduler=" + context.getEnvironment().getRequiredProperty("hgsdlc.scheduler.enabled");
            System.out.println("COMPOSITION " + mode + " BEANS "
                    + mapper.writeValueAsString(new BeansEndpoint(context).beans()));
            System.out.println("COMPOSITION " + mode + " ROUTES "
                    + mapper.writeValueAsString(new DispatcherServletsMappingDescriptionProvider().describeMappings(context)));
            System.out.println("COMPOSITION " + mode + " ENTITIES "
                    + mapper.writeValueAsString(entities.stream().map(entity -> entity.getJavaType().getName()).sorted().toList()));
        }
    }

    private static void assertWorkerRecovery(WorkerRegistryRepository registry, TestRestTemplate http,
            ObjectMapper mapper, String base, HttpHeaders admin, HttpHeaders member) throws Exception {
        var worker = new Identity("recovery-target", UUID.randomUUID());
        UUID predecessor = UUID.randomUUID();
        UUID volume = UUID.randomUUID();
        var registration = new Registration(worker, URI.create("http://worker.test"),
                "/tmp/recovery-target", "api-context", 1, UUID.randomUUID());
        assertThat(registry.insertStarting(registration)).isTrue();
        var problem = new RecoveryProblem(RecoveryProblemCode.WAITING_FOR_PREVIOUS_WRITERS, volume,
                Set.of(predecessor), Set.of(predecessor));
        assertThat(registry.updateRecoveryProblem(worker, problem)).isTrue();

        String workersUrl = base + "/api/runtime/server-state/workers";
        String confirm = workersUrl + "/recovery/confirm";
        Map<String, Object> input = new java.util.HashMap<>(Map.of("worker_id", worker.workerId(),
                "incarnation_id", worker.incarnationId(), "predecessor_incarnation_id", predecessor, "comment", " "));
        assertThat(http.postForEntity(confirm, new HttpEntity<>(input, admin), String.class).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        input.put("comment", " Verified container exit ");
        assertThat(http.postForEntity(confirm, new HttpEntity<>(input, member), String.class).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        input.put("incarnation_id", UUID.randomUUID());
        assertThat(http.postForEntity(confirm, new HttpEntity<>(input, admin), String.class).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
        input.put("incarnation_id", worker.incarnationId());
        input.put("predecessor_incarnation_id", UUID.randomUUID());
        assertThat(http.postForEntity(confirm, new HttpEntity<>(input, admin), String.class).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
        input.put("predecessor_incarnation_id", predecessor);
        var accepted = http.postForEntity(confirm, new HttpEntity<>(input, admin), String.class);
        assertThat(accepted.getStatusCode()).isEqualTo(HttpStatus.OK);
        var decision = mapper.readTree(accepted.getBody()).path("data");
        assertThat(decision.path("comment").asText()).isEqualTo("Verified container exit");
        assertThat(decision.path("volume_id").asText()).isEqualTo(volume.toString());
        assertThat(decision.path("actor_name").asText()).isEqualTo("Role test admin");
        assertThat(registry.findByWorkerId(worker.workerId()).orElseThrow().state()).isEqualTo(State.STARTING);

        var directory = http.exchange(workersUrl, HttpMethod.GET, new HttpEntity<>(member), String.class);
        assertThat(mapper.readTree(directory.getBody()).at("/data/workers"))
                .filteredOn(row -> row.path("worker_id").asText().equals(worker.workerId()))
                .singleElement().satisfies(row -> {
                    assertThat(row.at("/recovery_problem/code").asText()).isEqualTo(problem.code().name());
                    assertThat(row.at("/recovery_problem/confirmable_predecessors").isMissingNode()).isTrue();
                    assertThat(row.has("recovery_confirmations")).isFalse();
                });
        assertThat(registry.recordSettingsApplied(worker, 0, 1)).isTrue();
        assertThat(registry.markReady(worker, 0)).isTrue();
        var repeated = http.postForEntity(confirm, new HttpEntity<>(input, admin), String.class);
        assertThat(repeated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(repeated.getBody()).path("data")).isEqualTo(decision);
    }

    private static void checkPublicationModeration(ApplicationContext context, TestRestTemplate http,
            ObjectMapper mapper, String base, HttpHeaders admin) throws Exception {
        var publications = context.getBean(PublicationRepository.class);
        for (String action : List.of("reject", "withdraw")) {
            String flowId = "publication-" + action;
            String yaml = """
                    id: %s
                    version: "1.0"
                    canonical_name: %s@1.0
                    title: Workflow publication review
                    status: published
                    start_node_id: complete
                    failure_node_id: complete
                    nodes:
                      - id: complete
                        title: Complete
                        type: terminal
                        execution_context: []
                        produced_artifacts: []
                        expected_mutations: []
                    """.formatted(flowId, flowId);
            var saveHeaders = new HttpHeaders();
            saveHeaders.putAll(admin);
            saveHeaders.set("Idempotency-Key", UUID.randomUUID().toString());
            String payload = mapper.writeValueAsString(Map.of("flow_id", flowId, "flow_yaml", yaml,
                    "coding_agent", "qwen", "platform_code", "BACK", "scope", "organization",
                    "resource_version", 0, "publish", true));
            var submitted = http.postForEntity(base + "/api/flows/" + flowId + "/save",
                    new HttpEntity<>(payload, saveHeaders), String.class);
            assertThat(submitted.getStatusCode()).as("Flow submission %s", submitted.getBody()).isEqualTo(HttpStatus.OK);
            var flow = mapper.readTree(submitted.getBody()).path("data");
            assertThat(flow.path("publication_status").asText()).isEqualTo("pending_approval");
            String version = flow.path("version").asText();
            var result = http.postForEntity(base + "/api/publications/flows/" + flowId + "/versions/" + version + "/" + action,
                    new HttpEntity<>("{\"reason\":\"Needs review\"}", admin), String.class);
            assertThat(result.getStatusCode()).as("Publication moderation %s", result.getBody()).isEqualTo(HttpStatus.OK);
            assertThat(mapper.readTree(result.getBody()).at("/data/publication_status").asText())
                    .isEqualTo(action.equals("reject") ? "rejected" : "draft");
            var request = publications.findRequestByEntityTypeAndEntityIdAndVersion(PublicationEntityType.FLOW, flowId, version)
                    .orElseThrow();
            assertThat(publications.findApprovalsByRequestIdOrderByCreatedAtDesc(request.getId()))
                    .extracting(PublicationApproval::getDecision)
                    .containsExactly(action.equals("reject") ? PublicationDecision.REJECT : PublicationDecision.WITHDRAW);
        }
        for (String entity : List.of("skills", "subagents")) {
            for (String action : List.of("reject", "withdraw")) {
                var result = http.postForEntity(base + "/api/publications/" + entity + "/missing/versions/1.0/" + action,
                        new HttpEntity<>(admin), String.class);
                assertThat(result.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
                assertThat(mapper.readTree(result.getBody()).at("/error/message").asText())
                        .startsWith("Publication request not found");
            }
        }
    }

    private static void assertDebugContinuationReceipts(ApplicationContext context, TestRestTemplate http,
            ObjectMapper mapper, String base, HttpHeaders headers, UUID runId) throws Exception {
        String run = base + "/api/runs/" + runId;
        var unavailable = http.exchange(run + "/debug-continuation/options", HttpMethod.GET,
                new HttpEntity<>(headers), String.class);
        assertThat(unavailable.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(mapper.readTree(unavailable.getBody()).at("/error/code").asText()).isEqualTo("run_worker_unavailable");

        String url = run + "/debug-continuations";
        UUID operation = UUID.randomUUID();
        UUID checkpoint = UUID.randomUUID();
        String key = UUID.randomUUID().toString();
        var json = context.getBean(JsonPayloads.class);
        String body = DebugContinuationRequest.body(json, checkpoint, 12, 6);
        Instant now = Instant.now();
        context.getBean(DebugContinuationRepository.class).save(DebugContinuationEntity.builder().id(operation)
                .runId(runId).requestKey(key).checkpointNodeExecutionId(checkpoint).draftResourceVersion(12)
                .frozenPayloadJson(json.toJson(new FrozenDebugContinuation(null, "{}", body)))
                .status(DebugContinuationStatus.COMMITTED).createdAt(now).updatedAt(now).build());

        headers.set("Idempotency-Key", key);
        var current = http.exchange(url + "/current", HttpMethod.GET, new HttpEntity<>(headers), String.class);
        var replay = http.postForEntity(url, new HttpEntity<>(body, headers), String.class);
        var retry = http.postForEntity(url + "/" + operation + "/retry", new HttpEntity<>(headers), String.class);
        for (var response : List.of(current, replay, retry)) {
            assertThat(response.getStatusCode()).as("Debug continuation response %s", response.getBody()).isEqualTo(HttpStatus.OK);
            assertThat(mapper.readTree(response.getBody()).at("/data/operation_id").asText()).isEqualTo(operation.toString());
            assertThat(mapper.readTree(response.getBody()).at("/data/status").asText()).isEqualTo("COMMITTED");
        }
        var changed = http.postForEntity(url, new HttpEntity<>(DebugContinuationRequest.body(json, checkpoint, 13, 6), headers), String.class);
        assertThat(changed.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(mapper.readTree(changed.getBody()).at("/error/message").asText()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
    }

    private static void assertFailureSnapshotReceipts(ApplicationContext context, TestRestTemplate http,
            ObjectMapper mapper, String base, HttpHeaders headers, UUID runId) throws Exception {
        String snapshots = base + "/api/runs/" + runId + "/failure-snapshots";
        var missing = http.exchange(snapshots + "/latest", HttpMethod.GET, new HttpEntity<>(headers), String.class);
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        UUID operationId = UUID.randomUUID();
        String requestKey = UUID.randomUUID().toString();
        Instant now = Instant.now();
        context.getBean(FailureSnapshotRepository.class).createIfAbsent(FailureSnapshotOperationEntity.builder()
                .id(operationId).runId(runId).requestKey(requestKey).branchName("failure/" + runId)
                .requestedBy("role_test_admin").status(FailureSnapshotStatus.SUCCEEDED)
                .repositoryStatesJson("""
                        {"main":{"status":"PUSHED","snapshot_sha":"snapshot","push_status":"PUSHED"}}
                        """)
                .hasUnresolvedLocalSnapshot(false).createdAt(now).updatedAt(now).build());
        for (String path : List.of("/latest", "/by-request/" + requestKey)) {
            var persisted = http.exchange(snapshots + path, HttpMethod.GET, new HttpEntity<>(headers), String.class);
            assertThat(persisted.getStatusCode()).isEqualTo(HttpStatus.OK);
            var result = mapper.readTree(persisted.getBody()).path("data");
            assertThat(result.path("operation_id").asText()).isEqualTo(operationId.toString());
            assertThat(result.at("/repositories/0/snapshot_sha").asText()).isEqualTo("snapshot");
        }

        headers.set("Idempotency-Key", requestKey);
        var capture = http.postForEntity(snapshots, new HttpEntity<>(headers), String.class);
        assertThat(capture.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(capture.getBody()).at("/data/snapshot/operation_id").asText())
                .isEqualTo(operationId.toString());
        var retry = http.postForEntity(snapshots + "/" + operationId + "/retry-push", new HttpEntity<>(headers), String.class);
        assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(retry.getBody()).at("/data/status").asText()).isEqualTo("succeeded");
        headers.remove("Idempotency-Key");
    }

    private static void assertRunContinuation(ApplicationContext context, TestRestTemplate http, ObjectMapper mapper,
            String base, HttpHeaders headers, UUID projectId, TransactionTemplate transactions) throws Exception {
        UUID resumable = UUID.randomUUID();
        UUID crashed = UUID.randomUUID();
        UUID failed = UUID.randomUUID();
        UUID publishFailed = UUID.randomUUID();
        UUID completed = UUID.randomUUID();
        var owner = new Identity("lifecycle-worker", UUID.randomUUID());
        var requests = new LinkedBlockingQueue<JsonNode>();
        var worker = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        worker.createContext("/internal/worker/runs/", exchange -> {
            try (exchange) {
                var request = mapper.createObjectNode();
                request.put("path", exchange.getRequestURI().getPath());
                request.put("authorization", exchange.getRequestHeaders().getFirst(HttpHeaders.AUTHORIZATION));
                request.set("body", mapper.readTree(exchange.getRequestBody()));
                var path = exchange.getRequestURI().getPath();
                var destination = switch (path.substring(path.lastIndexOf('/') + 1)) {
                    case "recover" -> crashed;
                    case "retry" -> failed;
                    case "retry-publish" -> publishFailed;
                    default -> null;
                };
                if (destination != null) {
                    var database = context.getBean(ExecutionRunRepository.class);
                    transactions.executeWithoutResult(status -> {
                        var run = database.findById(destination).orElseThrow();
                        run.setStatus(destination.equals(publishFailed) ? RunStatus.WAITING_PUBLISH : RunStatus.QUEUED);
                        database.save(run);
                    });
                }
                requests.add(request);
                exchange.sendResponseHeaders(204, -1);
            }
        });
        worker.start();
        try {
            var registry = context.getBean(WorkerRegistryRepository.class);
            var registration = new Registration(owner, URI.create("http://127.0.0.1:" + worker.getAddress().getPort()),
                    "/tmp/lifecycle-worker", "api-context", 1);
            assertThat(registry.insertStarting(registration)).isTrue();
            assertThat(registry.recordSettingsApplied(owner, 0, 1)).isTrue();
            assertThat(registry.markReady(owner, 0)).isTrue();
            var creation = context.getBean(OwnedRunCreationRepository.class);
            transactions.executeWithoutResult(status -> Map.of(resumable, RunStatus.CREATED, crashed, RunStatus.CRASHED,
                            failed, RunStatus.FAILED, publishFailed, RunStatus.PUBLISH_FAILED, completed, RunStatus.COMPLETED)
                    .forEach((id, state) -> creation.insertRun(RunEntity.builder().id(id).projectId(projectId)
                            .status(state).flowCanonicalName("flow@1.0").targetBranch("main")
                            .flowSnapshotJson("{}").currentNodeId("complete").featureRequest("Run continuation")
                            .createdBy("role_test_admin").createdAt(Instant.now()).build(), owner.workerId())));
            var invalid = http.postForEntity(base + "/api/runs/" + resumable + "/recover", new HttpEntity<>(headers),
                    String.class);
            assertThat(invalid.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            var invalidRetry = http.postForEntity(base + "/api/runs/" + resumable + "/retry",
                    new HttpEntity<>(headers), String.class);
            assertThat(invalidRetry.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(requests).isEmpty();

            var resume = http.postForEntity(base + "/api/runs/" + resumable + "/resume", new HttpEntity<>(headers),
                    String.class);
            assertThat(resume.getStatusCode()).as("Resume response %s", resume.getBody()).isEqualTo(HttpStatus.OK);
            var recover = http.postForEntity(base + "/api/runs/" + crashed + "/recover", new HttpEntity<>(headers),
                    String.class);
            assertThat(recover.getStatusCode()).as("Recovery response %s", recover.getBody()).isEqualTo(HttpStatus.OK);
            assertThat(mapper.readTree(recover.getBody()).at("/data/status").asText()).isEqualTo("queued");
            var retry = http.postForEntity(base + "/api/runs/" + failed + "/retry", new HttpEntity<>(headers),
                    String.class);
            assertThat(retry.getStatusCode()).as("Retry response %s", retry.getBody()).isEqualTo(HttpStatus.OK);
            assertThat(mapper.readTree(retry.getBody()).at("/data/status").asText()).isEqualTo("queued");
            var publish = http.postForEntity(base + "/api/runs/" + publishFailed + "/publish/retry",
                    new HttpEntity<>(headers), String.class);
            assertThat(publish.getStatusCode()).as("Publication retry response %s", publish.getBody()).isEqualTo(HttpStatus.OK);
            assertThat(mapper.readTree(publish.getBody()).at("/data/status").asText()).isEqualTo("waiting_publish");
            var terminal = http.postForEntity(base + "/api/runs/" + completed + "/publish/retry",
                    new HttpEntity<>(headers), String.class);
            assertThat(terminal.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(mapper.readTree(terminal.getBody()).at("/data/status").asText()).isEqualTo("completed");
            assertThat(requests).hasSize(4).allSatisfy(request -> {
                assertThat(request.path("authorization").asText()).isEqualTo(headers.getFirst(HttpHeaders.AUTHORIZATION));
                assertThat(request.at("/body/worker_id").asText()).isEqualTo(owner.workerId());
                assertThat(request.at("/body/incarnation_id").asText()).isEqualTo(owner.incarnationId().toString());
                assertThat(request.at("/body/expected_run_version").asLong(-1L)).isZero();
            });
            assertThat(requests).extracting(request -> request.path("path").asText()).containsExactly(
                    "/internal/worker/runs/" + resumable + "/resume", "/internal/worker/runs/" + crashed + "/recover",
                    "/internal/worker/runs/" + failed + "/retry", "/internal/worker/runs/" + publishFailed + "/retry-publish");
        } finally {
            worker.stop(0);
        }
    }

    private static void assertCleanupLog(RunWorkspaceCleanupLogRepository logs, TestRestTemplate http,
            ObjectMapper mapper, String base, HttpHeaders member, UUID runId, String workerId) throws Exception {
        UUID missingRunId = UUID.randomUUID();
        logs.saveAll(List.of(runId, missingRunId).stream()
                .map(id -> RunWorkspaceCleanupLogEntity.builder().id(UUID.randomUUID()).runId(id)
                        .workerId(id.equals(runId) ? workerId : null)
                        .runStatus(RunStatus.CANCELLED).cleanedAt(Instant.now()).sizeBytes(512)
                        .reason(WorkspaceCleanupReason.AGE).triggeredBy("system").build())
                .toList());
        var url = base + "/api/runtime/workspace-cleanup/log";
        var scoped = http.exchange(url + "?worker_id=" + workerId, HttpMethod.GET, new HttpEntity<>(member), String.class);
        assertThat(scoped.getStatusCode()).isEqualTo(HttpStatus.OK);
        var entries = mapper.readTree(scoped.getBody()).path("data");
        assertThat(entries).hasSize(1);
        assertThat(entries.get(0).path("worker_id").asText()).isEqualTo(workerId);
        assertThat(entries.get(0).path("run_id").asText()).isEqualTo(runId.toString());

        var all = http.exchange(url, HttpMethod.GET, new HttpEntity<>(member), String.class);
        assertThat(all.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(all.getBody()).path("data"))
                .anySatisfy(entry -> {
                    assertThat(entry.path("run_id").asText()).isEqualTo(missingRunId.toString());
                    assertThat(entry.has("worker_id")).isFalse();
                });
    }

    private static void assertWorkerShutdownAndDrain(WorkerRegistryRepository workers,
            TestRestTemplate http, ObjectMapper mapper, String base, HttpHeaders admin) throws Exception {
        var draining = new Identity("drain-target", UUID.randomUUID());
        var stopping = new Identity("shutdown-target", UUID.randomUUID());
        for (var worker : List.of(draining, stopping)) {
            var registration = new Registration(worker, URI.create("http://worker.test"),
                    "/tmp/" + worker.workerId(), "api-context", 1);
            assertThat(workers.insertStarting(registration)).isTrue();
            assertThat(workers.recordSettingsApplied(worker, 0, 1)).isTrue();
            assertThat(workers.markReady(worker, 0)).isTrue();
        }

        var member = new HttpHeaders();
        member.setContentType(MediaType.APPLICATION_JSON);
        var memberSession = http.postForEntity(base + "/api/auth/login", new HttpEntity<>(
                """
                {"username":"role_test_member","password":"role-test-password"}
                """, member), String.class);
        assertThat(memberSession.getStatusCode()).isEqualTo(HttpStatus.OK);
        member.setBearerAuth(mapper.readTree(memberSession.getBody()).at("/data/token").asText());

        String workersUrl = base + "/api/runtime/server-state/workers";
        var directory = http.exchange(workersUrl, HttpMethod.GET, new HttpEntity<>(member), String.class);
        assertThat(directory.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(directory.getBody()).at("/data/workers"))
                .noneMatch(worker -> worker.path("schedule_leader").asBoolean());
        assertThat(mapper.readTree(directory.getBody()).at("/data/workers"))
                .filteredOn(worker -> worker.path("worker_id").asText().equals(draining.workerId()))
                .singleElement().satisfies(worker -> {
                    assertThat(worker.path("last_heartbeat_at").isTextual()).isTrue();
                    assertThat(worker.has("queued_runs")).isFalse();
                });
        var stop = Map.of("worker_id", stopping.workerId(), "incarnation_id", stopping.incarnationId());
        var forbidden = http.postForEntity(workersUrl + "/shutdown", new HttpEntity<>(stop, member), String.class);
        assertThat(forbidden.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        var stale = Map.of("worker_id", stopping.workerId(), "incarnation_id", UUID.randomUUID());
        var rejected = http.postForEntity(workersUrl + "/shutdown", new HttpEntity<>(stale, admin), String.class);
        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(workers.findOperatorShutdown(stopping)).isEmpty();

        var accepted = http.postForEntity(workersUrl + "/shutdown", new HttpEntity<>(stop, admin), String.class);
        assertThat(accepted.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        var pending = workers.findOperatorShutdown(stopping).orElseThrow();
        assertThat(pending.requestedBy()).isEqualTo("role_test_admin");
        assertThat(pending.completed()).isFalse();
        assertThat(workers.findByWorkerId(stopping.workerId()).orElseThrow().state()).isEqualTo(State.DRAINING);
        assertThat(workers.findByWorkerId(draining.workerId()).orElseThrow().state()).isEqualTo(State.READY);

        var repeated = http.postForEntity(workersUrl + "/shutdown", new HttpEntity<>(stop, admin), String.class);
        assertThat(repeated.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(workers.findOperatorShutdown(stopping)).contains(pending);

        var drain = Map.of("worker_id", draining.workerId(), "incarnation_id", draining.incarnationId());
        var drained = http.postForEntity(workersUrl + "/drain", new HttpEntity<>(drain, admin), String.class);
        assertThat(drained.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(workers.findByWorkerId(draining.workerId()).orElseThrow().state()).isEqualTo(State.DRAINING);
        assertThat(workers.findOperatorShutdown(draining)).isEmpty();
    }

    private static HttpHeaders assertTeamAndUserManagement(TestRestTemplate http, ObjectMapper mapper, String base,
            HttpHeaders admin) throws Exception {
        var team = http.postForEntity(base + "/api/admin/teams",
                new HttpEntity<>("""
                        {"name":"Role HTTP team"}
                        """, admin), String.class);
        assertThat(team.getStatusCode()).as("Create team %s", team.getBody()).isEqualTo(HttpStatus.CREATED);
        String teamId = mapper.readTree(team.getBody()).at("/data/id").asText();

        var created = http.postForEntity(base + "/api/admin/users", new HttpEntity<>("""
                {"username":"role_http_dev","display_name":"Role HTTP developer","password":"role-user-password",
                 "team_role":"DEV","team_id":"%s"}
                """.formatted(teamId), admin), String.class);
        assertThat(created.getStatusCode()).as("Create member %s", created.getBody()).isEqualTo(HttpStatus.CREATED);
        assertThat(mapper.readTree(created.getBody()).at("/data/team_id").asText()).isEqualTo(teamId);

        var member = new HttpHeaders();
        member.setContentType(MediaType.APPLICATION_JSON);
        var login = http.postForEntity(base + "/api/auth/login", new HttpEntity<>("""
                {"username":"role_http_dev","password":"role-user-password"}
                """, member), String.class);
        assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
        member.setBearerAuth(mapper.readTree(login.getBody()).at("/data/token").asText());
        var teams = http.exchange(base + "/api/teams", HttpMethod.GET, new HttpEntity<>(member), String.class);
        assertThat(teams.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(teams.getBody()).at("/data/0/id").asText()).isEqualTo(teamId);
        assertThat(http.exchange(base + "/api/admin/users", HttpMethod.GET, new HttpEntity<>(member), String.class)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        return member;
    }

    private static void assertOutboundWebhooks(ApplicationContext context, TestRestTemplate http, ObjectMapper mapper,
            String base, HttpHeaders admin, HttpHeaders teamMember, UUID projectId, UUID runId) throws Exception {
        String projectPath = base + "/api/projects/" + projectId + "/webhooks";
        String settingsPath = projectPath + "/settings";
        var initial = http.exchange(settingsPath, HttpMethod.GET, new HttpEntity<>(admin), String.class);
        assertThat(initial.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(initial.getBody()).at("/data/outbound_enabled").asBoolean()).isFalse();
        var enabled = http.exchange(settingsPath, HttpMethod.PUT,
                new HttpEntity<>("{\"outbound_enabled\":true}", admin), String.class);
        assertThat(enabled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(enabled.getBody()).at("/data/outbound_enabled").asBoolean()).isTrue();
        assertThat(http.exchange(settingsPath, HttpMethod.GET, new HttpEntity<>(teamMember), String.class)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        String hooksPath = projectPath + "/outbound";
        var created = http.postForEntity(hooksPath, new HttpEntity<>("""
                {"name":"role-check","display_name":"Role check","url":"https://hooks.example.invalid/events",
                 "method":"POST","event":"RUN_COMPLETED","header_name":"X-Test-Key","token":"fixture-token"}
                """, admin), String.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID hook = UUID.fromString(mapper.readTree(created.getBody()).at("/data/id").asText());
        var hooks = http.exchange(hooksPath, HttpMethod.GET, new HttpEntity<>(admin), String.class);
        assertThat(hooks.getStatusCode()).isEqualTo(HttpStatus.OK);
        var hookResponse = mapper.readTree(hooks.getBody()).at("/data/0");
        assertThat(hookResponse.path("id").asText()).isEqualTo(hook.toString());
        assertThat(hookResponse.path("token_masked").asBoolean()).isTrue();
        assertThat(hookResponse.has("token")).isFalse();

        context.getBean(WebhookRepository.class).saveOutboundHookRecord(OutboundHookRecordEntity.builder()
                .id(UUID.randomUUID()).runId(runId).hookId(hook).event(WebhookEvent.RUN_COMPLETED)
                .payloadJson("{\"phase\":\"completed\"}").httpStatus(204).firedAt(Instant.now()).build());
        var records = http.exchange(base + "/api/runs/" + runId + "/outbound-records", HttpMethod.GET,
                new HttpEntity<>(admin), String.class);
        assertThat(records.getStatusCode()).isEqualTo(HttpStatus.OK);
        var record = mapper.readTree(records.getBody()).at("/data/0");
        assertThat(record.path("hook_name").asText()).isEqualTo("role-check");
        assertThat(record.path("http_status").asInt()).isEqualTo(204);
        assertThat(record.at("/payload/phase").asText()).isEqualTo("completed");
        assertThat(http.exchange(settingsPath, HttpMethod.PUT,
                new HttpEntity<>("{\"outbound_enabled\":false}", admin), String.class).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    private static void assertBenchmarkReads(ApplicationContext context, TestRestTemplate http, ObjectMapper mapper,
            String base, HttpHeaders admin, HttpHeaders member, UUID projectId, String workerId) throws Exception {
        var dataSource = context.getBean(DataSource.class);
        UUID basket = UUID.randomUUID();
        UUID definition = UUID.randomUUID();
        UUID run = UUID.randomUUID();
        UUID runCase = UUID.randomUUID();
        insertBenchmarkRow(dataSource, """
                INSERT INTO benchmark_baskets(id, project_id, reference_flow, repository_aliases_json,
                    created_by, created_at, updated_at)
                VALUES (?, ?, 'flow@1.0', '["main"]', 'admin', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, basket, projectId);
        insertBenchmarkRow(dataSource, """
                INSERT INTO benchmarks(id, project_id, basket_id, config_json, created_by, created_at, updated_at)
                VALUES (?, ?, ?, '{}', 'admin', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, definition, projectId, basket);
        insertBenchmarkRow(dataSource, """
                INSERT INTO benchmark_runs(id, project_id, basket_id, reference_flow, challenger_flow, comparison_mode,
                    gate_mode, status, config_json, created_by, created_at, benchmark_id)
                VALUES (?, ?, ?, 'flow@1.0', 'flow@1.0', 'SELF_FLOW', 'AUTOMATIC', 'COMPLETED', ?,
                    'admin', CURRENT_TIMESTAMP, ?)
                """, run, projectId, basket, """
                {"env":{"TEST_VALUE":"hidden"},"repository_aliases":["main"],"run_model":"test-model"}
                """, definition);
        insertBenchmarkRow(dataSource, """
                INSERT INTO benchmark_run_cases(id, benchmark_run_id, ordinal, source_run_uuid, source_manifest_json,
                    feature_request, status, availability_status, worker_id)
                VALUES (?, ?, 1, ?, '{}', 'Compare outputs', 'EVALUATED', 'HEALTHY', ?)
                """, runCase, run, UUID.randomUUID(), workerId);
        insertBenchmarkRow(dataSource, """
                INSERT INTO benchmark_case_evidence(id, run_case_id, root_path, manifest_json, manifest_sha256, created_at)
                VALUES (?, ?, '/worker/evidence', '{"ready":true}', 'test', CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), runCase);
        insertBenchmarkRow(dataSource, """
                INSERT INTO benchmark_comparison_snapshots(id, benchmark_run_id, version_no, schema_hash,
                    evaluation_ids_json, summary_json, created_at)
                VALUES (?, ?, 1, 'test', '[]', '{"summary":"persisted"}', CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), run);

        String path = base + "/api/benchmark/runs";
        var list = http.exchange(path + "?projectId=" + projectId, HttpMethod.GET, new HttpEntity<>(admin), String.class);
        assertThat(list.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(list.getBody()).at("/data/0/id").asText()).isEqualTo(run.toString());

        var detail = http.exchange(path + "/" + run, HttpMethod.GET, new HttpEntity<>(admin), String.class);
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        var data = mapper.readTree(detail.getBody()).path("data");
        assertThat(data.path("env").isEmpty()).isTrue();
        assertThat(data.at("/envKeys/0").asText()).isEqualTo("TEST_VALUE");
        assertThat(data.at("/cases/0/id").asText()).isEqualTo(runCase.toString());

        var report = http.exchange(path + "/" + run + "/report", HttpMethod.GET, new HttpEntity<>(admin), String.class);
        assertThat(report.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(report.getBody()).at("/data/summary/summary").asText()).isEqualTo("persisted");

        String casePath = path + "/" + run + "/cases/";
        var caseDetail = http.exchange(casePath + runCase, HttpMethod.GET, new HttpEntity<>(admin), String.class);
        assertThat(caseDetail.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(caseDetail.getBody()).at("/data/evidenceManifest/ready").asBoolean()).isTrue();
        assertThat(http.exchange(casePath + UUID.randomUUID(), HttpMethod.GET, new HttpEntity<>(admin), String.class)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(http.exchange(casePath + runCase, HttpMethod.GET, new HttpEntity<>(member), String.class)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        var createdBasket = http.postForEntity(base + "/api/benchmark/baskets", new HttpEntity<>("""
                {"projectId":"%s","referenceFlow":"flow@1.0","repositoryAliases":["main"]}
                """.formatted(projectId), admin), String.class);
        assertThat(createdBasket.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        var basketId = mapper.readTree(createdBasket.getBody()).at("/data/id").asText();
        var loadedBasket = http.exchange(base + "/api/benchmark/baskets/" + basketId,
                HttpMethod.GET, new HttpEntity<>(admin), String.class);
        assertThat(loadedBasket.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(loadedBasket.getBody()).at("/data/referenceFlow").asText()).isEqualTo("flow@1.0");
        var definitions = http.exchange(base + "/api/benchmark/benchmarks?projectId=" + projectId,
                HttpMethod.GET, new HttpEntity<>(admin), String.class);
        assertThat(definitions.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(definitions.getBody()).at("/data/0/id").asText()).isEqualTo(definition.toString());

        var defaults = http.exchange(base + "/api/benchmark/judge-defaults?language=en",
                HttpMethod.GET, new HttpEntity<>(admin), String.class);
        assertThat(defaults.getStatusCode()).isEqualTo(HttpStatus.OK);
        var judge = mapper.readTree(defaults.getBody()).path("data");
        assertThat(judge.path("language").asText()).isEqualTo("en");
        assertThat(judge.path("instruction").asText()).isNotBlank();
        assertThat(mapper.readTree(judge.path("schemaJson").asText()).path("properties").has("challenger")).isTrue();
    }

    private static void insertBenchmarkRow(DataSource dataSource, String sql, Object... args) throws Exception {
        try (var connection = dataSource.getConnection(); var statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                statement.setObject(i + 1, args[i]);
            }
            assertThat(statement.executeUpdate()).isEqualTo(1);
        }
    }

    private static void assertLaunchProfiles(TestRestTemplate http, ObjectMapper mapper, String base,
            HttpHeaders admin, UUID projectId) throws Exception {
        String path = base + "/api/projects/" + projectId + "/launch-profiles";
        var owner = new HttpHeaders();
        owner.setContentType(MediaType.APPLICATION_JSON);
        var login = http.postForEntity(base + "/api/auth/login", new HttpEntity<>("""
                {"username":"role_test_po","password":"role-test-password"}
                """, owner), String.class);
        assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
        owner.setBearerAuth(mapper.readTree(login.getBody()).at("/data/token").asText());

        String profile = """
                {"name":"Product fixture","flow_canonical_name":"flow@1.0","publish_mode":"local",
                 "gate_mode":"require_all_gates","external_gate_bindings":{}}
                """;
        var roleDenied = http.exchange(path, HttpMethod.PUT, new HttpEntity<>(profile, owner), String.class);
        assertThat(roleDenied.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        var saved = http.exchange(path, HttpMethod.PUT, new HttpEntity<>(profile, admin), String.class);
        assertThat(saved.getStatusCode()).as("Profile save %s", saved.getBody()).isEqualTo(HttpStatus.OK);
        var data = mapper.readTree(saved.getBody()).path("data");
        String id = data.path("id").asText();
        long version = data.path("resource_version").asLong();
        String selected = path + "/" + id;
        var privateProfile = http.exchange(selected, HttpMethod.GET, new HttpEntity<>(owner), String.class);
        assertThat(privateProfile.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        var search = http.exchange(base + "/api/launch-profiles/search?q=product", HttpMethod.GET,
                new HttpEntity<>(admin), String.class);
        assertThat(search.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(search.getBody()).at("/data/0/id").asText()).isEqualTo(id);

        var shared = http.exchange(selected + "/product-owner-access", HttpMethod.PUT, new HttpEntity<>("""
                {"shared_with_product_owner":true,"product_owner_repository_alias":"main","expected_resource_version":%d}
                """.formatted(version), admin), String.class);
        assertThat(shared.getStatusCode()).as("Profile sharing %s", shared.getBody()).isEqualTo(HttpStatus.OK);
        var sharedProfile = mapper.readTree(shared.getBody()).path("data");
        assertThat(sharedProfile.path("product_owner_repository_alias").asText()).isEqualTo("main");
        var listed = http.exchange(base + "/api/launch-profiles", HttpMethod.GET, new HttpEntity<>(owner), String.class);
        assertThat(listed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(listed.getBody()).at("/data/0/id").asText()).isEqualTo(id);
        var flows = http.exchange(base + "/api/product-pipeline/flows", HttpMethod.GET, new HttpEntity<>(owner), String.class);
        assertThat(flows.getStatusCode()).as("Product Pipeline flows %s", flows.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(flows.getBody()).at("/data/0/canonical_name").asText()).isEqualTo("flow@1.0");

        owner.set("Idempotency-Key", UUID.randomUUID().toString());
        var launch = http.postForEntity(selected + "/runs", new HttpEntity<>("""
                {"feature_request":"Launch the shared profile","expected_resource_version":%d}
                """.formatted(sharedProfile.path("resource_version").asLong()), owner), String.class);
        assertThat(launch.getStatusCode()).as("Product-owner profile launch %s", launch.getBody())
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(mapper.readTree(launch.getBody()).at("/error/code").asText()).isEqualTo("run_worker_unavailable");
        var deleted = http.exchange(selected, HttpMethod.DELETE, new HttpEntity<>(admin), String.class);
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(http.exchange(selected, HttpMethod.GET, new HttpEntity<>(admin), String.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    private static void assertAgentCatalogAuthoring(TestRestTemplate http, ObjectMapper mapper, String base,
            HttpHeaders admin) throws Exception {
        var template = http.exchange(base + "/api/skill-templates/qwen", HttpMethod.GET, new HttpEntity<>(admin), String.class);
        assertThat(template.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(template.getBody()).at("/data/template").asText()).isNotBlank();

        var mutation = new HttpHeaders();
        mutation.putAll(admin);
        mutation.set("Idempotency-Key", UUID.randomUUID().toString());
        var skill = http.postForEntity(base + "/api/skills/role-skill/save", new HttpEntity<>("""
                {"skill_id":"role-skill","name":"Role Skill","description":"Skill fixture","coding_agent":"qwen",
                 "team_code":"dev","platform_code":"BACK","scope":"team","publish":true,"resource_version":0,
                 "files":[{"path":"SKILL.md","text_content":"---\\nname: Role Skill\\ndescription: Skill fixture\\n---\\n# Role Skill"}]}
                """, mutation), String.class);
        assertThat(skill.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(skill.getBody()).at("/data/publication_status").asText()).isEqualTo("published");
        assertThat(mapper.readTree(skill.getBody()).at("/data/source_ref").asText()).isEqualTo("db");

        mutation.set("Idempotency-Key", UUID.randomUUID().toString());
        var subagent = http.postForEntity(base + "/api/subagents/role-subagent/save", new HttpEntity<>("""
                {"subagent_id":"role-subagent","name":"Role Subagent","description":"Subagent fixture","coding_agent":"qwen",
                 "team_code":"dev","platform_code":"BACK","scope":"team","publish":true,"resource_version":0,
                 "definition_content":"# Role Subagent"}
                """, mutation), String.class);
        assertThat(subagent.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(subagent.getBody()).at("/data/publication_status").asText()).isEqualTo("published");
        assertThat(mapper.readTree(subagent.getBody()).at("/data/source_ref").asText()).isEqualTo("db");
    }

    private static void assertSettingsCatalogAndApiKeys(TestRestTemplate http, ObjectMapper mapper, String base,
            HttpHeaders admin, UUID projectId) throws Exception {
        var unsupported = http.exchange(base + "/api/settings/coding-agent/models?coding_agent=unknown-agent",
                HttpMethod.GET, new HttpEntity<>(admin), String.class);
        assertThat(unsupported.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(mapper.readTree(unsupported.getBody()).at("/error/message").asText())
                .contains("Unsupported coding_agent");

        var created = http.postForEntity(base + "/api/settings/api-keys", new HttpEntity<>("""
                {"key_type":"SYSTEM","name":"Role HTTP key","expires_at":"2099-12-31T10:00:00Z","allowed_project_ids":["%s"]}
                """.formatted(projectId), admin), String.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        var key = mapper.readTree(created.getBody()).path("data");
        assertThat(key.at("/key/allowed_projects/0/id").asText()).isEqualTo(projectId.toString());
        assertThat(key.path("api_key").asText()).isNotBlank();
        String keyId = key.at("/key/id").asText();

        var external = new HttpHeaders();
        external.setContentType(MediaType.APPLICATION_JSON);
        external.set(HttpHeaders.AUTHORIZATION, "ApiKey " + key.path("api_key").asText());
        external.set("Idempotency-Key", UUID.randomUUID().toString());
        var forbidden = http.postForEntity(base + "/api/external/v1/runs/launch", new HttpEntity<>("""
                {"project_id":"%s","flow_canonical_name":"flow@1.0"}
                """.formatted(UUID.randomUUID()), external), String.class);
        assertThat(forbidden.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(mapper.readTree(forbidden.getBody()).at("/error/message").asText())
                .contains("not authorized for project");

        var health = http.exchange(base + "/api/health", HttpMethod.GET, new HttpEntity<>(admin), String.class);
        assertThat(health.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(health.getBody()).at("/data/status").asText()).isEqualTo("ok");

        var revoked = http.postForEntity(base + "/api/settings/api-keys/" + keyId + "/revoke",
                new HttpEntity<>(admin), String.class);
        assertThat(revoked.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(revoked.getBody()).at("/data/revoked_at").isTextual()).isTrue();
    }

    private static void assertMcpSettings(TestRestTemplate http, ObjectMapper mapper, String base,
            HttpHeaders admin, UUID projectId) throws Exception {
        String config = """
                {"canonical_name":"role-fixture-mcp",
                 "config":{"connection":{"type":"LOCAL_COMMAND","command":"echo"}}}
                """;
        var check = http.postForEntity(base + "/api/settings/mcp-servers/diagnose", new HttpEntity<>(config, admin),
                String.class);
        assertThat(check.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(check.getBody()).at("/data/stage").asText()).isEqualTo("REQUEST_FAILED");

        var global = http.postForEntity(base + "/api/settings/mcp-servers", new HttpEntity<>(config, admin),
                String.class);
        assertThat(global.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(mapper.readTree(global.getBody()).at("/data/scope").asText()).isEqualTo("GLOBAL");

        String projectPath = base + "/api/projects/" + projectId + "/mcp-servers";
        var local = http.postForEntity(projectPath, new HttpEntity<>(config, admin), String.class);
        assertThat(local.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(mapper.readTree(local.getBody()).at("/data/scope").asText()).isEqualTo("PROJECT");

        var preview = http.postForEntity(projectPath + "/render-preview", new HttpEntity<>("""
                {"coding_agent":"qwen","canonical_name":"role-fixture-mcp",
                 "config":{"connection":{"type":"LOCAL_COMMAND","command":"echo"}}}
                """, admin), String.class);
        assertThat(preview.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(preview.getBody()).contains("role-fixture-mcp").contains("echo");
    }

    private static void assertScmProviderSettings(TestRestTemplate http, ObjectMapper mapper, String base,
            HttpHeaders admin) throws Exception {
        String providers = base + "/api/settings/scm-providers";
        var created = http.postForEntity(providers, new HttpEntity<>("""
                {"name":"Role HTTP provider","scm_provider":"github","api_base_url":"https://api.github.com",
                 "username":"test-account","api_token":"role-http-test-token"}
                """, admin), String.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        var provider = mapper.readTree(created.getBody()).path("data");
        assertThat(provider.path("name").asText()).isEqualTo("Role HTTP provider");
        assertThat(provider.path("token_masked").asBoolean()).isTrue();
        assertThat(created.getBody()).doesNotContain("role-http-test-token");
        String providerId = provider.path("id").asText();

        var list = http.exchange(providers, HttpMethod.GET, new HttpEntity<>(admin), String.class);
        assertThat(list.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(list.getBody()).contains(providerId).doesNotContain("role-http-test-token");
        assertThat(http.exchange(providers + "/" + providerId, HttpMethod.DELETE, new HttpEntity<>(admin),
                String.class).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }

    private static void assertScheduleManagement(TestRestTemplate http, ObjectMapper mapper, String base,
            HttpHeaders admin, UUID projectId) throws Exception {
        String schedules = base + "/api/run-schedules";
        var created = http.postForEntity(schedules, new HttpEntity<>("""
                {"project_id":"%s","flow_canonical_name":"flow@1.0","feature_request":"Scheduled Run",
                 "ai_session_mode":"isolated_attempt_sessions","publish_mode":"local",
                 "cron_expr":"0 59 23 * * *","timezone":"UTC","overlap_strategy":"skip"}
                """.formatted(projectId), admin), String.class);
        assertThat(created.getStatusCode()).as("Create schedule %s", created.getBody()).isEqualTo(HttpStatus.CREATED);
        String scheduleId = mapper.readTree(created.getBody()).at("/data/id").asText();

        var list = http.exchange(schedules + "?projectId=" + projectId, HttpMethod.GET,
                new HttpEntity<>(admin), String.class);
        assertThat(list.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(list.getBody()).at("/data/0/id").asText()).isEqualTo(scheduleId);
        var paused = http.postForEntity(schedules + "/" + scheduleId + "/pause",
                new HttpEntity<>(admin), String.class);
        assertThat(paused.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(paused.getBody()).at("/data/status").asText()).isEqualTo("paused");
        assertThat(http.exchange(schedules + "/" + scheduleId, HttpMethod.DELETE, new HttpEntity<>(admin),
                String.class).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }

    private static UUID createLaunchInputs(ApplicationContext context) {
        UUID projectId = UUID.randomUUID();
        Instant now = Instant.now();
        var provider = context.getBean(ScmProviderConfigRepository.class).saveAndFlush(ScmProviderConfig.builder()
                .id(UUID.randomUUID()).name("Module API SCM").scmProvider("github").createdAt(now).updatedAt(now).build());
        context.getBean(ProjectRepository.class).save(Project.builder()
                .id(projectId).name("Module API project").teamId(Project.DEFAULT_TEAM_ID).scmProviderId(provider.getId())
                .status(ProjectStatus.ACTIVE).createdAt(now).updatedAt(now).build());
        context.getBean(ProjectRepositoryRefRepository.class).saveAll(List.of(ProjectRepositoryEntity.builder()
                .id(UUID.randomUUID()).projectId(projectId).alias("main").defaultBranch("main")
                .repoUrl("file:///nonexistent/module-api.git").createdAt(now).updatedAt(now).build()));
        String yaml = """
                id: flow
                version: "1.0"
                canonical_name: flow@1.0
                title: Module API flow
                status: published
                start_node_id: complete
                failure_node_id: complete
                nodes:
                  - id: complete
                    title: Complete
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """;
        context.getBean(WorkflowRepository.class).save(FlowVersion.builder()
                .id(UUID.randomUUID()).flowId("flow").version("1.0").canonicalName("flow@1.0").title("Module API flow")
                .status(FlowStatus.PUBLISHED).lifecycleStatus(FlowLifecycleStatus.ACTIVE)
                .codingAgent(context.getBean(SettingsService.class).getRuntimeCodingAgent())
                .startNodeId("complete").flowYaml(yaml).checksum(ChecksumUtil.sha256(yaml))
                .savedBy("role_test_admin").savedAt(now).build());
        return projectId;
    }

    private static void createPreflightFlow(ApplicationContext context) {
        String yaml = """
                id: preflight
                version: "1.0"
                canonical_name: preflight@1.0
                title: Launch preflight
                status: published
                start_node_id: build
                failure_node_id: complete
                nodes:
                  - id: build
                    title: Build
                    type: ai
                    routing_type: static
                    instruction: Prepare the change.
                    mcp_refs: [missing-fixture]
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success:
                      transition: gate
                    on_failure:
                      transition: complete
                  - id: gate
                    title: External Gate
                    type: external_gate
                    execution_context: []
                    adapter:
                      type: jenkins
                    on_success:
                      transition: complete
                    on_rework:
                      transition: complete
                      max_loop_count: 1
                      keep_changes: true
                      session_policy: resume_previous_session
                    on_timeout:
                      transition: complete
                  - id: complete
                    title: Complete
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """;
        context.getBean(WorkflowRepository.class).save(FlowVersion.builder()
                .id(UUID.randomUUID()).flowId("preflight").version("1.0").canonicalName("preflight@1.0")
                .title("Launch preflight").status(FlowStatus.PUBLISHED).lifecycleStatus(FlowLifecycleStatus.ACTIVE)
                .codingAgent("qwen").startNodeId("build").flowYaml(yaml).checksum(ChecksumUtil.sha256(yaml))
                .savedBy("role_test_admin").savedAt(Instant.now()).build());
    }

    @Test
    void productionMainRejectsAnotherRole() {
        assertThatThrownBy(() -> ApiApplication.main(new String[] { "--hgsdlc.application.role=worker" }))
                .hasMessageContaining("ApiApplication requires hgsdlc.application.role=api");
        assertThatThrownBy(() -> ApiApplication.main(new String[] { "--hgsdlc.application.role=unknown" }))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("hgsdlc.application.role must be one of standalone, api, worker");
    }
}
