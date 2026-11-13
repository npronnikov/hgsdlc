package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.command.RunModelReplacementEntry;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.model.RunModelResolution;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentModelCatalogPort;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.RuntimeSettingsUpdatedEvent;

import java.util.List;
import java.util.Optional;

class RunModelResolutionServiceTest {
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private final CodingAgentModelCatalogPort catalogPort = Mockito.mock(CodingAgentModelCatalogPort.class);
    private final SettingsService settingsService = Mockito.mock(SettingsService.class);
    private final RunModelResolutionService service = new RunModelResolutionService(catalogPort, objectMapper, settingsService);

    @Test
    void resolvesBlankAndUnavailableModelsAndPreservesAvailableModel() {
        Mockito.when(catalogPort.loadModels("codex")).thenReturn(List.of(
                new AcpModelInfo("gpt-5.3-codex", "GPT-5.3 Codex", "default"),
                new AcpModelInfo("gpt-5.2-codex", "GPT-5.2 Codex", "stable")
        ));
        FlowModel flow = FlowModel.builder().nodes(List.of(
                NodeModel.builder().id("blank").nodeKind("ai").build(),
                NodeModel.builder().id("available").nodeKind("ai").model("gpt-5.2-codex").build(),
                NodeModel.builder().id("missing").nodeKind("ai").model("old-model").build(),
                NodeModel.builder().id("gate").nodeKind("human_approval").model("do-not-touch").build()
        )).build();

        RunModelResolution result = service.resolve(flow, "codex", null, false);

        Assertions.assertEquals("gpt-5.3-codex", result.selectedModel());
        Assertions.assertEquals("gpt-5.3-codex", result.resolvedFlow().getNodes().get(0).getModel());
        Assertions.assertEquals("gpt-5.2-codex", result.resolvedFlow().getNodes().get(1).getModel());
        Assertions.assertEquals("gpt-5.3-codex", result.resolvedFlow().getNodes().get(2).getModel());
        Assertions.assertEquals("do-not-touch", result.resolvedFlow().getNodes().get(3).getModel());
        Assertions.assertEquals(List.of("blank"), result.defaultedNodeIds());
        Assertions.assertEquals("old-model", result.replacements().getFirst().configuredModel());
        Assertions.assertEquals(RunModelResolution.Confirmation.IMPLICIT, result.confirmation());
        Assertions.assertNull(flow.getNodes().getFirst().getModel(), "source flow must not be mutated");
    }

    @Test
    void recognizesLegacyAiTypeAndRecordsExplicitConfirmation() {
        List<AcpModelInfo> models = List.of(new AcpModelInfo("model-a", "Model A", null));
        FlowModel flow = FlowModel.builder().nodes(List.of(
                NodeModel.builder().id("missing").type("AI").model("model-b").build()
        )).build();

        RunModelResolution result = service.resolve(flow, models, "model-a", true);

        Assertions.assertEquals("model-a", result.resolvedFlow().getNodes().getFirst().getModel());
        Assertions.assertEquals(RunModelResolution.Confirmation.EXPLICIT, result.confirmation());
    }

    @Test
    void recordsNotRequiredWhenOnlyBlankModelsUseRunDefault() {
        FlowModel flow = FlowModel.builder().nodes(List.of(
                NodeModel.builder().id("blank").nodeKind("ai").build()
        )).build();

        RunModelResolution result = service.resolve(
                flow,
                List.of(new AcpModelInfo("model-a", "Model A", null)),
                null,
                true
        );

        Assertions.assertEquals(List.of("blank"), result.defaultedNodeIds());
        Assertions.assertTrue(result.replacements().isEmpty());
        Assertions.assertEquals(RunModelResolution.Confirmation.NOT_REQUIRED, result.confirmation());
    }

    @Test
    void rejectsEmptyCatalog() {
        RunModelException exception = Assertions.assertThrows(
                RunModelException.class,
                () -> service.resolve(FlowModel.builder().nodes(List.of()).build(), List.of(), null, false)
        );

        Assertions.assertEquals("CODING_AGENT_MODEL_CATALOG_EMPTY", exception.getErrorCode());
    }

    @Test
    void rejectsUnavailableRequestedModel() {
        RunModelException exception = Assertions.assertThrows(
                RunModelException.class,
                () -> service.resolve(
                        FlowModel.builder().nodes(List.of()).build(),
                        List.of(new AcpModelInfo("model-a", "Model A", null)),
                        "model-b",
                        false
                )
        );

        Assertions.assertEquals("RUN_MODEL_UNAVAILABLE", exception.getErrorCode());
    }

    @Test
    void doesNotReloadWhenMissingModelCatalogIsNotDueForRefresh() {
        Mockito.when(catalogPort.loadModels("codex"))
                .thenReturn(List.of(new AcpModelInfo("model-a", "Model A", null)));
        Mockito.when(catalogPort.refreshModelsIfDue("codex"))
                .thenReturn(Optional.empty());

        RunModelException exception = Assertions.assertThrows(
                RunModelException.class,
                () -> service.resolve(
                        FlowModel.builder().nodes(List.of()).build(),
                        "codex",
                        "model-b",
                        false
                )
        );

        Assertions.assertEquals("RUN_MODEL_UNAVAILABLE", exception.getErrorCode());
        Mockito.verify(catalogPort, Mockito.times(1)).loadModels("codex");
        Mockito.verify(catalogPort, Mockito.times(1)).refreshModelsIfDue("codex");
        Mockito.verify(catalogPort, Mockito.never()).invalidateModels("codex");
    }

    @Test
    void resolvesAgainstRefreshedCatalogWhenRefreshIsDue() {
        Mockito.when(catalogPort.loadModels("codex"))
                .thenReturn(List.of(new AcpModelInfo("model-a", "Model A", null)));
        Mockito.when(catalogPort.refreshModelsIfDue("codex"))
                .thenReturn(Optional.of(List.of(new AcpModelInfo("model-b", "Model B", null))));

        RunModelResolution result = service.resolve(
                FlowModel.builder().nodes(List.of()).build(),
                "codex",
                "model-b",
                false
        );

        Assertions.assertEquals("model-b", result.selectedModel());
        Mockito.verify(catalogPort, Mockito.times(1)).loadModels("codex");
        Mockito.verify(catalogPort, Mockito.times(1)).refreshModelsIfDue("codex");
        Mockito.verify(catalogPort, Mockito.never()).invalidateModels("codex");
    }

    @Test
    void rejectsAfterOneDueRefreshWhenModelRemainsMissing() {
        Mockito.when(catalogPort.loadModels("codex"))
                .thenReturn(List.of(new AcpModelInfo("model-a", "Model A", null)));
        Mockito.when(catalogPort.refreshModelsIfDue("codex"))
                .thenReturn(Optional.of(List.of(new AcpModelInfo("model-a", "Model A", null))));

        RunModelException exception = Assertions.assertThrows(
                RunModelException.class,
                () -> service.resolve(
                        FlowModel.builder().nodes(List.of()).build(),
                        "codex",
                        "model-b",
                        false
                )
        );

        Assertions.assertEquals("RUN_MODEL_UNAVAILABLE", exception.getErrorCode());
        Mockito.verify(catalogPort, Mockito.times(1)).loadModels("codex");
        Mockito.verify(catalogPort, Mockito.times(1)).refreshModelsIfDue("codex");
        Mockito.verify(catalogPort, Mockito.never()).invalidateModels("codex");
    }

    @Test
    void invalidatesOnlyForCatalogAffectingRuntimeSettings() {
        service.onRuntimeSettingsUpdated(new RuntimeSettingsUpdatedEvent(false));
        Mockito.verify(catalogPort, Mockito.never()).invalidateAllModels();

        service.onRuntimeSettingsUpdated(new RuntimeSettingsUpdatedEvent(true));
        Mockito.verify(catalogPort).invalidateAllModels();
    }

    @Test
    void filtersBlankModelIdsBeforeSelectingDefault() {
        RunModelResolution result = service.resolve(
                FlowModel.builder().nodes(List.of()).build(),
                List.of(
                        new AcpModelInfo(" ", "Invalid", null),
                        new AcpModelInfo("model-a", "Model A", null)
                ),
                null,
                false
        );

        Assertions.assertEquals("model-a", result.selectedModel());
        Assertions.assertEquals(List.of("model-a"), result.availableModelIds());
    }

    @Test
    void usesConfiguredDefaultModelWhenNoExplicitModelRequested() {
        Mockito.when(settingsService.getRuntimeSettings()).thenReturn(runtimeSettings("model-b"));

        RunModelResolution result = service.resolve(
                FlowModel.builder().nodes(List.of()).build(),
                List.of(
                        new AcpModelInfo("model-a", "Model A", null),
                        new AcpModelInfo("model-b", "Model B", null)
                ),
                null,
                false
        );

        Assertions.assertEquals("model-b", result.selectedModel());
    }

    @Test
    void fallsBackToFirstModelWhenConfiguredDefaultMissingFromCatalog() {
        Mockito.when(settingsService.getRuntimeSettings()).thenReturn(runtimeSettings("missing-model"));

        RunModelResolution result = service.resolve(
                FlowModel.builder().nodes(List.of()).build(),
                List.of(new AcpModelInfo("model-a", "Model A", null)),
                null,
                false
        );

        Assertions.assertEquals("model-a", result.selectedModel());
    }

    @Test
    void usesFirstModelWhenNoDefaultConfigured() {
        Mockito.when(settingsService.getRuntimeSettings()).thenReturn(runtimeSettings(null));

        RunModelResolution result = service.resolve(
                FlowModel.builder().nodes(List.of()).build(),
                List.of(new AcpModelInfo("model-a", "Model A", null)),
                null,
                false
        );

        Assertions.assertEquals("model-a", result.selectedModel());
    }

    private SettingsService.RuntimeSettings runtimeSettings(String defaultCodingModel) {
        return new SettingsService.RuntimeSettings(
                "/tmp/workspace",
                "codex",
                defaultCodingModel,
                0,
                0,
                0,
                0,
                0,
                1,
                0,
                0,
                0,
                0,
                0,
                0,
                null,
                0,
                0,
                false,
                null,
                null,
                null,
                null,
                false,
                false,
                null,
                null,
                null,
                false,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null
        );
    }

    @Test
    void acceptsExactConfirmedReplacementSetRegardlessOfOrder() {
        RunModelResolution resolution = resolutionWithReplacements();
        List<RunModelReplacementEntry> confirmed = List.of(
                new RunModelReplacementEntry("review", "legacy-b", "model-a"),
                new RunModelReplacementEntry("draft", "legacy-a", "model-a")
        );

        RunModelResolution result = service.confirmReplacements(resolution, confirmed);

        Assertions.assertEquals(RunModelResolution.Confirmation.EXPLICIT, result.confirmation());
    }

    @Test
    void rejectsStaleConfirmedReplacementSet() {
        RunModelResolution resolution = resolutionWithReplacements();
        List<RunModelReplacementEntry> stale = List.of(
                new RunModelReplacementEntry("draft", "legacy-a", "model-a")
        );

        RunModelException exception = Assertions.assertThrows(
                RunModelException.class,
                () -> service.confirmReplacements(resolution, stale)
        );

        Assertions.assertEquals("RUN_MODEL_CONFIRMATION_STALE", exception.getErrorCode());
    }

    private RunModelResolution resolutionWithReplacements() {
        FlowModel flow = FlowModel.builder().nodes(List.of(
                NodeModel.builder().id("draft").nodeKind("ai").model("legacy-a").build(),
                NodeModel.builder().id("review").nodeKind("ai").model("legacy-b").build()
        )).build();
        return service.resolve(
                flow,
                List.of(new AcpModelInfo("model-a", "Model A", null)),
                "model-a",
                false
        );
    }
}
