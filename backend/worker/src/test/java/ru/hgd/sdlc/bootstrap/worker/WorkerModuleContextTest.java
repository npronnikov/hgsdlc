package ru.hgd.sdlc.bootstrap.worker;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.bootstrap.WorkerApplication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkerModuleContextTest {
    @Test
    void rejectsApiRoleBeforeCreatingTheContext() {
        assertThatThrownBy(() -> WorkerApplication.main(new String[] {"--hgsdlc.application.role=api"}))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("WorkerApplication requires hgsdlc.application.role=worker");
        assertThatThrownBy(() -> WorkerApplication.main(new String[] {"--hgsdlc.application.role=unknown"}))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("hgsdlc.application.role must be one of standalone, api, worker");
    }

    @Test
    void ownedWorkspacePreparationIsOnTheWorkerClasspath() {
        var loader = WorkerModuleContextTest.class.getClassLoader();
        assertThat(loader.getResource("ru/hgd/sdlc/application/execution/service/OwnedRunWorkspacePreparation.class"))
                .isNotNull();
    }

    @Test
    void checkpointServiceIsOnTheWorkerClasspath() {
        var loader = WorkerModuleContextTest.class.getClassLoader();
        assertThat(loader.getResource("ru/hgd/sdlc/application/execution/support/CheckpointService.class")).isNotNull();
    }

    @Test
    void ownedCommandExecutionIsOnTheWorkerClasspath() {
        var loader = WorkerModuleContextTest.class.getClassLoader();
        assertThat(loader.getResource("ru/hgd/sdlc/application/execution/service/OwnedCommandNodeExecutionService.class"))
                .isNotNull();
    }

    @Test
    void promptBuilderAndLocalizedResourcesAreOnTheWorkerClasspath() {
        var loader = WorkerModuleContextTest.class.getClassLoader();
        assertThat(loader.getResource("ru/hgd/sdlc/application/execution/AgentPromptBuilder.class")).isNotNull();
        assertThat(loader.getResource("runtime/prompt-template.md")).isNotNull();
        assertThat(loader.getResource("runtime/prompt-texts.en.yaml")).isNotNull();
        assertThat(loader.getResource("runtime/prompt-texts.ru.yaml")).isNotNull();
    }

    @Test
    void codingAgentStrategiesAndRunSkillsAreOnTheWorkerClasspath() {
        var loader = WorkerModuleContextTest.class.getClassLoader();
        assertThat(loader.getResource("ru/hgd/sdlc/adapters/plugin/agent/CodexCodingAgentStrategy.class")).isNotNull();
        assertThat(loader.getResource("assistant/skills/run.md")).isNotNull();
        assertThat(loader.getResource("assistant/skills/run-node-error-codes.md")).isNotNull();
    }

    @Test
    void gateReworkWorkspacePreparationIsOnTheWorkerClasspath() {
        var loader = WorkerModuleContextTest.class.getClassLoader();
        assertThat(loader.getResource("ru/hgd/sdlc/application/execution/support/GateReworkWorkspacePreparation.class"))
                .isNotNull();
    }

    @Test
    void ownedApprovalApplierIsOnTheWorkerClasspath() {
        var loader = WorkerModuleContextTest.class.getClassLoader();
        assertThat(loader.getResource("ru/hgd/sdlc/application/execution/service/OwnedGateApprovalApplier.class"))
                .isNotNull();
    }

    @Test
    void workerClasspathIncludesPublicationAndAgentDefaults() {
        var loader = WorkerModuleContextTest.class.getClassLoader();
        assertThat(loader.getResource("runtime/publish-commit-message-template.md")).isNotNull();
        assertThat(loader.getResource("runtime/publish-pr-title-template.md")).isNotNull();
        assertThat(loader.getResource("runtime/publish-pr-body-template.md")).isNotNull();
        assertThat(loader.getResource("runtime/human-approval-commit-message-template.md")).isNotNull();
        assertThat(loader.getResource("runtime/takeover-snapshot-commit-message-template.md")).isNotNull();
        assertThat(loader.getResource("runtime/failure-snapshot-commit-message-template.md")).isNotNull();
        assertThat(loader.getResource("runtime/agent-settings-json/codex.settings.json")).isNotNull();
    }

    @Test
    void workerCompositionImportsModelDiscovery() {
        var imports = WorkerModuleConfiguration.class.getAnnotation(Import.class).value();
        assertThat(imports).extracting(Class::getName)
                .contains("ru.hgd.sdlc.bootstrap.WorkerModelCatalogConfiguration");
    }

    @Test
    void workerClasspathOmitsThePublicRuntimeController() {
        var loader = WorkerModuleContextTest.class.getClassLoader();
        assertThat(loader.getResource("ru/hgd/sdlc/domain/execution/RunEntity.class")).isNotNull();
        assertThat(loader.getResource("ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.class")).isNull();
        assertThat(loader.getResource("ru/hgd/sdlc/bootstrap/HgdSdlcApplication.class")).isNull();
    }
}
