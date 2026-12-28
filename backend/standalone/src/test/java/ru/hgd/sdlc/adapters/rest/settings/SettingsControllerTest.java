package ru.hgd.sdlc.adapters.rest.settings;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.dao.DataIntegrityViolationException;
import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService;
import java.time.Instant;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.port.out.AcpModelCatalogProbe;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.settings.ScmProviderConfigReader;
import ru.hgd.sdlc.application.settings.ScmProviderConfigService;
import ru.hgd.sdlc.application.settings.ScmGitAuthService;
import ru.hgd.sdlc.application.settings.port.out.ScmProviderConfigRepository;
import ru.hgd.sdlc.application.shared.secret.SecretNotFoundException;
import ru.hgd.sdlc.application.shared.secret.SecretStorePort;
import ru.hgd.sdlc.domain.shared.ValidationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(classes = HgdSdlcApplication.class, properties = {
        "hgsdlc.scheduler.history-retention-days=30", "assistant.chat.retention-days=0"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class SettingsControllerTest {
    private static final String DEFAULT_TEAM_ID = "00000000-0000-0000-0000-000000000001";

    @MockBean
    AcpModelCatalogProbe modelProbe;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor applicationTaskExecutor;

    @Autowired
    private ru.hgd.sdlc.application.settings.SettingsService settingsService;

    @Autowired private SystemSettingStore systemSettings;
    @Autowired private ScmProviderConfigReader scmReader;
    @Autowired private ScmProviderConfigRepository scmRepository;
    @Autowired private ScmProviderConfigService scmService;
    @Autowired private SecretStorePort secretStore;
    @Autowired private ScmPrService scmPrService;
    @Autowired private ScmGitAuthService gitAuth;
    @Autowired private PlatformTransactionManager transactions;

    @Test
    void retentionPoliciesUseDatabaseValuesAndIgnoreRemovedDeploymentProperties() throws Exception {
        String token = loginAsAdmin();
        String member = loginAsTeamMember();
        try {
            mockMvc.perform(get("/api/settings/runtime").header("Authorization", "Bearer " + member))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.scheduler_history_retention_days").value(7))
                    .andExpect(jsonPath("$.data.assistant_chat_retention_days").value(30));
            org.junit.jupiter.api.Assertions.assertEquals(0, jdbc.queryForObject("""
                    SELECT COUNT(*) FROM system_settings WHERE setting_key IN
                        ('runtime.scheduler_history_retention_days', 'runtime.assistant_chat_retention_days')
                    """, Integer.class));

            mockMvc.perform(put("/api/settings/runtime").header("Authorization", "Bearer " + member)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"scheduler_history_retention_days\":5,\"assistant_chat_retention_days\":1}"))
                    .andExpect(status().isForbidden());

            mockMvc.perform(put("/api/settings/runtime").header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"scheduler_history_retention_days\":14,\"assistant_chat_retention_days\":20}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.scheduler_history_retention_days").value(14))
                    .andExpect(jsonPath("$.data.assistant_chat_retention_days").value(20));

            mockMvc.perform(put("/api/settings/runtime").header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.scheduler_history_retention_days").value(14))
                    .andExpect(jsonPath("$.data.assistant_chat_retention_days").value(20));

            for (String invalid : List.of("{\"scheduler_history_retention_days\":0}",
                    "{\"scheduler_history_retention_days\":-1}", "{\"assistant_chat_retention_days\":-1}",
                    "{\"scheduler_history_retention_days\":2.5}", "{\"assistant_chat_retention_days\":0.5}")) {
                mockMvc.perform(put("/api/settings/runtime").header("Authorization", "Bearer " + token)
                                .contentType(MediaType.APPLICATION_JSON).content(invalid))
                        .andExpect(status().isBadRequest());
            }

            org.junit.jupiter.api.Assertions.assertEquals(14, systemSettings.getSchedulerHistoryRetentionDays());
            org.junit.jupiter.api.Assertions.assertEquals(20, systemSettings.getAssistantChatRetentionDays());
            org.junit.jupiter.api.Assertions.assertEquals("14", jdbc.queryForObject("""
                    SELECT setting_value FROM system_settings WHERE setting_key='runtime.scheduler_history_retention_days'
                    """, String.class));
            org.junit.jupiter.api.Assertions.assertEquals("20", jdbc.queryForObject("""
                    SELECT setting_value FROM system_settings WHERE setting_key='runtime.assistant_chat_retention_days'
                    """, String.class));
            mockMvc.perform(put("/api/settings/runtime").header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"assistant_chat_retention_days\":0}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.scheduler_history_retention_days").value(14))
                    .andExpect(jsonPath("$.data.assistant_chat_retention_days").value(0));
        } finally {
            jdbc.update("""
                    DELETE FROM system_settings WHERE setting_key IN
                        ('runtime.scheduler_history_retention_days', 'runtime.assistant_chat_retention_days')
                    """);
        }
    }

    @Test
    void runEventsSettingCanBeEnabledAndDisabledAndSurvivesPartialUpdates() throws Exception {
        String token = loginAsAdmin();
        boolean original = settingsService.getRuntimeSettings().runEventsEnabled();
        try {
            mockMvc.perform(put("/api/settings/runtime").header("Authorization", "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"run_events_enabled\":true}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.run_events_enabled").value(true));
            mockMvc.perform(put("/api/settings/runtime").header("Authorization", "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.run_events_enabled").value(true));
            mockMvc.perform(get("/api/settings/runtime").header("Authorization", "Bearer " + token))
                    .andExpect(jsonPath("$.data.run_events_enabled").value(true));
            org.junit.jupiter.api.Assertions.assertEquals("true", jdbc.queryForObject(
                    "SELECT setting_value FROM system_settings WHERE setting_key='runtime.events.runs.enabled'", String.class));
            mockMvc.perform(put("/api/settings/runtime").header("Authorization", "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"run_events_enabled\":false}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.run_events_enabled").value(false));
            mockMvc.perform(get("/api/settings/runtime").header("Authorization", "Bearer " + token))
                    .andExpect(jsonPath("$.data.run_events_enabled").value(false));
        } finally {
            mockMvc.perform(put("/api/settings/runtime").header("Authorization", "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"run_events_enabled\":" + original + "}"))
                    .andExpect(status().isOk());
        }
    }

    @Test
    @org.junit.jupiter.api.Timeout(20)
    void concurrentPartialCapacityUpdatesCannotCommitAnInvalidCombination() throws Exception {
        String token = loginAsAdmin();
        try {
            mockMvc.perform(put("/api/settings/runtime").header("Authorization", "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"acp_max_live_processes\":10,\"assistant_max_sessions\":2,\"benchmark_max_sessions\":2}"))
                    .andExpect(status().isOk());
            var start = new java.util.concurrent.CountDownLatch(1);
            try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
                var assistant = executor.submit(() -> updateCapacityAfter(start, 6, null));
                var benchmark = executor.submit(() -> updateCapacityAfter(start, null, 6));
                start.countDown();
                int accepted = (assistant.get() ? 1 : 0) + (benchmark.get() ? 1 : 0);
                org.junit.jupiter.api.Assertions.assertEquals(1, accepted);
            }
            var saved = settingsService.getRuntimeSettings();
            org.junit.jupiter.api.Assertions.assertTrue(saved.assistantMaxSessions() + saved.benchmarkMaxSessions() < saved.acpMaxLiveProcesses());
        } finally {
            mockMvc.perform(put("/api/settings/runtime").header("Authorization", "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"acp_max_live_processes\":4,\"assistant_max_sessions\":2,\"benchmark_max_sessions\":1}"))
                    .andExpect(status().isOk());
        }
    }

    private boolean updateCapacityAfter(java.util.concurrent.CountDownLatch start, Integer assistant, Integer benchmark) throws InterruptedException {
        start.await();
        try {
            settingsService.updateRuntimeSettings(new ru.hgd.sdlc.application.settings.command.UpdateRuntimeSettingsCommand(
                    null, null, null, null, null, assistant, benchmark,
                    null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, "test"));
            return true;
        } catch (ru.hgd.sdlc.domain.shared.ValidationException | org.springframework.dao.DataAccessException expected) {
            return false;
        }
    }

    @Test
    void capacityLimitsRoundTripAndResizeTheSharedExecutorOnlyAfterAValidUpdate() throws Exception {
        String token = loginAsAdmin();
        try {
            mockMvc.perform(put("/api/settings/runtime").header("Authorization", "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"acp_max_live_processes\":20,\"assistant_max_sessions\":2,\"benchmark_max_sessions\":6}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.benchmark_max_sessions").value(6));
            Long revision = jdbc.queryForObject("""
                    SELECT CAST(setting_value AS BIGINT) FROM system_settings WHERE setting_key='_internal.settings_revision'
                    """, Long.class);
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                org.junit.jupiter.api.Assertions.assertEquals(revision, jdbc.queryForObject(
                        "SELECT settings_applied_revision FROM run_workers WHERE worker_id='worker_solo'", Long.class));
                org.junit.jupiter.api.Assertions.assertEquals(24, applicationTaskExecutor.getCorePoolSize());
                org.junit.jupiter.api.Assertions.assertEquals(24, applicationTaskExecutor.getMaxPoolSize());
            });
            mockMvc.perform(put("/api/settings/runtime").header("Authorization", "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"acp_max_live_processes\":8}"))
                    .andExpect(status().isBadRequest());
            mockMvc.perform(get("/api/settings/runtime").header("Authorization", "Bearer " + token))
                    .andExpect(jsonPath("$.data.acp_max_live_processes").value(20))
                    .andExpect(jsonPath("$.data.benchmark_max_sessions").value(6));
            org.junit.jupiter.api.Assertions.assertEquals(24, applicationTaskExecutor.getCorePoolSize());
            org.junit.jupiter.api.Assertions.assertEquals(24, applicationTaskExecutor.getMaxPoolSize());
            org.junit.jupiter.api.Assertions.assertEquals(revision, jdbc.queryForObject("""
                    SELECT CAST(setting_value AS BIGINT) FROM system_settings WHERE setting_key='_internal.settings_revision'
                    """, Long.class));
        } finally {
            mockMvc.perform(put("/api/settings/runtime").header("Authorization", "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"acp_max_live_processes\":4,\"assistant_max_sessions\":2,\"benchmark_max_sessions\":1}"))
                    .andExpect(status().isOk());
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                org.junit.jupiter.api.Assertions.assertEquals(8, applicationTaskExecutor.getCorePoolSize());
                org.junit.jupiter.api.Assertions.assertEquals(8, applicationTaskExecutor.getMaxPoolSize());
            });
        }
    }

    @Test
    void legacyAcpIdleTimeoutRequestFieldsAreIgnored() throws Exception {
        String token = loginAsAdmin();

        mockMvc.perform(put("/api/settings/runtime").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"acp_idle_timeout_seconds\":0,\"acp_gate_idle_timeout_seconds\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.acp_idle_timeout_seconds").doesNotExist())
                .andExpect(jsonPath("$.data.acp_gate_idle_timeout_seconds").doesNotExist())
                .andExpect(jsonPath("$.data.ai_timeout_seconds").exists());
    }

    @Test
    void runtimeAndAgentCommandUseEnvelopeContract() throws Exception {
        String token = loginAsAdmin();

        mockMvc.perform(get("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data.workspace_root").exists())
                .andExpect(jsonPath("$.data.coding_agent").exists())
                .andExpect(jsonPath("$.data.agent_settings_json_enabled").doesNotExist())
                .andExpect(jsonPath("$.data.agent_init_command").doesNotExist());

        mockMvc.perform(get("/api/settings/runtime/agent-command")
                        .header("Authorization", "Bearer " + token)
                        .queryParam("coding_agent", "qwen"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data.coding_agent").value("qwen"))
                .andExpect(jsonPath("$.data.agent_launch_command").exists())
                .andExpect(jsonPath("$.data.agent_settings_json_enabled").doesNotExist())
                .andExpect(jsonPath("$.data.agent_init_command").doesNotExist());
    }

    @Test
    void runtimeSettingsReadableForAuthenticatedTeamMember() throws Exception {
        String token = loginAsTeamMember();

        mockMvc.perform(get("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data.workspace_root").exists())
                .andExpect(jsonPath("$.data.coding_agent").exists());
    }

    @Test
    void runtimeSettingsUpdateRequiresOperatorRole() throws Exception {
        String token = loginAsTeamMember();
        String payload = objectMapper.writeValueAsString(Map.of(
                "workspace_root", "/tmp/hgsdlc",
                "coding_agent", "codex",
                "ai_timeout_seconds", 60
        ));

        mockMvc.perform(put("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isForbidden());
    }

    @Test
    void invalidAgentJsonIsRejectedWithoutReplacingSettingsOrEchoingInput() throws Exception {
        String token = loginAsAdmin();
        String agent = "qwen";
        String original = settingsService.getRuntimeAgentSettingsJson(agent);
        for (String invalid : List.of("{\"token\":\"private-marker\"", "[]", "null", "{} {}", "false", "{\"x\":1,\"x\":2}")) {
            String response = mockMvc.perform(put("/api/settings/runtime").header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsBytes(Map.of(
                                    "coding_agent", agent, "agent_settings_json", invalid))))
                    .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
            assertThat(response).doesNotContain("private-marker");
            assertThat(settingsService.getRuntimeAgentSettingsJson(agent)).isEqualTo(original);
        }
    }

    @Test
    void partialRuntimeSettingsPutKeepsUnspecifiedFields() throws Exception {
        String token = loginAsAdmin();
        String fullPayload = objectMapper.writeValueAsString(Map.of(
                "workspace_root", "/tmp/partial-put-check",
                "coding_agent", "qwen",
                "ai_timeout_seconds", 900
        ));
        mockMvc.perform(put("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(fullPayload))
                .andExpect(status().isOk());

        String partialPayload = objectMapper.writeValueAsString(Map.of(
                "workspace_cleanup_cron", "0 0 13 * * *"
        ));
        mockMvc.perform(put("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(partialPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.workspace_root").value("/tmp/partial-put-check"))
                .andExpect(jsonPath("$.data.workspace_cleanup_cron").value("0 0 13 * * *"));

        mockMvc.perform(put("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("workspace_cleanup_cron", "invalid cron"))))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.workspace_root").value("/tmp/partial-put-check"))
                .andExpect(jsonPath("$.data.workspace_cleanup_cron").value("0 0 13 * * *"));
    }

    @Test
    void serverMetricSettingsPersistKeepAndValidateThroughRuntimeApi() throws Exception {
        String token = loginAsAdmin();

        mockMvc.perform(get("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.server_metric_interval_seconds").value(30))
                .andExpect(jsonPath("$.data.server_metric_retention_days").value(7));

        String payload = objectMapper.writeValueAsString(Map.of(
                "server_metric_interval_seconds", 10,
                "server_metric_retention_days", 14
        ));
        mockMvc.perform(put("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.server_metric_interval_seconds").value(10))
                .andExpect(jsonPath("$.data.server_metric_retention_days").value(14));

        String keepPayload = objectMapper.writeValueAsString(Map.of(
                "ai_timeout_seconds", 900
        ));
        mockMvc.perform(put("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(keepPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.server_metric_interval_seconds").value(10))
                .andExpect(jsonPath("$.data.server_metric_retention_days").value(14));

        mockMvc.perform(get("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.server_metric_interval_seconds").value(10))
                .andExpect(jsonPath("$.data.server_metric_retention_days").value(14));

        String intervalTooSmall = objectMapper.writeValueAsString(Map.of(
                "server_metric_interval_seconds", 4
        ));
        mockMvc.perform(put("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(intervalTooSmall))
                .andExpect(status().isBadRequest());

        String intervalTooLarge = objectMapper.writeValueAsString(Map.of(
                "server_metric_interval_seconds", 3601
        ));
        mockMvc.perform(put("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(intervalTooLarge))
                .andExpect(status().isBadRequest());

        String retentionZero = objectMapper.writeValueAsString(Map.of(
                "server_metric_retention_days", 0
        ));
        mockMvc.perform(put("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(retentionZero))
                .andExpect(status().isBadRequest());
    }

    @Test
    void defaultCodingModelRoundTripsAndClearsThroughRuntimeApi() throws Exception {
        String token = loginAsAdmin();
        String payload = objectMapper.writeValueAsString(Map.of(
                "workspace_root", "/tmp/default-model-check",
                "coding_agent", "qwen",
                "ai_timeout_seconds", 900,
                "default_coding_model", "e2e-default"
        ));
        mockMvc.perform(put("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.default_coding_model").value("e2e-default"));

        mockMvc.perform(get("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.default_coding_model").value("e2e-default"));

        String partialKeepPayload = objectMapper.writeValueAsString(Map.of(
                "ai_timeout_seconds", 900
        ));
        mockMvc.perform(put("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(partialKeepPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.default_coding_model").value("e2e-default"));

        String clearPayload = objectMapper.writeValueAsString(Map.of(
                "default_coding_model", ""
        ));
        mockMvc.perform(put("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(clearPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.default_coding_model").value(nullValue()));

        mockMvc.perform(get("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.default_coding_model").value(nullValue()));
    }

    @Test
    void benchJudgeFlowRoundTripsKeepsAndClearsThroughRuntimeApi() throws Exception {
        String token = loginAsAdmin();
        String payload = objectMapper.writeValueAsString(Map.of(
                "bench_judge_flow", "bench-judge@1.0"
        ));
        mockMvc.perform(put("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.bench_judge_flow").value("bench-judge@1.0"));

        // частичный PUT без поля — значение сохраняется
        String keepPayload = objectMapper.writeValueAsString(Map.of("ai_timeout_seconds", 900));
        mockMvc.perform(put("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(keepPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.bench_judge_flow").value("bench-judge@1.0"));

        String clearPayload = objectMapper.writeValueAsString(Map.of("bench_judge_flow", ""));
        mockMvc.perform(put("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(clearPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.bench_judge_flow").value(nullValue()));
    }

    @Test
    void codingAgentModelsEndpointReturnsCatalogForExplicitAndDefaultAgent() throws Exception {
        org.mockito.Mockito.when(modelProbe.probeModels(org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(List.of(new AcpModelInfo("e2e-default", "E2E Default", null)));
        String token = loginAsAdmin();

        mockMvc.perform(get("/api/settings/coding-agent/models")
                        .header("Authorization", "Bearer " + token)
                        .queryParam("coding_agent", "qwen"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data.models[0].model_id").value("e2e-default"))
                .andExpect(jsonPath("$.data.models[0].name").value("E2E Default"));

        mockMvc.perform(get("/api/settings/coding-agent/models")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.models[0].model_id").value("e2e-default"));
    }

    @Test
    void codingAgentModelsEndpointRejectsUnknownAgentWithBadRequest() throws Exception {
        String token = loginAsAdmin();

        // wf_68069663 #4: coding_agent — пользовательский query-параметр; неизвестные агенты
        // Reject-ятся 400 до ACP-адаптера (иначе — неограниченный рост кэша + spawn-DoS пробами).
        mockMvc.perform(get("/api/settings/coding-agent/models")
                        .header("Authorization", "Bearer " + token)
                        .queryParam("coding_agent", "no-such-agent"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value("error"))
                .andExpect(jsonPath("$.error.message", org.hamcrest.Matchers.containsString("coding_agent")));
    }

    @Test
    void mcpServerCreateRequiresAdminRole() throws Exception {
        String token = loginAsTeamMember();
        String payload = objectMapper.writeValueAsString(Map.of(
                "canonical_name", "github",
                "description", "GitHub MCP",
                "enabled", true,
                "config", Map.of("connection", Map.of(
                        "type", "LOCAL_COMMAND",
                        "command", "npx"
                ))
        ));

        mockMvc.perform(post("/api/settings/mcp-servers")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isForbidden());
    }

    @Test
    void adminCanCreateAndListMcpServer() throws Exception {
        String token = loginAsAdmin();
        String name = "github-" + Instant.now().toEpochMilli();
        String payload = objectMapper.writeValueAsString(Map.of(
                "canonical_name", name.toUpperCase(),
                "description", "GitHub MCP",
                "enabled", true,
                "config", Map.of(
                        "connection", Map.of(
                                "type", "LOCAL_COMMAND",
                                "command", "npx"
                        ),
                        "environment", List.of(Map.of(
                                "name", "GITHUB_TOKEN",
                                "value", Map.of(
                                        "kind", "SECRET",
                                        "value", "ghp_secret"
                                )
                        ))
                )
        ));

        mockMvc.perform(post("/api/settings/mcp-servers")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.canonical_name").value(name))
                .andExpect(jsonPath("$.data.transport").value("STDIO"))
                .andExpect(jsonPath("$.data.required_env[0]").value("GITHUB_TOKEN"))
                .andExpect(jsonPath("$.data.config.environment[0].value.secret_id").exists())
                .andExpect(jsonPath("$.data.config.environment[0].value.configured").doesNotExist())
                .andExpect(jsonPath("$.data.config.environment[0].value.value").doesNotExist());

        mockMvc.perform(get("/api/settings/mcp-servers")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.canonical_name=='" + name + "')]").exists());
    }

    @Test
    void adminCanRenderMcpServerAgentPreview() throws Exception {
        String token = loginAsAdmin();
        String payload = objectMapper.writeValueAsString(Map.of(
                "coding_agent", "codex",
                "canonical_name", "github",
                "config", Map.of(
                        "connection", Map.of(
                                "type", "LOCAL_COMMAND",
                                "command", "npx",
                                "args", List.of("-y", "@modelcontextprotocol/server-github"),
                                "cwd", "${PROJECT_ROOT}"
                        ),
                        "environment", List.of(Map.of(
                                "name", "MODE",
                                "value", Map.of(
                                        "kind", "PLAIN",
                                        "value", "readonly"
                                )
                        ))
                )
        ));

        mockMvc.perform(post("/api/settings/mcp-servers/render-preview")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.coding_agent").value("codex"))
                .andExpect(jsonPath("$.data.format").value("toml"))
                .andExpect(jsonPath("$.data.path").value(".codex-home/config.toml"))
                .andExpect(jsonPath("$.data.content").value(org.hamcrest.Matchers.containsString("[mcp_servers.github]")))
                .andExpect(jsonPath("$.data.content").value(org.hamcrest.Matchers.containsString("command = \"npx\"")))
                .andExpect(jsonPath("$.data.content").value(org.hamcrest.Matchers.containsString("\"MODE\" = \"readonly\"")))
                .andExpect(jsonPath("$.data.additional_cli_args").isArray());
    }

    @Test
    void mcpServerJsonAgentPreviewIsPrettyPrinted() throws Exception {
        String token = loginAsAdmin();
        String payload = objectMapper.writeValueAsString(Map.of(
                "coding_agent", "qwen",
                "canonical_name", "github",
                "config", Map.of(
                        "connection", Map.of(
                                "type", "LOCAL_COMMAND",
                                "command", "npx",
                                "args", List.of("-y", "@modelcontextprotocol/server-github")
                        )
                )
        ));

        mockMvc.perform(post("/api/settings/mcp-servers/render-preview")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.coding_agent").value("qwen"))
                .andExpect(jsonPath("$.data.format").value("json"))
                .andExpect(jsonPath("$.data.path").value(".qwen/settings.json"))
                .andExpect(jsonPath("$.data.content").value(org.hamcrest.Matchers.containsString("{\n  \"mcpServers\"")))
                .andExpect(jsonPath("$.data.content").value(org.hamcrest.Matchers.containsString("\n    \"github\"")))
                .andExpect(jsonPath("$.data.content").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("{\"mcpServers\""))));
    }

    @Test
    void runtimeResponsesOmitLegacyScmCredentials() throws Exception {
        String token = loginAsAdmin();
        String payload = objectMapper.writeValueAsString(Map.ofEntries(
                Map.entry("catalog_repo_url", "git@example.com:org/repo.git"),
                Map.entry("catalog_default_branch", "main"),
                Map.entry("catalog_verify_checksum", false),
                Map.entry("publish_mode", "direct_push"),
                Map.entry("git_ssh_private_key", "private-key"),
                Map.entry("git_ssh_public_key", "public-key"),
                Map.entry("git_ssh_passphrase", "ssh-passphrase"),
                Map.entry("git_certificate", "certificate-body"),
                Map.entry("git_certificate_key", "certificate-key"),
                Map.entry("git_username", "git-user"),
                Map.entry("scm_provider", "github"),
                Map.entry("scm_api_base_url", "https://api.github.com"),
                Map.entry("scm_api_token", "token-value"),
                Map.entry("local_git_username", "Local User"),
                Map.entry("local_git_email", "local@example.com")
        ));

        mockMvc.perform(put("/api/settings/catalog")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.git_ssh_private_key").value("***"))
                .andExpect(jsonPath("$.data.git_ssh_public_key").value("public-key"))
                .andExpect(jsonPath("$.data.git_ssh_passphrase").value("***"))
                .andExpect(jsonPath("$.data.git_certificate_key").value("***"))
                .andExpect(jsonPath("$.data.local_git_username").value("Local User"))
                .andExpect(jsonPath("$.data.local_git_email").value("local@example.com"))
                .andExpect(jsonPath("$.data.git_username").doesNotExist())
                .andExpect(jsonPath("$.data.scm_provider").doesNotExist())
                .andExpect(jsonPath("$.data.scm_api_base_url").doesNotExist())
                .andExpect(jsonPath("$.data.scm_api_token").doesNotExist());

        mockMvc.perform(get("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.git_ssh_private_key").value("***"))
                .andExpect(jsonPath("$.data.git_ssh_public_key").value("public-key"))
                .andExpect(jsonPath("$.data.git_ssh_passphrase").value("***"))
                .andExpect(jsonPath("$.data.git_certificate_key").value("***"))
                .andExpect(jsonPath("$.data.local_git_username").value("Local User"))
                .andExpect(jsonPath("$.data.local_git_email").value("local@example.com"))
                .andExpect(jsonPath("$.data.git_username").doesNotExist())
                .andExpect(jsonPath("$.data.scm_provider").doesNotExist())
                .andExpect(jsonPath("$.data.scm_api_base_url").doesNotExist())
                .andExpect(jsonPath("$.data.scm_api_token").doesNotExist());
    }

    @Test
    void publishModesEndpointOffersLocalInRunLaunchContext() throws Exception {
        String token = loginAsTestUser();

        mockMvc.perform(get("/api/settings/publish-modes")
                        .header("Authorization", "Bearer " + token)
                        .queryParam("context", "run_launch"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data.options[*].code")
                        .value(org.hamcrest.Matchers.contains("branch", "direct_push", "pr", "local")))
                .andExpect(jsonPath("$.data.options[?(@.code=='branch')].label")
                        .value(org.hamcrest.Matchers.hasItem("Branch")))
                .andExpect(jsonPath("$.data.options[?(@.code=='direct_push')].label")
                        .value(org.hamcrest.Matchers.hasItem("Direct push")))
                .andExpect(jsonPath("$.data.options[?(@.code=='pr')].label")
                        .value(org.hamcrest.Matchers.hasItem("PR")))
                .andExpect(jsonPath("$.data.options[?(@.code=='local')].label")
                        .value(org.hamcrest.Matchers.hasItem("No publication")))
                .andExpect(jsonPath("$.data.options[?(@.code=='local')].enabled")
                        .value(org.hamcrest.Matchers.hasItem(true)));
    }

    @Test
    void publishModesUseSelectedProjectProviderInsteadOfLegacyCatalogCredentials() throws Exception {
        String token = loginAsAdmin();
        String providerId = createScmProvider(token, "Publish Modes Provider " + Instant.now().toEpochMilli());
        UUID projectId = createProject(token, "Publish Modes Project " + Instant.now().toEpochMilli(), providerId);
        String clearLegacyPayload = objectMapper.writeValueAsString(Map.of(
                "catalog_repo_url", "git@example.com:org/catalog.git",
                "catalog_default_branch", "main",
                "catalog_scm_provider_id", providerId,
                "scm_provider", "github",
                "scm_api_base_url", "",
                "scm_api_token", ""
        ));
        mockMvc.perform(put("/api/settings/catalog")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(clearLegacyPayload))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/settings/publish-modes")
                        .header("Authorization", "Bearer " + token)
                        .queryParam("context", "run_launch")
                        .queryParam("project_id", projectId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.options[?(@.code=='pr')].enabled")
                        .value(org.hamcrest.Matchers.hasItem(true)));
    }

    @Test
    void apiKeysListIsReadableForAuthenticatedNonAdminUser() throws Exception {
        String token = loginAsTestUser();

        mockMvc.perform(get("/api/settings/api-keys")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data").isArray());
    }

    @Test
    void apiKeysListIncludesAllowedProjectNames() throws Exception {
        String operatorToken = loginAsTestUser();
        String adminToken = loginAsAdmin();
        String projectName = "API Key Project " + Instant.now().toEpochMilli();
        UUID projectId = createProject(operatorToken, projectName);

        String createKeyPayload = objectMapper.writeValueAsString(Map.of(
                "name", "Key for " + projectName,
                "expires_at", Instant.now().plusSeconds(3600).toString(),
                "allowed_project_ids", Set.of(projectId.toString())
        ));

        mockMvc.perform(post("/api/settings/api-keys")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createKeyPayload))
                .andExpect(status().isCreated());

        mockMvc.perform(get("/api/settings/api-keys")
                        .header("Authorization", "Bearer " + operatorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].allowed_projects[*].id")
                        .value(org.hamcrest.Matchers.hasItem(projectId.toString())))
                .andExpect(jsonPath("$.data[*].allowed_projects[*].name")
                        .value(org.hamcrest.Matchers.hasItem(projectName)));
    }


    @Test
    void apiKeyProjectListCanBeEditedAfterCreation() throws Exception {
        String adminToken = loginAsAdmin();
        UUID projectA = createProject(adminToken, "Key Edit A " + Instant.now().toEpochMilli());
        UUID projectB = createProject(adminToken, "Key Edit B " + Instant.now().toEpochMilli());

        String createKeyPayload = objectMapper.writeValueAsString(Map.of(
                "name", "Editable key " + Instant.now().toEpochMilli(),
                "expires_at", Instant.now().plusSeconds(3600).toString(),
                "allowed_project_ids", Set.of(projectA.toString())
        ));
        String created = mockMvc.perform(post("/api/settings/api-keys")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createKeyPayload))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String keyId = objectMapper.readTree(created).path("data").path("key").path("id").asText();

        // PUT целиком заменяет список привязок: A → B
        String editPayload = objectMapper.writeValueAsString(Map.of(
                "allowed_project_ids", Set.of(projectB.toString())
        ));
        mockMvc.perform(put("/api/settings/api-keys/{id}/projects", keyId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(editPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.allowed_project_ids")
                        .value(org.hamcrest.Matchers.containsInAnyOrder(projectB.toString())));

        // пустой список отвергается
        mockMvc.perform(put("/api/settings/api-keys/{id}/projects", keyId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("allowed_project_ids", Set.of()))))
                .andExpect(status().isBadRequest());

        // не-админ не может редактировать
        String userToken = loginAsTestUser();
        mockMvc.perform(put("/api/settings/api-keys/{id}/projects", keyId)
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(editPayload))
                .andExpect(status().isForbidden());
    }

    @Test
    void gitlabProviderCanBeCreatedWithDefaultApiUrl() throws Exception {
        String token = loginAsAdmin();
        mockMvc.perform(get("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.scm_providers[?(@.value == 'gitlab')].label").value(hasItem("GitLab")))
                .andExpect(jsonPath("$.data.scm_providers[?(@.value == 'gitlab')].default_api_base_url")
                        .value(hasItem("https://gitlab.com")));

        String payload = objectMapper.writeValueAsString(Map.of(
                "name", "GitLab " + UUID.randomUUID(),
                "scm_provider", "gitlab",
                "username", "gitlab-bot",
                "api_token", "gitlab-test-token"
        ));

        mockMvc.perform(post("/api/settings/scm-providers")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.scm_provider").value("gitlab"))
                .andExpect(jsonPath("$.data.api_base_url").value("https://gitlab.com"))
                .andExpect(jsonPath("$.data.enabled").value(true))
                .andExpect(jsonPath("$.data.token_masked").value(true))
                .andExpect(jsonPath("$.data.api_token").doesNotExist());
    }

    @Test
    void scmProvidersCrudMasksTokenAndReturnsConfiguredProvider() throws Exception {
        String token = loginAsAdmin();
        String providerName = "GitHub Enterprise " + Instant.now().toEpochMilli();
        String payload = objectMapper.writeValueAsString(Map.of(
                "name", providerName,
                "scm_provider", "github",
                "api_base_url", "https://github.example.com/api/v3",
                "username", "git-bot",
                "api_token", "secret-token"
        ));

        String createBody = mockMvc.perform(post("/api/settings/scm-providers")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data.name").value(providerName))
                .andExpect(jsonPath("$.data.scm_provider").value("github"))
                .andExpect(jsonPath("$.data.api_base_url").value("https://github.example.com/api/v3"))
                .andExpect(jsonPath("$.data.username").value("git-bot"))
                .andExpect(jsonPath("$.data.token_masked").value(true))
                .andExpect(jsonPath("$.data.api_token").doesNotExist())
                .andReturn()
                .getResponse()
                .getContentAsString();

        String providerId = objectMapper.readTree(createBody).path("data").path("id").asText();
        UUID id = UUID.fromString(providerId);
        String originalRef = scmRepository.findById(id).orElseThrow().getSecretRef();
        assertThat(originalRef).startsWith("encdb://").doesNotContain("secret-token");
        assertThat(scmReader.getRequired(id).getApiToken()).isEqualTo("secret-token");
        assertThat(secretCiphertext(originalRef)).startsWith("v1:").doesNotContain("secret-token");

        String preservedPayload = objectMapper.writeValueAsString(Map.of(
                "name", providerName, "scm_provider", "github",
                "api_base_url", "https://github.example.com/api/v3", "username", "git-bot"
        ));
        mockMvc.perform(patch("/api/settings/scm-providers/{providerId}", providerId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(preservedPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.token_masked").value(true));
        assertThat(scmRepository.findById(id).orElseThrow().getSecretRef()).isEqualTo(originalRef);

        String rotatedPayload = objectMapper.writeValueAsString(Map.of(
                "name", providerName, "scm_provider", "github",
                "api_base_url", "https://github.example.com/api/v3", "username", "git-ci",
                "api_token", "rotated-token"
        ));
        mockMvc.perform(patch("/api/settings/scm-providers/{providerId}", providerId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(rotatedPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.token_masked").value(true))
                .andExpect(jsonPath("$.data.api_token").doesNotExist())
                .andExpect(jsonPath("$.data.secret_ref").doesNotExist());
        String rotatedRef = scmRepository.findById(id).orElseThrow().getSecretRef();
        assertThat(rotatedRef).isNotEqualTo(originalRef);
        assertThat(scmReader.getRequired(id).getApiToken()).isEqualTo("rotated-token");
        assertThatThrownBy(() -> secretStore.resolve(originalRef)).isInstanceOf(SecretNotFoundException.class);
        String updatePayload = objectMapper.writeValueAsString(Map.of(
                "name", providerName + " Updated",
                "scm_provider", "github",
                "api_base_url", "https://github.example.com/api/v3",
                "username", "git-ci",
                "api_token", ""
        ));

        mockMvc.perform(patch("/api/settings/scm-providers/{providerId}", providerId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(updatePayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value(providerName + " Updated"))
                .andExpect(jsonPath("$.data.username").value("git-ci"))
                .andExpect(jsonPath("$.data.token_masked").value(false))
                .andExpect(jsonPath("$.data.api_token").doesNotExist());

        mockMvc.perform(get("/api/settings/scm-providers")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data[*].id").value(org.hamcrest.Matchers.hasItem(providerId)))
                .andExpect(jsonPath("$.data[*].name").value(org.hamcrest.Matchers.hasItem(providerName + " Updated")))
                .andExpect(jsonPath("$.data[*].api_token").doesNotExist());
        assertThat(scmRepository.findById(id).orElseThrow().getSecretRef()).isNull();
        assertThat(scmReader.getRequired(id).getApiToken()).isEmpty();
        assertThatThrownBy(() -> secretStore.resolve(rotatedRef)).isInstanceOf(SecretNotFoundException.class);

        scmService.update(id, providerName, "github", "https://github.example.com/api/v3", "git-ci", "delete-me");
        String deleteRef = scmRepository.findById(id).orElseThrow().getSecretRef();
        mockMvc.perform(delete("/api/settings/scm-providers/{providerId}", id)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNoContent());
        assertThat(scmRepository.findById(id)).isEmpty();
        assertThatThrownBy(() -> secretStore.resolve(deleteRef)).isInstanceOf(SecretNotFoundException.class);
    }

    @Test
    void scmSecretLifecycleRollsBackTogetherWithProvider() {
        String name = "SCM rollback " + UUID.randomUUID();
        TransactionTemplate tx = new TransactionTemplate(transactions);
        long countBefore = secretCount();
        assertThatThrownBy(() -> scmService.create("x".repeat(256), "github", "https://api.github.com", "bot", "invalid"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(secretCount()).isEqualTo(countBefore);
        tx.executeWithoutResult(status -> {
            scmService.create(name, "github", "https://api.github.com", "bot", "original-token");
            status.setRollbackOnly();
        });
        assertThat(scmRepository.findByNameIgnoreCase(name)).isEmpty();
        assertThat(secretCount()).isEqualTo(countBefore);

        UUID id = scmService.create(name, "github", "https://api.github.com", "bot", "original-token").id();
        String originalRef = scmRepository.findById(id).orElseThrow().getSecretRef();
        try {
            tx.executeWithoutResult(status -> {
                scmService.update(id, name, "github", "https://api.github.com", "new-bot", "replacement-token");
                status.setRollbackOnly();
            });
            assertThat(scmReader.getRequired(id)).satisfies(config -> {
                assertThat(config.getSecretRef()).isEqualTo(originalRef);
                assertThat(config.getUsername()).isEqualTo("bot");
                assertThat(config.getApiToken()).isEqualTo("original-token");
            });
            assertThat(secretCount()).isEqualTo(countBefore + 1);

            tx.executeWithoutResult(status -> {
                scmService.delete(id, "admin");
                status.setRollbackOnly();
            });
            assertThat(scmReader.getRequired(id).getApiToken()).isEqualTo("original-token");
            assertThat(secretCount()).isEqualTo(countBefore + 1);
        } finally {
            scmService.delete(id, "admin");
        }
        assertThat(secretCount()).isEqualTo(countBefore);
    }

    @Test
    void scmReaderRefreshesCachedProviderAfterConcurrentRotation() {
        String name = "SCM rotation " + UUID.randomUUID();
        UUID id = scmService.create(name, "github", "https://api.github.com", "old-bot", "old-token").id();
        TransactionTemplate readerTx = new TransactionTemplate(transactions);
        readerTx.setReadOnly(true);
        try (var writer = Executors.newSingleThreadExecutor()) {
            readerTx.executeWithoutResult(status -> {
                String oldRef = scmRepository.findById(id).orElseThrow().getSecretRef();
                try {
                    writer.submit(() -> scmService.update(id, name, "github", "https://github.example.com/api/v3",
                            "new-bot", "new-token")).get(10, TimeUnit.SECONDS);
                } catch (Exception ex) {
                    throw new AssertionError("Concurrent SCM rotation failed", ex);
                }
                assertThat(scmReader.getRequired(id)).satisfies(config -> {
                    assertThat(config.getSecretRef()).isNotEqualTo(oldRef);
                    assertThat(config.getApiBaseUrl()).isEqualTo("https://github.example.com/api/v3");
                    assertThat(config.getUsername()).isEqualTo("new-bot");
                    assertThat(config.getApiToken()).isEqualTo("new-token");
                });
            });
            String ref = scmRepository.findById(id).orElseThrow().getSecretRef();
            secretStore.delete(ref);
            assertThat(scmReader.getRequiredMetadata(id).getName()).isEqualTo(name);
            assertThatThrownBy(() -> scmReader.getRequired(id))
                    .isInstanceOf(ValidationException.class).hasMessage("SCM API token is unavailable");
        } finally {
            scmService.delete(id, "admin");
        }
    }

    @Test
    void storedScmCredentialAuthenticatesRealApiClient() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> authorization = new AtomicReference<>();
        server.createContext("/repos/example/repository/pulls/7", exchange -> {
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] body = "{\"state\":\"closed\",\"merged\":true,\"merge_commit_sha\":\"abc123\"}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (var response = exchange.getResponseBody()) {
                response.write(body);
            }
        });
        server.start();
        UUID id = null;
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            id = scmService.create("SCM API " + UUID.randomUUID(), "github", base, "bot", "api-test-token").id();
            var config = scmReader.getRequired(id);
            var state = scmPrService.fetchPrState(new PrCoordinates("example", "repository", 7), config.getApiToken(),
                    config.getScmProvider(), config.getApiBaseUrl(), config.getUsername());
            assertThat(state.merged()).isTrue();
            assertThat(authorization.get()).isEqualTo("Bearer api-test-token");
        } finally {
            server.stop(0);
            if (id != null) {
                scmService.delete(id, "admin");
            }
        }
    }

    @Test
    void storedScmCredentialAuthenticatesRealGitCloneAndPush(@TempDir Path directory) throws Exception {
        runGit(directory, List.of("git", "init", "--bare", "-b", "main", "remote.git"));
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> expectedAuth = new AtomicReference<>(basicAuth("old-bot", "old-git-token"));
        server.createContext("/remote.git", exchange -> serveGitHttp(exchange, directory, expectedAuth.get()));
        server.start();
        UUID id = null;
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            String remote = base + "/remote.git";
            String name = "SCM Git " + UUID.randomUUID();
            id = scmService.create(name, "github", base, "old-bot", "old-git-token").id();
            runGit(directory, gitAuth.applyHttpAuth(List.of("git", "clone", remote, "checkout"), remote,
                    scmReader.getRequired(id)));

            Path checkout = directory.resolve("checkout");
            Files.writeString(checkout.resolve("README.md"), "# Secret Store Git fixture\n");
            runGit(checkout, List.of("git", "add", "README.md"));
            runGit(checkout, List.of("git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.test",
                    "-c", "commit.gpgsign=false", "commit", "-m", "Initial"));

            scmService.update(id, name, "github", base, "new-bot", "new-git-token");
            expectedAuth.set(basicAuth("new-bot", "new-git-token"));
            runGit(checkout, gitAuth.applyHttpAuth(List.of("git", "push", "origin", "main"), remote,
                    scmReader.getRequired(id)));

            runGit(directory, gitAuth.applyHttpAuth(List.of("git", "clone", remote, "verified"), remote,
                    scmReader.getRequired(id)));
            assertThat(Files.readString(directory.resolve("verified/README.md"))).isEqualTo("# Secret Store Git fixture\n");
        } finally {
            server.stop(0);
            if (id != null) {
                scmService.delete(id, "admin");
            }
        }
    }

    private String basicAuth(String username, String token) {
        return "Basic " + Base64.getEncoder().encodeToString((username + ":" + token).getBytes(StandardCharsets.UTF_8));
    }

    private void runGit(Path directory, List<String> command) throws Exception {
        Path output = Files.createTempFile("hgsdlc-git-test-", ".log");
        try {
            ProcessBuilder builder = new ProcessBuilder(command).directory(directory.toFile())
                    .redirectErrorStream(true).redirectOutput(output.toFile());
            builder.environment().put("GIT_TERMINAL_PROMPT", "0");
            builder.environment().put("GIT_CONFIG_NOSYSTEM", "1");
            builder.environment().put("GIT_CONFIG_GLOBAL", "/dev/null");
            Process process = builder.start();
            try {
                assertThat(process.waitFor(15, TimeUnit.SECONDS)).as("Git test command completed").isTrue();
                assertThat(process.exitValue()).withFailMessage("Git failed: %s", Files.readString(output)).isZero();
            } finally {
                process.destroyForcibly();
            }
        } finally {
            Files.deleteIfExists(output);
        }
    }

    // Same smart-HTTP CGI protocol as testing/tools/run-execution-baseline/git.cjs.
    private void serveGitHttp(HttpExchange exchange, Path directory, String expectedAuth) throws IOException {
        try {
            if (!expectedAuth.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                exchange.getResponseHeaders().set("WWW-Authenticate", "Basic realm=\"fixture\"");
                exchange.sendResponseHeaders(401, -1);
                return;
            }
            byte[] request = exchange.getRequestBody().readAllBytes();
            ProcessBuilder builder = new ProcessBuilder("git", "http-backend").redirectError(ProcessBuilder.Redirect.DISCARD);
            var environment = builder.environment();
            environment.put("GIT_PROJECT_ROOT", directory.toString());
            environment.put("GIT_HTTP_EXPORT_ALL", "1");
            environment.put("PATH_INFO", exchange.getRequestURI().getPath());
            environment.put("QUERY_STRING", java.util.Objects.toString(exchange.getRequestURI().getRawQuery(), ""));
            environment.put("REQUEST_METHOD", exchange.getRequestMethod());
            environment.put("CONTENT_TYPE", exchange.getRequestHeaders().getFirst("Content-Type") == null
                    ? "" : exchange.getRequestHeaders().getFirst("Content-Type"));
            environment.put("CONTENT_LENGTH", Integer.toString(request.length));
            environment.put("HTTP_GIT_PROTOCOL", java.util.Objects.toString(exchange.getRequestHeaders().getFirst("Git-Protocol"), ""));
            environment.put("HTTP_CONTENT_ENCODING", java.util.Objects.toString(exchange.getRequestHeaders().getFirst("Content-Encoding"), ""));
            environment.put("REMOTE_USER", "fixture");
            Process backend = builder.start();
            try {
                try (var input = backend.getOutputStream()) {
                    input.write(request);
                }
                byte[] response = backend.getInputStream().readAllBytes();
                String raw = new String(response, StandardCharsets.ISO_8859_1);
                int separator = raw.indexOf("\r\n\r\n");
                if (separator < 0) {
                    throw new IOException("Git CGI did not return HTTP headers");
                }
                int statusCode = 200;
                for (String line : raw.substring(0, separator).split("\r\n")) {
                    int colon = line.indexOf(':');
                    String header = line.substring(0, colon);
                    String value = line.substring(colon + 1).trim();
                    if ("Status".equalsIgnoreCase(header)) {
                        statusCode = Integer.parseInt(value.split(" ", 2)[0]);
                    } else {
                        exchange.getResponseHeaders().add(header, value);
                    }
                }
                int bodyOffset = separator + 4;
                exchange.sendResponseHeaders(statusCode, response.length - bodyOffset);
                exchange.getResponseBody().write(response, bodyOffset, response.length - bodyOffset);
            } finally {
                backend.destroyForcibly();
            }
        } finally {
            exchange.close();
        }
    }

    private long secretCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM secret_store_entries", Long.class);
    }

    private String secretCiphertext(String ref) {
        return jdbc.queryForObject("SELECT ciphertext FROM secret_store_entries WHERE id = ?", String.class,
                UUID.fromString(ref.substring("encdb://".length())));
    }

    @Test
    void catalogSettingsPersistSelectedScmProviderId() throws Exception {
        String token = loginAsAdmin();
        String providerId = createScmProvider(token, "Catalog Provider " + Instant.now().toEpochMilli());
        String payload = objectMapper.writeValueAsString(Map.of(
                "catalog_repo_url", "git@example.com:org/catalog.git",
                "catalog_default_branch", "main",
                "catalog_verify_checksum", true,
                "catalog_scm_provider_id", providerId,
                "local_git_username", "Local User",
                "local_git_email", "local@example.com"
        ));

        mockMvc.perform(put("/api/settings/catalog")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.catalog_scm_provider_id").value(providerId));

        mockMvc.perform(get("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.catalog_scm_provider_id").value(providerId));
    }

    @Test
    void catalogDestinationConflictsHaveAnActionableErrorCode() throws Exception {
        String token = loginAsAdmin();
        String providerId = createScmProvider(token, "Provider With Open Catalog PR " + UUID.randomUUID());
        String authorization = "Bearer " + token;
        mockMvc.perform(put("/api/settings/catalog")
                        .header("Authorization", authorization)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "catalog_default_branch", "main", "catalog_scm_provider_id", providerId))))
                .andExpect(status().isOk());

        UUID requestId = UUID.randomUUID();
        try {
            jdbc.update("""
                    INSERT INTO publication_requests(id, entity_type, entity_id, version, canonical_name, author,
                        status, created_at, updated_at)
                    VALUES (?, 'SKILL', 'settings-mvc-fixture', '1.0', 'settings-mvc-fixture@1.0',
                        'test', 'PUBLISHING', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                    """, requestId);
            jdbc.update("""
                    INSERT INTO publication_jobs(id, request_id, entity_type, entity_id, version, status, step,
                        branch_name, pr_url, created_at)
                    VALUES (?, ?, 'SKILL', 'settings-mvc-fixture', '1.0', 'COMPLETED', 'completed',
                        'publish/settings-mvc-fixture', 'https://other.example/team/catalog/pull/42', CURRENT_TIMESTAMP)
                    """, UUID.randomUUID(), requestId);

            mockMvc.perform(put("/api/settings/catalog")
                            .header("Authorization", authorization)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"catalog_default_branch\":\"release\"}"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.error.code").value("catalog_pr_pending"))
                    .andExpect(jsonPath("$.error.message")
                            .value("Merge or close open catalog PRs and wait for their statuses to update."));
            mockMvc.perform(patch("/api/settings/scm-providers/{id}", providerId)
                            .header("Authorization", authorization)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"name":"Changed provider","scm_provider":"github","api_base_url":"https://other.example"}
                                    """))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.error.code").value("catalog_pr_pending"));
            mockMvc.perform(delete("/api/settings/scm-providers/{id}", providerId)
                            .header("Authorization", authorization))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.error.code").value("catalog_pr_pending"));
        } finally {
            jdbc.update("DELETE FROM publication_requests WHERE id = ?", requestId);
            mockMvc.perform(delete("/api/settings/scm-providers/{id}", providerId)
                            .header("Authorization", authorization))
                    .andExpect(status().isNoContent());
        }
    }

    @Test
    void deleteScmProviderClearsProjectAndCatalogReferences() throws Exception {
        String token = loginAsAdmin();
        String providerId = createScmProvider(token, "Provider To Delete " + Instant.now().toEpochMilli());
        String projectName = "Provider Delete Project " + Instant.now().toEpochMilli();
        UUID projectId = createProject(token, projectName, providerId);
        String catalogPayload = objectMapper.writeValueAsString(Map.of(
                "catalog_repo_url", "git@example.com:org/catalog.git",
                "catalog_default_branch", "main",
                "catalog_verify_checksum", true,
                "catalog_scm_provider_id", providerId,
                "local_git_username", "Local User",
                "local_git_email", "local@example.com"
        ));

        mockMvc.perform(put("/api/settings/catalog")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(catalogPayload))
                .andExpect(status().isOk());

        mockMvc.perform(delete("/api/settings/scm-providers/{providerId}", providerId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/settings/scm-providers")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].id").value(not(hasItem(providerId))));

        mockMvc.perform(get("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.catalog_scm_provider_id").value(nullValue()));

        mockMvc.perform(get("/api/projects/{projectId}", projectId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.scm_provider_id").value(nullValue()));
    }

    private static final java.util.Map<String, String> TOKEN_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    private String loginAsTestUser() throws Exception {
        String cached = TOKEN_CACHE.get("test");
        if (cached != null) {
            return cached;
        }
        String payload = objectMapper.writeValueAsString(Map.of(
                "username", "test",
                "password", "test"
        ));

        String response = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        String token = objectMapper.readTree(response).path("data").path("token").asText();
        TOKEN_CACHE.put("test", token);
        return token;
    }

    private String loginAsAdmin() throws Exception {
        String cached = TOKEN_CACHE.get("admin");
        if (cached != null) {
            return cached;
        }
        String payload = objectMapper.writeValueAsString(Map.of(
                "username", "admin",
                "password", "admin"
        ));

        String response = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        String token = objectMapper.readTree(response).path("data").path("token").asText();
        TOKEN_CACHE.put("admin", token);
        return token;
    }

    private String loginAsTeamMember() throws Exception {
        String adminToken = loginAsAdmin();
        String username = "settings_member_" + Instant.now().toEpochMilli();
        String password = "password123";
        String createBody = objectMapper.writeValueAsString(Map.of(
                "username", username,
                "display_name", "Settings Team Member",
                "password", password,
                "roles", java.util.List.of("FLOW_CONFIGURATOR")
        ));

        String createResponse = mockMvc.perform(post("/api/admin/users")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();

        String userId = objectMapper.readTree(createResponse).path("data").path("id").asText();
        String updateBody = objectMapper.writeValueAsString(Map.of(
                "team_role", "TEAM_MEMBER",
                "team_id", DEFAULT_TEAM_ID
        ));

        mockMvc.perform(patch("/api/admin/users/{userId}", userId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(updateBody))
                .andExpect(status().isOk());

        String payload = objectMapper.writeValueAsString(Map.of(
                "username", username,
                "password", password
        ));

        String response = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        return objectMapper.readTree(response).path("data").path("token").asText();
    }

    private UUID createProject(String token, String projectName) throws Exception {
        String providerId = createScmProvider(token, "Project Helper Provider " + Instant.now().toEpochMilli());
        return createProject(token, projectName, providerId);
    }

    private UUID createProject(String token, String projectName, String providerId) throws Exception {
        String createPayload = objectMapper.writeValueAsString(Map.of(
                "name", projectName,
                "description", "Project for API key name resolution",
                "scm_provider_id", providerId,
                "repositories", List.of(Map.of(
                        "alias", "main",
                        "repo_url", "https://example.com/" + projectName.replace(' ', '-').toLowerCase() + ".git",
                        "default_branch", "main"
                ))
        ));

        String createBody = mockMvc.perform(post("/api/projects")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createPayload))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        return UUID.fromString(objectMapper.readTree(createBody).path("data").path("id").asText());
    }

    private String createScmProvider(String token, String name) throws Exception {
        String payload = objectMapper.writeValueAsString(Map.of(
                "name", name,
                "scm_provider", "github",
                "api_base_url", "https://api.example.com",
                "username", "git-bot",
                "api_token", "secret-token"
        ));

        String response = mockMvc.perform(post("/api/settings/scm-providers")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();

        return objectMapper.readTree(response).path("data").path("id").asText();
    }
}
