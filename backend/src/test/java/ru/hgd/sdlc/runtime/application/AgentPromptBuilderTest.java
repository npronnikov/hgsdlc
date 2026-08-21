package ru.hgd.sdlc.runtime.application;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.core.io.ClassPathResource;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;
import ru.hgd.sdlc.application.execution.AgentPromptBuilder;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.application.settings.SettingsService;

class AgentPromptBuilderTest {

    @Test
    void buildConvertsAbsoluteInputPathToWorkspaceRelativePath() {
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        Mockito.when(settingsService.getPromptLanguage()).thenReturn("ru");
        AgentPromptBuilder builder = new AgentPromptBuilder(
                new ClassPathResource("runtime/prompt-template.md"),
                new ClassPathResource("runtime/prompt-texts.en.yaml"),
                new ClassPathResource("runtime/prompt-texts.ru.yaml"),
                settingsService
        );

        String workspaceRoot = "/tmp/workspace/f1df1971-c0da-4422-88d2-7f9220ec724f";
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .workspaceRoot(workspaceRoot)
                .featureRequest("Собрать план реализации")
                .build();
        FlowModel flowModel = FlowModel.builder()
                .startNodeId("ai-implementation-plan")
                .build();
        NodeModel node = NodeModel.builder()
                .id("ai-implementation-plan")
                .instruction("Сформируй implementation plan")
                .producedArtifacts(List.of(PathRequirement.builder()
                        .scope("run")
                        .path("implementation-plan.md")
                        .required(true)
                        .build()))
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .nodeId("ai-implementation-plan")
                .attemptNo(1)
                .build();
        List<Map<String, Object>> context = List.of(Map.of(
                "type", "artifact_ref",
                "artifact_key", "questions",
                "path", workspaceRoot + "/.hgsdlc/nodes/human-answer-questions/attempt-1/questions.md",
                "transfer_mode", "by_ref"
        ));

        AgentPromptBuilder.AgentPromptPackage promptPackage = builder.build(
                run,
                flowModel,
                node,
                execution,
                context,
                List.of()
        );

        String prompt = promptPackage.prompt();
        Assertions.assertTrue(prompt.contains("questions: .hgsdlc/nodes/human-answer-questions/attempt-1/questions.md"));
        Assertions.assertFalse(prompt.contains(workspaceRoot));
        Assertions.assertFalse(prompt.contains("Собрать план реализации"));
        Assertions.assertFalse(prompt.contains("Запрос пользователя:"));
    }

    @Test
    void buildDoesNotRelativizeInputPathThatEscapesWorkspace() {
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        Mockito.when(settingsService.getPromptLanguage()).thenReturn("en");
        AgentPromptBuilder builder = new AgentPromptBuilder(
                new ClassPathResource("runtime/prompt-template.md"),
                new ClassPathResource("runtime/prompt-texts.en.yaml"),
                new ClassPathResource("runtime/prompt-texts.ru.yaml"),
                settingsService
        );

        String workspaceRoot = "/tmp/workspace/run-1";
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .workspaceRoot(workspaceRoot)
                .featureRequest("Build plan")
                .build();
        FlowModel flowModel = FlowModel.builder()
                .startNodeId("ai-plan")
                .build();
        NodeModel node = NodeModel.builder()
                .id("ai-plan")
                .instruction("Create implementation plan")
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .nodeId("ai-plan")
                .attemptNo(1)
                .build();
        String escapingPath = workspaceRoot + "/../secret.md";

        AgentPromptBuilder.AgentPromptPackage promptPackage = builder.build(
                run,
                flowModel,
                node,
                execution,
                List.of(Map.of(
                        "type", "artifact_ref",
                        "artifact_key", "questions",
                        "path", escapingPath,
                        "transfer_mode", "by_ref"
                )),
                List.of()
        );

        String prompt = promptPackage.prompt();
        Assertions.assertFalse(prompt.contains("questions: ../secret.md"));
        Assertions.assertTrue(prompt.contains("questions: " + escapingPath));
    }

    @Test
    void buildFallsBackToRunScopePrefixWhenWorkspaceRootMissing() {
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        Mockito.when(settingsService.getPromptLanguage()).thenReturn("en");
        AgentPromptBuilder builder = new AgentPromptBuilder(
                new ClassPathResource("runtime/prompt-template.md"),
                new ClassPathResource("runtime/prompt-texts.en.yaml"),
                new ClassPathResource("runtime/prompt-texts.ru.yaml"),
                settingsService
        );

        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .featureRequest("Build plan")
                .build();
        FlowModel flowModel = FlowModel.builder()
                .startNodeId("ai-implementation-plan")
                .build();
        NodeModel node = NodeModel.builder()
                .id("ai-implementation-plan")
                .instruction("Create implementation plan")
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .nodeId("ai-implementation-plan")
                .attemptNo(1)
                .build();
        List<Map<String, Object>> context = List.of(Map.of(
                "type", "artifact_ref",
                "artifact_key", "questions",
                "path", "/tmp/workspace/any-run/.hgsdlc/nodes/human-answer-questions/attempt-1/questions.md",
                "transfer_mode", "by_ref"
        ));

        AgentPromptBuilder.AgentPromptPackage promptPackage = builder.build(
                run,
                flowModel,
                node,
                execution,
                context,
                List.of()
        );

        Assertions.assertTrue(promptPackage.prompt().contains(
                "questions: .hgsdlc/nodes/human-answer-questions/attempt-1/questions.md"));
        Assertions.assertFalse(promptPackage.prompt().contains("Build plan"));
        Assertions.assertFalse(promptPackage.prompt().contains("User Request:"));
    }

    @Test
    void buildDoesNotMentionSkillsWhenNoSkillsAreAttached() {
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        Mockito.when(settingsService.getPromptLanguage()).thenReturn("ru");
        AgentPromptBuilder builder = new AgentPromptBuilder(
                new ClassPathResource("runtime/prompt-template.md"),
                new ClassPathResource("runtime/prompt-texts.en.yaml"),
                new ClassPathResource("runtime/prompt-texts.ru.yaml"),
                settingsService
        );

        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .featureRequest("Сделай задачу")
                .build();
        FlowModel flowModel = FlowModel.builder()
                .startNodeId("ai-step")
                .build();
        NodeModel node = NodeModel.builder()
                .id("ai-step")
                .instruction("Выполни шаг")
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .nodeId("ai-step")
                .attemptNo(1)
                .build();

        AgentPromptBuilder.AgentPromptPackage promptPackage = builder.build(
                run,
                flowModel,
                node,
                execution,
                List.of(),
                List.of()
        );

        Assertions.assertFalse(promptPackage.prompt().contains("Используй подключенные skill."));
        Assertions.assertFalse(promptPackage.prompt().contains("Use connected skills."));
    }

    @Test
    void buildUsesNormalizedProjectScopePathsFromSnapshotWhenMultirepositoryDisabled() {
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        Mockito.when(settingsService.getPromptLanguage()).thenReturn("ru");
        AgentPromptBuilder builder = new AgentPromptBuilder(
                new ClassPathResource("runtime/prompt-template.md"),
                new ClassPathResource("runtime/prompt-texts.en.yaml"),
                new ClassPathResource("runtime/prompt-texts.ru.yaml"),
                settingsService
        );

        FlowModel flowModel = FlowModel.builder()
                .startNodeId("ai-propose")
                .multirepository(false)
                .build();
        NodeModel node = NodeModel.builder()
                .id("ai-propose")
                .instruction("Создай proposal.md")
                .producedArtifacts(List.of(PathRequirement.builder()
                        .scope("project")
                        .path("main/openspec/changes/*/proposal.md")
                        .required(true)
                        .build()))
                .expectedMutations(List.of(PathRequirement.builder()
                        .scope("project")
                        .path("main/openspec/changes/*/tasks.md")
                        .required(true)
                        .build()))
                .build();

        AgentPromptBuilder.AgentPromptPackage promptPackage = builder.build(
                RunEntity.builder().id(UUID.randomUUID()).featureRequest("Создать OpenSpec proposal").build(),
                flowModel,
                node,
                NodeExecutionEntity.builder().nodeId("ai-propose").attemptNo(1).build(),
                List.of(),
                List.of()
        );

        String prompt = promptPackage.prompt();
        Assertions.assertTrue(prompt.contains("- main/openspec/changes/*/proposal.md"));
        Assertions.assertTrue(prompt.contains("- main/openspec/changes/*/tasks.md"));
        Assertions.assertFalse(prompt.contains("- main/main/openspec/changes/*/proposal.md"));
    }

    @Test
    void buildKeepsProjectScopePathsAsWorkspaceRelativeWhenMultirepositoryEnabled() {
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        Mockito.when(settingsService.getPromptLanguage()).thenReturn("ru");
        AgentPromptBuilder builder = new AgentPromptBuilder(
                new ClassPathResource("runtime/prompt-template.md"),
                new ClassPathResource("runtime/prompt-texts.en.yaml"),
                new ClassPathResource("runtime/prompt-texts.ru.yaml"),
                settingsService
        );

        FlowModel flowModel = FlowModel.builder()
                .startNodeId("ai-propose")
                .multirepository(true)
                .build();
        NodeModel node = NodeModel.builder()
                .id("ai-propose")
                .instruction("Создай proposal.md")
                .producedArtifacts(List.of(PathRequirement.builder()
                        .scope("project")
                        .path("repos/specs/openspec/changes/*/proposal.md")
                        .required(true)
                        .build()))
                .build();

        AgentPromptBuilder.AgentPromptPackage promptPackage = builder.build(
                RunEntity.builder().id(UUID.randomUUID()).featureRequest("Создать OpenSpec proposal").build(),
                flowModel,
                node,
                NodeExecutionEntity.builder().nodeId("ai-propose").attemptNo(1).build(),
                List.of(),
                List.of()
        );

        String prompt = promptPackage.prompt();
        Assertions.assertTrue(prompt.contains("- repos/specs/openspec/changes/*/proposal.md"));
        Assertions.assertFalse(prompt.contains("- main/repos/specs/openspec/changes/*/proposal.md"));
    }

    @Test
    void buildMentionsSubagentsWhenAttachedWithoutSkills() {
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        Mockito.when(settingsService.getPromptLanguage()).thenReturn("ru");
        AgentPromptBuilder builder = new AgentPromptBuilder(
                new ClassPathResource("runtime/prompt-template.md"),
                new ClassPathResource("runtime/prompt-texts.en.yaml"),
                new ClassPathResource("runtime/prompt-texts.ru.yaml"),
                settingsService
        );

        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .featureRequest("Сделай задачу")
                .build();
        FlowModel flowModel = FlowModel.builder()
                .startNodeId("ai-step")
                .build();
        NodeModel node = NodeModel.builder()
                .id("ai-step")
                .instruction("Выполни шаг")
                .subagentRefs(List.of("aidlc-codex-code-reviewer"))
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .nodeId("ai-step")
                .attemptNo(1)
                .build();

        AgentPromptBuilder.AgentPromptPackage promptPackage = builder.build(
                run,
                flowModel,
                node,
                execution,
                List.of(),
                List.of()
        );

        Assertions.assertTrue(promptPackage.prompt().contains("Используй подключенные subagents:"));
        Assertions.assertTrue(promptPackage.prompt().contains("- aidlc-codex-code-reviewer"));
        Assertions.assertFalse(promptPackage.prompt().contains("Используй подключенные skill:"));
    }
}
