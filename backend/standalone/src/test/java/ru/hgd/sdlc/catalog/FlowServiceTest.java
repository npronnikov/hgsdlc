package ru.hgd.sdlc.catalog;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentStatus;
import ru.hgd.sdlc.application.catalog.workflow.FlowService;
import ru.hgd.sdlc.application.catalog.workflow.McpFlowReferenceValidator;
import ru.hgd.sdlc.application.catalog.workflow.FlowValidator;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.command.SaveFlowCommand;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.catalog.workflow.FlowReadService;
import ru.hgd.sdlc.application.catalog.workflow.FlowReferenceValidationService;
import ru.hgd.sdlc.application.catalog.workflow.FlowValidationService;
import ru.hgd.sdlc.application.publication.PublicationRequestService;
import ru.hgd.sdlc.application.publication.DirectFlowPublicationService;
import ru.hgd.sdlc.domain.publication.PublicationEntityType;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.settings.mcp.McpServerSettingsRepository;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.settings.mcp.McpServerSettingEntity;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.Optional;
import java.util.UUID;

class FlowServiceTest {

    private WorkflowRepository repository;
    private FlowYamlParser mockFlowYamlParser;
    private FlowValidator mockFlowValidator;
    private DirectFlowPublicationService mockDirectPublisher;
    private PublicationRequestService mockPublicationRequests;
    private ClockPort mockClock;
    private SkillRepository mockSkillRepository;
    private SubagentRepository mockSubagentRepository;
    private McpServerSettingsRepository mockMcpServerSettingsRepository;
    private FlowService service;

    @BeforeEach
    void setUp() {
        repository = Mockito.mock(WorkflowRepository.class);
        mockFlowYamlParser = Mockito.mock(FlowYamlParser.class);
        mockFlowValidator = Mockito.mock(FlowValidator.class);
        mockDirectPublisher = Mockito.mock(DirectFlowPublicationService.class);
        mockPublicationRequests = Mockito.mock(PublicationRequestService.class);
        mockClock = Mockito.mock(ClockPort.class);
        mockSkillRepository = Mockito.mock(SkillRepository.class);
        mockSubagentRepository = Mockito.mock(SubagentRepository.class);
        mockMcpServerSettingsRepository = Mockito.mock(McpServerSettingsRepository.class);
        service = new FlowService(
                repository,
                new FlowReadService(repository),
                new FlowReferenceValidationService(mockSkillRepository, mockSubagentRepository,
                        new McpFlowReferenceValidator(mockMcpServerSettingsRepository)),
                mockFlowYamlParser,
                mockFlowValidator,
                new FlowValidationService(mockFlowYamlParser, mockFlowValidator),
                mockPublicationRequests,
                mockDirectPublisher,
                mockClock,
                Mockito.mock(ru.hgd.sdlc.application.settings.port.out.CatalogOperationLeaseStore.class)
        );
    }

    @Test
    void readOnlyValidationDoesNotTouchRepositoriesPublicationOrClock() {
        FlowModel model = FlowModel.builder().nodes(List.of()).build();
        Mockito.when(mockFlowYamlParser.parse("draft")).thenReturn(model);
        Mockito.when(mockFlowValidator.validate(model)).thenReturn(List.of());
        Assertions.assertTrue(service.validate("draft").valid());
        Mockito.verifyNoInteractions(repository, mockDirectPublisher, mockPublicationRequests, mockClock,
                mockSkillRepository, mockSubagentRepository, mockMcpServerSettingsRepository);
        Mockito.when(mockFlowValidator.validate(model)).thenReturn(List.of("invalid assignment"));
        Assertions.assertEquals(List.of("invalid assignment"), service.validate("draft").errors());
        Mockito.verifyNoInteractions(repository, mockDirectPublisher, mockPublicationRequests, mockClock,
                mockSkillRepository, mockSubagentRepository, mockMcpServerSettingsRepository);
    }

    @Test
    void saveRejectsBlankFlowYaml() {
        SaveFlowCommand command = new SaveFlowCommand(
                "my-flow", "my-flow", "claude", null, "BACK",
                null, null, null, "organization", null,
                null, null, null, null, "",
                false, false, null, 0L, null
        );

        Assertions.assertThrows(ValidationException.class, () -> service.save(command));
    }

    @Test
    void saveCarriesAllValidationErrorsInException() {
        setupValidFlowMocks("my-flow");
        Mockito.when(mockFlowValidator.validate(Mockito.any()))
                .thenReturn(List.of("Duplicate node id: a", "Unreachable node: b"));

        SaveFlowCommand command = new SaveFlowCommand(
                "my-flow", "my-flow", "claude", null, "BACK",
                null, null, null, "organization", null,
                null, null, null, null, "some-yaml",
                false, false, null, 0L, null
        );

        ValidationException thrown = Assertions.assertThrows(ValidationException.class, () -> service.save(command));
        Assertions.assertEquals("Duplicate node id: a", thrown.getMessage());
        Assertions.assertEquals(List.of("Duplicate node id: a", "Unreachable node: b"), thrown.getErrors());
    }

    @Test
    void listLatestPrefersPublishedOverDraft() {
        UUID publishedId = UUID.randomUUID();
        UUID draftId = UUID.randomUUID();
        Instant now = Instant.now();

        FlowVersion published = FlowVersion.builder()
                .id(publishedId)
                .flowId("my-flow")
                .version("1.0")
                .status(FlowStatus.PUBLISHED)
                .savedAt(now)
                .savedBy("admin")
                .build();
        FlowVersion draft = FlowVersion.builder()
                .id(draftId)
                .flowId("my-flow")
                .version("1.1")
                .status(FlowStatus.DRAFT)
                .savedAt(now.minusSeconds(10))
                .savedBy("admin")
                .build();

        Mockito.when(repository.findAllByOrderBySavedAtDesc()).thenReturn(List.of(published, draft));

        List<FlowVersion> result = service.listLatest();

        Assertions.assertEquals(1, result.size());
        Assertions.assertEquals(publishedId, result.get(0).getId());
        Assertions.assertEquals(FlowStatus.PUBLISHED, result.get(0).getStatus());
    }

    // ── Task 1: prefix validation removed ────────────────────────────────────

    @Test
    void teamScopeAcceptsFlowIdWithoutTeamPrefix() {
        String flowId = "my-flow";
        setupValidFlowMocks(flowId);

        User user = buildUser(Role.FLOW_CONFIGURATOR);
        SaveFlowCommand command = new SaveFlowCommand(
                flowId, flowId, "claude", null, "BACK",
                null, null, null, "team", null,
                null, null, null, null, "some-yaml",
                false, false, null, 0L, user
        );

        Assertions.assertDoesNotThrow(() -> service.save(command));
    }

    @Test
    void orgScopeAcceptsFlowIdWithTeamPrefix() {
        String flowId = "team-my-flow";
        setupValidFlowMocks(flowId);

        User user = buildUser(Role.FLOW_CONFIGURATOR);
        SaveFlowCommand command = new SaveFlowCommand(
                flowId, flowId, "claude", null, "BACK",
                null, null, null, "organization", null,
                null, null, null, null, "some-yaml",
                false, false, null, 0L, user
        );

        Assertions.assertDoesNotThrow(() -> service.save(command));
    }

    // ── Task 3b: directPublish routing ───────────────────────────────────────

    @Test
    void publishWithTeamScopeAndFlowConfiguratorCallsDirectPublish() {
        String flowId = "my-flow";
        setupValidFlowMocks(flowId);

        FlowVersion published = FlowVersion.builder()
                .id(UUID.randomUUID()).flowId(flowId).version("0.1")
                .status(FlowStatus.PUBLISHED).savedAt(Instant.now()).savedBy("fc-user")
                .build();
        Mockito.when(mockDirectPublisher.publishToDatabase(Mockito.any(), Mockito.any()))
                .thenReturn(published);

        User user = buildUser(Role.FLOW_CONFIGURATOR);
        SaveFlowCommand command = new SaveFlowCommand(
                flowId, flowId, "claude", null, "BACK",
                null, null, null, "team", null,
                null, null, null, null, "some-yaml",
                true, false, null, 0L, user
        );

        service.save(command);

        Mockito.verify(mockDirectPublisher).publishToDatabase(Mockito.any(), Mockito.eq("fc-user"));
        Mockito.verifyNoInteractions(mockPublicationRequests);
    }

    @Test
    void publishWithOrgScopeCallsUpsertRequest() {
        String flowId = "org-flow";
        setupValidFlowMocks(flowId);
        Mockito.when(repository.save(Mockito.any())).thenAnswer(invocation -> invocation.getArgument(0));

        User user = buildUser(Role.FLOW_CONFIGURATOR);
        SaveFlowCommand command = new SaveFlowCommand(
                flowId, flowId, "claude", null, "BACK",
                null, null, null, "organization", null,
                null, null, null, null, "some-yaml",
                true, false, null, 0L, user
        );

        service.save(command);

        Mockito.verify(mockPublicationRequests).submit(PublicationEntityType.FLOW, "org-flow", "0.1", "org-flow@0.1", "fc-user");
        Mockito.verify(mockDirectPublisher, Mockito.never()).publishToDatabase(Mockito.any(), Mockito.any());
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    // ── Проводка validateForPublish и проверка ссылок на публикации ──────────

    @Test
    void publishRunsValidateForPublishAndDraftSaveDoesNot() {
        setupValidFlowMocks("my-flow");
        Mockito.when(mockFlowValidator.validateForPublish(Mockito.any())).thenReturn(List.of());

        service.save(saveCommand("my-flow", "some-yaml", false));
        // Черновик сохраняется без publish-проверок: иначе уже существующий флоу с битым
        // on_rework нельзя было бы даже сохранить, включая правку, которая его чинит.
        Mockito.verify(mockFlowValidator, Mockito.never()).validateForPublish(Mockito.any());

        service.save(saveCommand("my-flow", "some-yaml", true));
        Mockito.verify(mockFlowValidator).validateForPublish(Mockito.any());
    }

    @Test
    void publishFailsWhenValidateForPublishReportsErrors() {
        setupValidFlowMocks("my-flow");
        Mockito.when(mockFlowValidator.validateForPublish(Mockito.any()))
                .thenReturn(List.of("human_approval gate on_rework must target an ai or command node"));

        ValidationException thrown = Assertions.assertThrows(
                ValidationException.class,
                () -> service.save(saveCommand("my-flow", "some-yaml", true)));
        Assertions.assertTrue(thrown.getMessage().contains("on_rework must target an ai or command node"));
    }

    @Test
    void publishRejectsUnpublishedSubagentRef() {
        setupValidFlowMocksWithNode("my-flow", NodeModel.builder()
                .id("ai")
                .type("ai")
                .subagentRefs(List.of("reviewer@1.0"))
                .build());
        Mockito.when(mockFlowValidator.validateForPublish(Mockito.any())).thenReturn(List.of());
        Mockito.when(mockSubagentRepository.findFirstByCanonicalNameAndStatus(
                        "reviewer@1.0", SubagentStatus.PUBLISHED))
                .thenReturn(Optional.empty());

        // Без этой проверки черновик субагента уезжал в опубликованный флоу, а после его
        // удаления все прогоны падали SUBAGENT_NOT_FOUND уже в рантайме.
        ValidationException thrown = Assertions.assertThrows(
                ValidationException.class,
                () -> service.save(saveCommand("my-flow", "some-yaml", true)));
        Assertions.assertTrue(
                thrown.getMessage().contains("Referenced subagents not published: reviewer@1.0"),
                "unexpected message: " + thrown.getMessage());
    }

    @Test
    void publishAllowsMcpRefResolvedAtProjectLaunch() {
        setupValidFlowMocksWithNode("my-flow", NodeModel.builder()
                .id("ai")
                .type("ai")
                .mcpRefs(List.of("github"))
                .build());
        Mockito.when(mockFlowValidator.validateForPublish(Mockito.any())).thenReturn(List.of());

        Assertions.assertDoesNotThrow(() -> service.save(saveCommand("my-flow", "some-yaml", true)));
    }

    @Test
    void publishDoesNotUseGlobalMcpEnabledState() {
        setupValidFlowMocksWithNode("my-flow", NodeModel.builder()
                .id("ai")
                .type("ai")
                .mcpRefs(List.of("github"))
                .build());
        Mockito.when(mockFlowValidator.validateForPublish(Mockito.any())).thenReturn(List.of());
        Mockito.when(mockMcpServerSettingsRepository.findByCanonicalName("github"))
                .thenReturn(Optional.of(McpServerSettingEntity.builder()
                        .id(UUID.randomUUID())
                        .canonicalName("github")
                        .enabled(false)
                        .build()));

        Assertions.assertDoesNotThrow(() -> service.save(saveCommand("my-flow", "some-yaml", true)));
    }

    private static SaveFlowCommand saveCommand(String flowId, String yaml, boolean publish) {
        return new SaveFlowCommand(
                flowId, flowId, "claude", null, "BACK",
                null, null, null, "organization", null,
                null, null, null, null, yaml,
                publish, false, null, 0L,
                User.builder().id(UUID.randomUUID()).username("fc-user")
                        .roles(Set.of(Role.FLOW_CONFIGURATOR)).build()
        );
    }

    private void setupValidFlowMocksWithNode(String flowId, NodeModel node) {
        setupValidFlowMocks(flowId);
        FlowModel model = FlowModel.builder()
                .id(flowId)
                .title("My Flow")
                .startNodeId("start")
                .failureNodeId("fail")
                .nodes(List.of(node))
                .build();
        Mockito.when(mockFlowYamlParser.parse(Mockito.any())).thenReturn(model);
    }

    private void setupValidFlowMocks(String flowId) {
        FlowModel model = FlowModel.builder()
                .id(flowId)
                .title("My Flow")
                .startNodeId("start")
                .failureNodeId("fail")
                .nodes(List.of())
                .build();
        Mockito.when(mockFlowYamlParser.parse(Mockito.any())).thenReturn(model);
        Mockito.when(mockFlowValidator.validate(Mockito.any())).thenReturn(List.of());
        Mockito.when(repository.findByFlowIdOrderBySavedAtDesc(flowId)).thenReturn(List.of());
        Mockito.when(mockClock.now()).thenReturn(Instant.now());
        FlowVersion saved = FlowVersion.builder()
                .id(UUID.randomUUID()).flowId(flowId).version("0.1")
                .status(FlowStatus.DRAFT).savedAt(Instant.now()).savedBy("fc-user")
                .build();
        Mockito.when(repository.save(Mockito.any())).thenReturn(saved);
    }

    private User buildUser(Role role) {
        return User.builder()
                .id(UUID.randomUUID())
                .username("fc-user")
                .roles(Set.of(role))
                .build();
    }
}
