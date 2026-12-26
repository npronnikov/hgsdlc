package ru.hgd.sdlc.adapters.rest.settings;

import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.config.RuntimeRetryProperties;
import ru.hgd.sdlc.application.publication.port.out.ScmProviderRegistry;
import ru.hgd.sdlc.application.settings.CatalogRepairResult;
import ru.hgd.sdlc.application.settings.SettingsService;

import java.time.Instant;
import java.util.List;

class SettingsRestMapperTest {

    @Test
    void runtimeAndLaunchCommandExposeOnlyOperatorIndependentFields() {
        var mapper = new SettingsRestMapper(Mockito.mock(ScmProviderRegistry.class), new RuntimeRetryProperties());
        var json = JsonMapper.builder().findAndAddModules().build();
        var runtime = json.valueToTree(mapper.toRuntimeSettingsResponse(runtimeSettings()));
        var command = Mockito.mock(SettingsService.AgentCommandResult.class);
        Mockito.when(command.codingAgent()).thenReturn("codex");
        Mockito.when(command.agentLaunchCommand()).thenReturn("codex-acp");
        var agent = json.valueToTree(mapper.toAgentCommandResponse(command));
        Assertions.assertEquals("qwen3-coder-plus", runtime.path("default_coding_model").asText());
        Assertions.assertEquals("codex-acp", agent.path("agent_launch_command").asText());
        for (var response : List.of(runtime, agent)) {
            Assertions.assertFalse(response.has("agent_settings_json"));
            Assertions.assertFalse(response.has("agent_settings_json_enabled"));
            Assertions.assertFalse(response.has("agent_settings_json_template"));
        }
    }

    @Test
    void repairResponseIncludesScannedSubagents() {
        Instant startedAt = Instant.parse("2026-07-08T00:00:00Z");
        Instant finishedAt = Instant.parse("2026-07-08T00:00:01Z");
        CatalogRepairResult result = new CatalogRepairResult(
                "completed",
                "ok",
                startedAt,
                finishedAt,
                "pull_remote",
                "admin",
                1,
                2,
                3,
                4,
                5,
                6,
                List.of()
        );

        CatalogRepairController.RepairResponse response = CatalogRepairController.toRepairResponse(result);

        Assertions.assertEquals(2, response.scannedSubagents());
    }

    @Test
    void runtimeSettingsResponseIncludesRetryableNodeErrorCodesFromYamlProperties() {
        RuntimeRetryProperties retryProperties = new RuntimeRetryProperties();
        retryProperties.setRetryableNodeErrorCodes(List.of("ACP_TIMEOUT", "COMMAND_EXECUTION_FAILED"));
        ScmProviderRegistry scmProviderRegistry = Mockito.mock(ScmProviderRegistry.class);
        Mockito.when(scmProviderRegistry.availableProviders()).thenReturn(List.of());
        SettingsRestMapper mapper = new SettingsRestMapper(scmProviderRegistry, retryProperties);

        SettingsController.RuntimeSettingsResponse response = mapper.toRuntimeSettingsResponse(runtimeSettings());

        Assertions.assertEquals(List.of("ACP_TIMEOUT", "COMMAND_EXECUTION_FAILED"), response.retryableNodeErrorCodes());
        Assertions.assertEquals("0 0 3 * * *", response.workspaceCleanupCron());
        Assertions.assertEquals(10, response.serverMetricIntervalSeconds());
        Assertions.assertEquals(7, response.serverMetricRetentionDays());
        Assertions.assertEquals(7, response.schedulerHistoryRetentionDays());
        Assertions.assertEquals(30, response.assistantChatRetentionDays());
        Assertions.assertEquals("qwen3-coder-plus", response.defaultCodingModel());
        Assertions.assertTrue(response.runEventsEnabled());
    }

    @Test
    void deprecatedMaintenanceFieldsRemainCompatibleWithOldAndNewClients() throws Exception {
        var json = JsonMapper.builder().findAndAddModules().build();
        var registry = Mockito.mock(ScmProviderRegistry.class);
        Mockito.when(registry.availableProviders()).thenReturn(List.of());
        var mapper = new SettingsRestMapper(registry, new RuntimeRetryProperties());
        var legacy = json.readValue("""
                {"disk_min_free_gb": 20, "workspace_retention_days_active": 11,
                 "workspace_retention_days_terminal": 30, "workspace_cleanup_cron": "0 0 4 * * *"}
                """, SettingsController.RuntimeSettingsRequest.class);
        var command = mapper.toUpdateRuntimeSettingsCommand(legacy, "operator", null);
        Assertions.assertEquals(20, command.diskMinFreeGb());
        Assertions.assertEquals(11, command.workspaceRetentionDaysActive());
        Assertions.assertEquals(30, command.workspaceRetentionDaysTerminal());
        Assertions.assertEquals("0 0 4 * * *", command.workspaceCleanupCron());
        var current = json.readValue("""
                {"workspace_retention_days_terminal": 90, "workspace_cleanup_cron": "0 0 5 * * *"}
                """, SettingsController.RuntimeSettingsRequest.class);
        var currentCommand = mapper.toUpdateRuntimeSettingsCommand(current, "operator", null);
        Assertions.assertNull(currentCommand.diskMinFreeGb());
        Assertions.assertNull(currentCommand.workspaceRetentionDaysActive());
        Assertions.assertEquals(90, currentCommand.workspaceRetentionDaysTerminal());
        var response = json.valueToTree(mapper.toRuntimeSettingsResponse(runtimeSettings()));
        Assertions.assertEquals(10, response.path("disk_min_free_gb").asInt());
        Assertions.assertEquals(10, response.path("workspace_retention_days_active").asInt());
        Assertions.assertEquals(3, response.path("workspace_retention_days_terminal").asInt());
    }

    private SettingsService.RuntimeSettings runtimeSettings() {
        return new SettingsService.RuntimeSettings(
                "/tmp/workspace",
                "qwen",
                "qwen3-coder-plus",
                900,
                4,
                2,
                1,
                3,
                130000,
                180,
                10,
                3,
                10,
                "0 0 3 * * *",
                10,
                7,
                7,
                30,
                false,
                true,
                "ru",
                "qwen --acp",
                false,
                "bench-judge@1.0",
                "https://git.example.com/catalog.git",
                "main",
                true,
                "LOCAL",
                "",
                "",
                "",
                "",
                "",
                null,
                "dev",
                "dev@example.com",
                Instant.parse("2026-07-29T00:00:00Z"),
                "admin"
        );
    }
}
