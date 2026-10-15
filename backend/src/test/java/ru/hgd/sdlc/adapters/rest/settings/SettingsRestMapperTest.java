package ru.hgd.sdlc.adapters.rest.settings;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.config.RuntimeRetryProperties;
import ru.hgd.sdlc.application.publication.port.out.ScmProviderRegistry;
import ru.hgd.sdlc.application.settings.CatalogService;
import ru.hgd.sdlc.application.settings.SettingsService;

import java.time.Instant;
import java.util.List;

class SettingsRestMapperTest {

    @Test
    void agentCommandResponseIncludesConfiguredDefaultAlongsideSavedCommand() throws Exception {
        SettingsRestMapper mapper = new SettingsRestMapper(Mockito.mock(ScmProviderRegistry.class), new RuntimeRetryProperties());
        SettingsService.AgentCommandResult result = new SettingsService.AgentCommandResult(
                "qwen", "saved-qwen --acp", "{}", "{}", false, "configured-qwen --acp");

        String json = new com.fasterxml.jackson.databind.ObjectMapper()
                .writeValueAsString(mapper.toAgentCommandResponse(result));
        var response = new com.fasterxml.jackson.databind.ObjectMapper().readTree(json);

        Assertions.assertEquals("saved-qwen --acp", response.get("agent_launch_command").asText());
        Assertions.assertEquals("configured-qwen --acp", response.get("default_agent_launch_command").asText());
    }

    @Test
    void repairResponseIncludesScannedSubagents() {
        SettingsRestMapper mapper = new SettingsRestMapper(Mockito.mock(ScmProviderRegistry.class), new RuntimeRetryProperties());
        Instant startedAt = Instant.parse("2026-07-08T00:00:00Z");
        Instant finishedAt = Instant.parse("2026-07-08T00:00:01Z");
        CatalogService.RepairResult result = new CatalogService.RepairResult(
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

        SettingsController.RepairResponse response = mapper.toRepairResponse(result);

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
        Assertions.assertEquals("0 0 * * * *", response.workspaceCleanupCron());
        Assertions.assertEquals(10, response.serverMetricIntervalSeconds());
        Assertions.assertEquals(7, response.serverMetricRetentionDays());
        Assertions.assertEquals("qwen3-coder-plus", response.defaultCodingModel());
    }

    private SettingsService.RuntimeSettings runtimeSettings() {
        return new SettingsService.RuntimeSettings(
                "/tmp/workspace",
                "qwen",
                "qwen3-coder-plus",
                900,
                1800,
                180,
                4,
                2,
                3,
                130000,
                180,
                10,
                3,
                10,
                "0 0 * * * *",
                10,
                7,
                false,
                "ru",
                "qwen --acp",
                "{}",
                "{}",
                true,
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
