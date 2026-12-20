package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import liquibase.Scope;
import liquibase.command.CommandScope;
import liquibase.command.core.UpdateCommandStep;
import liquibase.command.core.helpers.DbUrlConnectionArgumentsCommandStep;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import liquibase.resource.CompositeResourceAccessor;
import liquibase.resource.DirectoryResourceAccessor;
import liquibase.resource.ResourceAccessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.hgd.sdlc.application.auth.SessionTokenHasher;
import ru.hgd.sdlc.application.execution.mcp.McpSecretValueResolver;
import ru.hgd.sdlc.application.settings.ScmProviderConfigReader;
import ru.hgd.sdlc.application.shared.secret.SecretStorePort;
import ru.hgd.sdlc.application.webhook.port.in.NotificationDeliveryUseCase;
import ru.hgd.sdlc.bootstrap.ApiApplication;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.bootstrap.secret.EncryptedDbSecretStore;
import ru.hgd.sdlc.bootstrap.secret.SecretStoreEntry;
import ru.hgd.sdlc.bootstrap.secret.SecretStoreRepository;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

abstract class UnifiedSecretStoreMigrationContracts {
    private static final String MASTER = "db/changelog/db.changelog-master.yaml";
    private static final String KEY = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String LEGACY = "fixture-legacy-plaintext";
    private static final byte[] EXTERNAL = "fixture-external-token".getBytes(StandardCharsets.UTF_8);

    @TempDir
    Path temp;
    private HttpServer receiver;

    @AfterEach
    void stopReceiver() {
        if (receiver != null) {
            receiver.stop(0);
        }
    }

    abstract DriverManagerDataSource datasource();

    void prepareWorker(DriverManagerDataSource ds) { }

    void checkWorker(DriverManagerDataSource ds, String reference, UUID user, String digest) throws Exception { }

    @Test
    void freshSchemaContainsOnlyNewSecretStorageColumns() throws Exception {
        var ds = datasource();
        try (var resources = new ClassLoaderResourceAccessor()) {
            migrate(ds, MASTER, resources);
        }
        var jdbc = new JdbcTemplate(ds);
        assertSchema(jdbc);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM secret_store_entries", Integer.class)).isZero();
    }

    @Test
    void upgradeResetsOnlyLegacyCredentialsAndRestoredReferencesSurviveRestart() throws Exception {
        var ds = datasource();
        migrateBefore(ds);
        var jdbc = new JdbcTemplate(ds);
        var user = UUID.randomUUID();
        var session = UUID.randomUUID();
        var project = UUID.randomUUID();
        var scm = UUID.randomUUID();
        var mcp = UUID.randomUUID();
        var oldMcpSecret = UUID.randomUUID();
        var hook = UUID.randomUUID();
        var job = UUID.randomUUID();
        var run = UUID.randomUUID();
        var delivery = UUID.randomUUID();
        var token = UUID.randomUUID().toString();
        String digest = SessionTokenHasher.hash(token);

        jdbc.update("""
                INSERT INTO users(id,username,display_name,enabled,created_at,role,global_role)
                VALUES (?, 'secret-upgrade-user','Migration User',TRUE,CURRENT_TIMESTAMP,'ADMIN','ADMIN')
                """, user);
        jdbc.update("INSERT INTO user_roles(user_id,role) VALUES (?,'ADMIN')", user);
        jdbc.update("""
                INSERT INTO sessions(id,user_id,token_hash,created_at,expires_at)
                VALUES (?,?,?,CURRENT_TIMESTAMP,?)
                """, session, user, digest, OffsetDateTime.now().plusDays(1));
        jdbc.update("""
                INSERT INTO scm_providers(id,name,scm_provider,api_base_url,username,api_token,created_at,updated_at)
                VALUES (?,'Fixture SCM','github','https://api.github.com','fixture-bot',?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """, scm, LEGACY);
        jdbc.update("""
                INSERT INTO projects(id,name,status,scm_provider_id,team_id,created_at,updated_at,outbound_webhooks_enabled)
                VALUES (?,'Fixture Project','ACTIVE',?,'00000000-0000-0000-0000-000000000001',
                    CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,TRUE)
                """, project, scm);
        String oldConfig = """
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://mcp.example.com",
                "auth":{"type":"BEARER","token":{"kind":"SECRET","secret_id":"%s"}}}}
                """.formatted(oldMcpSecret);
        jdbc.update("""
                INSERT INTO mcp_server_settings(id,canonical_name,transport,config_json,required_env_json,created_at,updated_at)
                VALUES (?,'fixture-mcp','HTTP',?,'[]',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """, mcp, oldConfig);
        jdbc.update("""
                INSERT INTO mcp_server_secrets(id,server_id,binding_key,secret_value,created_at,updated_at)
                VALUES (?,?,'auth:bearer',?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """, oldMcpSecret, mcp, LEGACY);
        receiver = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger received = new AtomicInteger();
        AtomicReference<String> authorization = new AtomicReference<>();
        receiver.createContext("/hook", exchange -> {
            received.incrementAndGet();
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        receiver.start();
        String hookUrl = "http://127.0.0.1:" + receiver.getAddress().getPort() + "/hook";
        jdbc.update("""
                INSERT INTO outbound_hook(id,project_id,name,display_name,url,method,event,token,created_at)
                VALUES (?,?,'fixture-hook','Fixture Hook',?,'POST','RUN_COMPLETED',?,CURRENT_TIMESTAMP)
                """, hook, project, hookUrl, LEGACY);
        jdbc.update("""
                INSERT INTO run_workers(worker_id,incarnation_id,endpoint_uri,state,last_heartbeat_at,
                    capacity,workspace_root,execution_profile_key,schedule_leader)
                VALUES ('fixture-worker',?,'http://worker.invalid','READY',CURRENT_TIMESTAMP,3,'/fixture','example',FALSE)
                """, UUID.randomUUID());
        jdbc.update("""
                INSERT INTO runs(id,project_id,target_branch,flow_canonical_name,flow_snapshot_json,status,
                    current_node_id,feature_request,created_by,created_at,work_branch,gate_mode,launch_source,worker_id,mcp_snapshot_json)
                VALUES (?,?,'main','fixture@1','{}','COMPLETED','build','fixture','fixture',CURRENT_TIMESTAMP,'work',
                    'REQUIRE_ALL_GATES','RUN_CONSOLE','fixture-worker',?)
                """, run, project, oldConfig);
        jdbc.update("""
                INSERT INTO notification_deliveries(id,run_id,hook_id,event,payload_json,created_at,next_attempt_at)
                VALUES (?,?,?,'RUN_COMPLETED','{}',CURRENT_TIMESTAMP,?)
                """, delivery, run, hook, OffsetDateTime.now().plusDays(1));
        jdbc.update("""
                INSERT INTO scheduler_job_executions(invocation_id,job_name,instance_id,scheduled_for,target_kind,state)
                VALUES (?,'catalog-pr-queue','global',CURRENT_TIMESTAMP,'GLOBAL','PENDING')
                """, job);
        jdbc.update("""
                INSERT INTO scheduled_tasks(task_name,task_instance,execution_time,picked,version)
                VALUES ('catalog-pr-queue','global',?,FALSE,1)
                """, OffsetDateTime.now().plusDays(1));
        String oldRef = seedExternalGate(jdbc, project);
        String ciphertext = jdbc.queryForObject("SELECT ciphertext FROM external_gate_secrets", String.class);

        prepareWorker(ds);
        var context = boot(ds);
        UUID newMcpSecret;
        try (var lease = StandaloneTestEnvironment.workspaceLease(context); context) {
            assertSchema(jdbc);
            for (String table : List.of("scm_providers", "mcp_server_secrets", "outbound_hook")) {
                assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE secret_ref IS NOT NULL", Integer.class))
                        .isZero();
            }
            assertThat(jdbc.queryForObject("SELECT config_json FROM mcp_server_settings WHERE id=?", String.class, mcp))
                    .isEqualTo(oldConfig);
            assertThat(jdbc.queryForObject("SELECT mcp_snapshot_json FROM runs WHERE id=?", String.class, run)).isEqualTo(oldConfig);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM notification_deliveries WHERE id=? AND pause_reason IS NULL AND paused_at IS NULL",
                    Integer.class, delivery)).isOne();
            assertThat(jdbc.queryForObject("SELECT ciphertext FROM secret_store_entries", String.class)).isEqualTo(ciphertext);
            assertThat(context.getBeansOfType(SecretStorePort.class)).hasSize(1);
            assertThat(context.getBean(SecretStorePort.class).resolve(oldRef)).isEqualTo(EXTERNAL);
            assertThat(context.getBean(McpSecretValueResolver.class).resolve(oldMcpSecret)).isEmpty();
            assertThat(jdbc.queryForObject("SELECT token_hash FROM sessions WHERE id=?", String.class, session)).isEqualTo(digest);
            assertThat(jdbc.queryForObject("SELECT state FROM scheduler_job_executions WHERE invocation_id=?", String.class, job))
                    .isEqualTo("PENDING");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM scheduled_tasks WHERE task_name='catalog-pr-queue'", Integer.class)).isOne();

            assertThat(api(context, token, "GET", "/api/settings/scm-providers", null).get(0).path("token_masked").asBoolean()).isFalse();
            var mcpView = api(context, token, "GET", "/api/settings/mcp-servers", null).get(0);
            assertThat(mcpView.at("/config/connection/auth/token/kind").asText()).isEqualTo("SECRET");
            assertThat(mcpView.at("/config/connection/auth/token/secret_id").isMissingNode()).isTrue();
            String webhookPath = "/api/projects/" + project + "/webhooks/outbound/" + hook;
            JsonNode oldHookView = api(context, token, "GET", webhookPath, null);
            assertThat(oldHookView.path("token_masked").asBoolean()).isFalse();
            assertThat(oldHookView.path("url").asText()).isEqualTo(hookUrl);
            jdbc.update("UPDATE notification_deliveries SET next_attempt_at=CURRENT_TIMESTAMP WHERE id=?", delivery);
            assertThat(context.getBean(NotificationDeliveryUseCase.class).deliverDue(1, () -> {}).delivered()).isOne();
            assertThat(received.get()).isOne();
            assertThat(authorization.get()).isNull();
            assertThat(jdbc.queryForObject("SELECT http_status FROM outbound_hook_record WHERE id=?", Integer.class, delivery))
                    .isEqualTo(204);

            var scmView = api(context, token, "PATCH", "/api/settings/scm-providers/" + scm, """
                    {"name":"Fixture SCM","scm_provider":"github","api_base_url":"https://api.github.com",
                    "username":"fixture-bot","api_token":"fixture-new-scm"}
                    """);
            assertThat(scmView.path("token_masked").asBoolean()).isTrue();
            var newMcpView = api(context, token, "PUT", "/api/settings/mcp-servers/" + mcp, """
                    {"canonical_name":"fixture-mcp","enabled":true,"resource_version":0,"config":{
                    "connection":{"type":"REMOTE_ENDPOINT","url":"https://mcp.example.com",
                    "auth":{"type":"BEARER","token":{"kind":"SECRET","value":"fixture-new-mcp"}}}}}
                    """);
            newMcpSecret = UUID.fromString(newMcpView.at("/config/connection/auth/token/secret_id").asText());
            assertThat(newMcpSecret).isNotEqualTo(oldMcpSecret);
            var hookView = api(context, token, "PUT", webhookPath, """
                    {"name":"fixture-hook","display_name":"Fixture Hook","url":"https://hook.example.com",
                    "method":"POST","event":"RUN_COMPLETED","header_name":"Authorization","token":"fixture-new-hook"}
                    """);
            assertThat(hookView.path("token_masked").asBoolean()).isTrue();
            assertThat(hookView.path("paused_deliveries_count").asLong()).isZero();

            assertRestored(context, jdbc, scm, newMcpSecret, hook, oldRef);
            checkWorker(ds, oldRef, user, digest);
        }
        var restarted = boot(ds);
        try (var lease = StandaloneTestEnvironment.workspaceLease(restarted); restarted) {
            assertRestored(restarted, jdbc, scm, newMcpSecret, hook, oldRef);
            assertThat(jdbc.queryForObject("SELECT token_hash FROM sessions WHERE id=?", String.class, session)).isEqualTo(digest);
            assertThat(jdbc.queryForObject("SELECT config_json FROM mcp_server_settings WHERE id=?", String.class, mcp))
                    .contains(newMcpSecret.toString()).doesNotContain("fixture-new-mcp");
            assertThat(jdbc.queryForObject("SELECT mcp_snapshot_json FROM runs WHERE id=?", String.class, run)).isEqualTo(oldConfig);
        }
    }

    private void assertSchema(JdbcTemplate jdbc) {
        var columns = jdbc.queryForList("""
                SELECT LOWER(table_name) || '.' || LOWER(column_name) FROM information_schema.columns
                WHERE LOWER(table_schema)='public'
                """, String.class);
        assertThat(columns).contains("scm_providers.secret_ref", "mcp_server_secrets.secret_ref", "outbound_hook.secret_ref",
                "secret_store_entries.ciphertext", "notification_deliveries.pause_reason", "notification_deliveries.paused_at")
                .doesNotContain("scm_providers.api_token", "mcp_server_secrets.secret_value", "outbound_hook.token",
                        "external_gate_secrets.ciphertext");
    }

    private void assertRestored(ServletWebServerApplicationContext context, JdbcTemplate jdbc, UUID scm,
            UUID mcpSecret, UUID hook, String oldRef) {
        assertThat(context.getBean(ScmProviderConfigReader.class).getRequired(scm).getApiToken()).isEqualTo("fixture-new-scm");
        assertThat(context.getBean(McpSecretValueResolver.class).resolve(mcpSecret)).contains("fixture-new-mcp");
        var port = context.getBean(SecretStorePort.class);
        assertThat(port.resolve(oldRef)).isEqualTo(EXTERNAL);
        String hookRef = jdbc.queryForObject("SELECT secret_ref FROM outbound_hook WHERE id=?", String.class, hook);
        assertThat(new String(port.resolve(hookRef), StandardCharsets.UTF_8)).isEqualTo("fixture-new-hook");
        assertThat(jdbc.queryForList("SELECT ciphertext FROM secret_store_entries", String.class))
                .hasSize(4).allSatisfy(c -> assertThat(c).startsWith("v1:").doesNotContain("fixture-"));
    }

    private String seedExternalGate(JdbcTemplate jdbc, UUID project) {
        var repo = mock(SecretStoreRepository.class);
        when(repo.save(any(SecretStoreEntry.class))).thenAnswer(call -> {
            SecretStoreEntry e = call.getArgument(0);
            jdbc.update("INSERT INTO external_gate_secrets(id,ciphertext,created_at) VALUES (?,?,CURRENT_TIMESTAMP)",
                    e.getId(), e.getCiphertext());
            return e;
        });
        String ref = new EncryptedDbSecretStore(repo, EncryptedDbSecretStore.decodeMasterKey(KEY)).store(EXTERNAL);
        jdbc.update("""
                INSERT INTO external_adapter_config(id,project_id,provider_type,display_name,active_display_name,
                    config_yaml,config_sha256,secret_ref,status,created_at,updated_at)
                VALUES ('jenkins@00000000000000000000000000000001',?,'jenkins','Fixture CI','Fixture CI','connection: {}',? ,?,
                    'ACTIVE',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """, project, "a".repeat(64), ref);
        return ref;
    }

    private JsonNode api(ServletWebServerApplicationContext context, String token, String method, String path, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + context.getWebServer().getPort() + path))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body))
                .build();
        var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("%s %s", method, path).isEqualTo(200);
        assertThat(response.body()).doesNotContain(LEGACY, "fixture-new-", "encdb://");
        return JSON.readTree(response.body()).path("data");
    }

    private ServletWebServerApplicationContext boot(DriverManagerDataSource ds) {
        Class<?> application = ds.getUrl().startsWith("jdbc:h2:") ? HgdSdlcApplication.class : ApiApplication.class;
        return (ServletWebServerApplicationContext) StandaloneTestEnvironment.application(application)
                .run("--server.port=0", "--spring.datasource.url=" + ds.getUrl(),
                        "--spring.datasource.username=" + ds.getUsername(), "--spring.datasource.password=" + ds.getPassword(),
                        "--runtime.external-gate.secret-store-encryption-key=" + KEY,
                        "--hgsdlc.worker.workspace-root=" + temp.resolve("workspace"), "--hgsdlc.worker.standalone-id=worker_solo",
                        "--hgsdlc.worker.workspace-volume-id=", "--catalog.seed.repo-url=");
    }

    private void migrateBefore(DriverManagerDataSource ds) throws Exception {
        String master;
        try (var input = getClass().getClassLoader().getResourceAsStream(MASTER)) {
            assertThat(input).isNotNull();
            master = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        String include = "  - include:\n      file: db/changelog/161-unified-secret-store.sql\n";
        assertThat(master).contains(include);
        Files.writeString(temp.resolve("prior.yaml"), master.substring(0, master.indexOf(include)));
        try (var resources = new CompositeResourceAccessor(
                new DirectoryResourceAccessor(temp), new ClassLoaderResourceAccessor())) {
            migrate(ds, "prior.yaml", resources);
        }
    }

    private void migrate(DriverManagerDataSource ds, String changelog, ResourceAccessor resources) throws Exception {
        try (var connection = ds.getConnection()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            Scope.child(Map.of(Scope.Attr.database.name(), database, Scope.Attr.resourceAccessor.name(), resources), () -> {
                var update = new CommandScope(UpdateCommandStep.COMMAND_NAME);
                update.addArgumentValue(DbUrlConnectionArgumentsCommandStep.DATABASE_ARG, database);
                update.addArgumentValue(UpdateCommandStep.CHANGELOG_FILE_ARG, changelog);
                update.execute();
            });
        }
    }
}
