package ru.hgd.sdlc.adapters.plugin.assistant;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.assistant.model.AssistantChatModels;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.service.RunModelResolutionService;
import ru.hgd.sdlc.application.assistant.service.AssistantModelCatalog;
import ru.hgd.sdlc.application.settings.AgentWorkspaceSettings;
import ru.hgd.sdlc.application.settings.WorkerExecutionSettings;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Catalog mapping for the chat-open selector: the assistant adapter reuses the shared
 * per-agent catalog (RunModelResolutionService) with the same agent-resolution semantics
 * as live sessions, seeds currentModelId from default_coding_model, and degrades to an
 * empty list on any probe failure instead of throwing.
 */
class AssistantAcpAdapterChatModelCatalogTest {

    private final AssistantAcpSessionStore sessionStore = mock(AssistantAcpSessionStore.class);
    private final RunModelResolutionService runModelResolutionService = mock(RunModelResolutionService.class);
    private final AgentWorkspaceSettings agents = mock(AgentWorkspaceSettings.class);
    private final SettingsRepository settings = mock(SettingsRepository.class);
    private final AssistantAcpAdapter adapter =
            new AssistantAcpAdapter(sessionStore, new AssistantModelCatalog(agents, settings, runModelResolutionService));

    private void stubSettings(String codingAgent, String defaultCodingModel) {
        var defaultSetting = Optional.ofNullable(defaultCodingModel)
                .map(model -> SystemSetting.builder().settingValue(model).build());
        when(settings.findById(WorkerExecutionSettings.DEFAULT_CODING_MODEL_KEY)).thenReturn(defaultSetting);
        when(agents.getRuntimeCodingAgent()).thenReturn(codingAgent);
    }

    private void stubCatalog(String agent, AcpModelInfo... models) {
        when(runModelResolutionService.loadModels(agent)).thenReturn(List.of(models));
    }

    /** Stored agent flows straight through; default_coding_model seeds the current pick. */
    @Test
    void mapsCatalogAndSeedsKnownDefaultModel() {
        stubSettings("qwen", "qwen-plus");
        stubCatalog("qwen",
                new AcpModelInfo("qwen-max", "Qwen Max", "flagship"),
                new AcpModelInfo("qwen-plus", "Qwen Plus", "fast"));

        AssistantChatModels models = adapter.chatModelCatalog();

        assertEquals(List.of("qwen-max", "qwen-plus"),
                models.availableModels().stream().map(AssistantChatModels.Model::modelId).toList());
        assertEquals("qwen-plus", models.currentModelId());
    }

    /** default_coding_model outside the catalog (stale setting) must not seed a dead pick. */
    @Test
    void unknownDefaultModelLeavesCurrentEmpty() {
        stubSettings("qwen", "removed-model");
        stubCatalog("qwen", new AcpModelInfo("qwen-max", "Qwen Max", null));

        AssistantChatModels models = adapter.chatModelCatalog();

        assertEquals(1, models.availableModels().size());
        assertNull(models.currentModelId());
    }

    /** Agent resolution mirrors AssistantAcpSessionStore.agentName(): null -> claude, junk -> qwen. */
    @Test
    void unsetAgentFallsBackToClaudeAndJunkFallsBackToQwen() {
        stubSettings(null, null);
        stubCatalog("claude", new AcpModelInfo("sonnet", "Claude Sonnet", null));

        assertEquals(List.of("sonnet"),
                adapter.chatModelCatalog().availableModels().stream()
                        .map(AssistantChatModels.Model::modelId).toList());

        stubSettings("  definitely-not-an-agent  ", null);
        stubCatalog("qwen", new AcpModelInfo("qwen-max", "Qwen Max", null));

        assertEquals(List.of("qwen-max"),
                adapter.chatModelCatalog().availableModels().stream()
                        .map(AssistantChatModels.Model::modelId).toList());
    }

    /** Probe failures (catalog unavailable, process limit) degrade to empty — never throw. */
    @Test
    void probeFailureDegradesToEmpty() {
        stubSettings("qwen", null);
        // doThrow, not when(): re-stubbing a throwing stub via when() would fire the old throw.
        doThrow(RunModelException.catalogUnavailable())
                .when(runModelResolutionService).loadModels("qwen");

        AssistantChatModels models = adapter.chatModelCatalog();

        assertTrue(models.availableModels().isEmpty());

        doThrow(new AcpProcessLimitReachedException("limit", Map.of()))
                .when(runModelResolutionService).loadModels("qwen");

        AssistantChatModels limited = adapter.chatModelCatalog();

        assertTrue(limited.availableModels().isEmpty());
    }
}
