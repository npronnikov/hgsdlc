package ru.hgd.sdlc.adapters.rest.settings;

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
