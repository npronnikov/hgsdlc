package ru.hgd.sdlc.runtime.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.catalog.workflow.FlowReferenceValidationService;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.McpFlowReferenceValidator;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.execution.CatalogContentResolver;
import ru.hgd.sdlc.application.execution.service.FlowEnvironmentService;
import ru.hgd.sdlc.application.execution.support.DebugFlowCompatibilityService;
import ru.hgd.sdlc.application.shared.content.JsonSchemaValidator;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DebugFlowCompatibilityServiceTest {
    private final ObjectMapper json = new ObjectMapper();
    private final FlowYamlParser parser = new FlowYamlParser(new JsonSchemaValidator(json));
    private final WorkflowRepository flows = mock(WorkflowRepository.class);
    private final CatalogContentResolver content = mock(CatalogContentResolver.class);
    private final FlowReferenceValidationService refs = mock(FlowReferenceValidationService.class);
    private DebugFlowCompatibilityService compatibility;
    private RunEntity run;
    private FlowVersion draft;

    @BeforeEach
    void setUp() throws Exception {
        compatibility = new DebugFlowCompatibilityService(flows, content, parser, refs,
                new FlowEnvironmentService(), json);
        var sourceModel = parser.parse(baseYaml());
        sourceModel.setCodingAgent("codex");
        run = RunEntity.builder()
                .flowCanonicalName("sample@1.0")
                .flowSnapshotJson(json.writeValueAsString(sourceModel))
                .debugFlowBaselineJson(json.writeValueAsString(parser.parseNormalizedTree(baseYaml())))
                .build();
        draft = FlowVersion.builder().canonicalName("sample@1.0").codingAgent("codex")
                .status(FlowStatus.DRAFT).publicationStatus(PublicationStatus.DRAFT)
                .resourceVersion(7).build();
        when(flows.findFirstByCanonicalName("sample@1.0")).thenReturn(Optional.of(draft));
        when(content.resolveFlowYaml(draft)).thenReturn(baseYaml());
    }

    @Test
    void permitsGroupEditsOnAllNodeTypesWithoutChangingRuntimeSnapshot() throws Exception {
        String grouped = baseYaml().replace("nodes:", "groups: [{id: stage, title: Stage}]\nnodes:")
                .replace("    title: Work", "    title: Work\n    group_id: stage")
                .replace("    title: Done", "    title: Done\n    group_id: stage");
        String snapshot = run.getFlowSnapshotJson();
        when(content.resolveFlowYaml(draft)).thenReturn(grouped);
        assertDoesNotThrow(() -> compatibility.check(run, 7));
        assertEquals(snapshot, run.getFlowSnapshotJson());
        run.setDebugFlowBaselineJson(json.writeValueAsString(parser.parseNormalizedTree(grouped)));
        when(content.resolveFlowYaml(draft)).thenReturn(baseYaml());
        assertDoesNotThrow(() -> compatibility.check(run, 7));
        when(content.resolveFlowYaml(draft)).thenReturn(grouped.replace("transition: done", "transition: work"));
        var error = assertThrows(ValidationException.class, () -> compatibility.check(run, 7));
        assertTrue(error.getErrors().contains("nodes[0].on_success.transition"));
    }

    @Test
    void permitsEnvDisplayEditsButKeepsOriginalSnapshotAndRequiredKeys() throws Exception {
        String named = baseYaml() + "\nenv_fields: [{key: TOKEN, title: Token, hint: Example}]\n";
        run.setDebugFlowBaselineJson(json.writeValueAsString(parser.parseNormalizedTree(named)));
        String snapshot = run.getFlowSnapshotJson();
        when(content.resolveFlowYaml(draft)).thenReturn(named.replace("title: Token, hint: Example", "title: Токен, hint: Подсказка"));
        assertDoesNotThrow(() -> compatibility.check(run, 7));
        assertEquals(snapshot, run.getFlowSnapshotJson());
        when(content.resolveFlowYaml(draft)).thenReturn(baseYaml());
        assertThrows(ValidationException.class, () -> compatibility.check(run, 7));
        when(content.resolveFlowYaml(draft)).thenReturn(named.replace("key: TOKEN", "key: OTHER"));
        assertThrows(ValidationException.class, () -> compatibility.check(run, 7));
    }

    @Test
    void permitsAiInstructionAndReferenceEdits() {
        String edited = baseYaml().replace("instruction: 'Use <#if env.TOKEN??>${env.TOKEN}</#if>'",
                "instruction: 'Review with <#if env.TOKEN??>${env.TOKEN}</#if>'")
                .replace("skill_refs: [skill-a@1]", "skill_refs: [skill-b@2, skill-c@3]")
                .replace("subagent_refs: [agent-a@1]", "subagent_refs: []");
        when(content.resolveFlowYaml(draft)).thenReturn(edited);

        var result = compatibility.check(run, 7);

        assertEquals("Review with <#if env.TOKEN??>${env.TOKEN}</#if>",
                result.aiEdits().get("work").instruction());
        assertEquals(List.of("skill-b@2", "skill-c@3"), result.aiEdits().get("work").skillRefs());
        assertEquals(List.of(), result.aiEdits().get("work").subagentRefs());
        verify(refs).validateAgentReferences(any(), eq("codex"));
    }

    @Test
    void ignoresWhitespaceCommentsAndKeyOrder() {
        when(content.resolveFlowYaml(draft)).thenReturn("""
                # Same flow, rearranged
                nodes:
                  - type: ai
                    title: Work
                    id: work
                    routing_type: static
                    execution_context: []
                    subagent_refs: [agent-a@1]
                    skill_refs: [skill-a@1]
                    instruction: 'Use <#if env.TOKEN??>${env.TOKEN}</#if>'
                    model: model-a
                    on_success: {transition: done}
                  - type: terminal
                    id: done
                    title: Done
                    execution_context: []
                    instruction: echo ok
                    expected_mutations: []
                    produced_artifacts: []
                failure_node_id: done
                start_node_id: work
                title: Sample
                canonical_name: sample@1.0
                version: '1.0'
                id: sample
                """);
        assertDoesNotThrow(() -> compatibility.check(run, 7));
    }

    @Test
    void rejectsEveryStructuralChangeWithFieldPath() {
        assertChanged("model: model-a", "model: model-b", "nodes[0].model");
        assertChanged("transition: done", "transition: work", "nodes[0].on_success.transition");
        assertChanged("id: work", "id: other", "nodes[0].id");
        assertChanged("title: Sample", "title: Other", "title");
        assertChanged("model: model-a", "mcp_refs: [server-a]", "nodes[0].mcp_refs");
        assertChanged("  - id: done", "  - id: extra\n    title: Extra\n    type: terminal\n    execution_context: []\n    produced_artifacts: []\n    expected_mutations: []\n  - id: done", "nodes[2]");
    }

    @Test
    void rejectsCommandInstructionAndExternalGateAdapterChanges() throws Exception {
        String extended = baseYaml().replace("  - id: done", "  - id: command\n"
                + "    title: Command\n    type: command\n    execution_context: []\n"
                + "    instruction: echo ok\n    on_success: {transition: done}\n"
                + "  - id: gate\n    title: Gate\n    type: external_gate\n"
                + "    adapter: {type: adapter-a}\n    on_success: {transition: done}\n"
                + "    on_rework: {transition: work, max_loop_count: 2, keep_changes: true, session_policy: new_session}\n"
                + "    on_timeout: {transition: done}\n  - id: done");
        var original = parser.parse(extended);
        original.setCodingAgent("codex");
        run.setFlowSnapshotJson(json.writeValueAsString(original));
        run.setDebugFlowBaselineJson(json.writeValueAsString(parser.parseNormalizedTree(extended)));
        when(content.resolveFlowYaml(draft)).thenReturn(extended.replace("instruction: echo ok", "instruction: echo changed"));
        ValidationException command = assertThrows(ValidationException.class, () -> compatibility.check(run, 7));
        assertTrue(command.getErrors().contains("nodes[1].instruction"));
        when(content.resolveFlowYaml(draft)).thenReturn(extended.replace("adapter-a", "adapter-b"));
        ValidationException gate = assertThrows(ValidationException.class, () -> compatibility.check(run, 7));
        assertTrue(gate.getErrors().contains("nodes[2].adapter.type"));
    }

    @Test
    void instructionReferencesDoNotChangeDeclaredInputs() {
        when(content.resolveFlowYaml(draft)).thenReturn(baseYaml().replace("env.TOKEN", "env.OTHER"));
        assertDoesNotThrow(() -> compatibility.check(run, 7));
        when(content.resolveFlowYaml(draft)).thenReturn(baseYaml() + "\nenv_fields: [{key: OTHER, title: Other}]\n");
        ValidationException error = assertThrows(ValidationException.class, () -> compatibility.check(run, 7));
        assertEquals("FLOW_CHANGED_NEW_RUN_REQUIRED", error.getMessage());
        assertTrue(error.getErrors().contains("env_fields"));
    }

    @Test
    void rejectsChangedCodingAgentAndStaleDraftVersion() {
        draft.setCodingAgent("claude_code");
        assertEquals("FLOW_CHANGED_NEW_RUN_REQUIRED",
                assertThrows(ValidationException.class, () -> compatibility.check(run, 7)).getMessage());
        draft.setCodingAgent("codex");
        assertEquals("FLOW_DRAFT_VERSION_CHANGED",
                assertThrows(ValidationException.class, () -> compatibility.check(run, 6)).getMessage());
    }

    @Test
    void rejectsPublishedOrPublicationLockedFlowVersion() {
        draft.setStatus(FlowStatus.PUBLISHED);
        assertEquals("FLOW_DRAFT_NOT_EDITABLE",
                assertThrows(ValidationException.class, () -> compatibility.check(run, 7)).getMessage());

        draft.setStatus(FlowStatus.DRAFT);
        for (PublicationStatus locked : List.of(PublicationStatus.PENDING_APPROVAL,
                PublicationStatus.APPROVED, PublicationStatus.PUBLISHING, PublicationStatus.PUBLISHED)) {
            draft.setPublicationStatus(locked);
            assertEquals("FLOW_DRAFT_NOT_EDITABLE",
                    assertThrows(ValidationException.class, () -> compatibility.check(run, 7)).getMessage(),
                    locked.name());
        }
    }

    @Test
    void unchangedMcpRefsDoNotRequireCatalogResolution() throws Exception {
        String source = baseYaml().replace("skill_refs: [skill-a@1]", "skill_refs: []")
                .replace("subagent_refs: [agent-a@1]", "subagent_refs: []")
                .replace("model: model-a", "model: model-a\n    mcp_refs: [server-a]");
        var sourceModel = parser.parse(source);
        sourceModel.setCodingAgent("codex");
        run.setFlowSnapshotJson(json.writeValueAsString(sourceModel));
        run.setDebugFlowBaselineJson(json.writeValueAsString(parser.parseNormalizedTree(source)));
        when(content.resolveFlowYaml(draft)).thenReturn(source);
        McpFlowReferenceValidator mcp = mock(McpFlowReferenceValidator.class);
        var realRefs = new FlowReferenceValidationService(
                mock(SkillRepository.class), mock(SubagentRepository.class), mcp);
        var service = new DebugFlowCompatibilityService(flows, content, parser, realRefs,
                new FlowEnvironmentService(), json);

        assertDoesNotThrow(() -> service.check(run, 7));
        verifyNoInteractions(mcp);
    }

    private void assertChanged(String before, String after, String path) {
        when(content.resolveFlowYaml(draft)).thenReturn(baseYaml().replace(before, after));
        ValidationException error = assertThrows(ValidationException.class, () -> compatibility.check(run, 7));
        assertEquals("FLOW_CHANGED_NEW_RUN_REQUIRED", error.getMessage());
        assertTrue(error.getErrors().contains(path), error.getErrors().toString());
    }

    private String baseYaml() {
        return """
                id: sample
                version: '1.0'
                canonical_name: sample@1.0
                title: Sample
                start_node_id: work
                failure_node_id: done
                nodes:
                  - id: work
                    title: Work
                    type: ai
                    execution_context: []
                    routing_type: static
                    instruction: 'Use <#if env.TOKEN??>${env.TOKEN}</#if>'
                    model: model-a
                    skill_refs: [skill-a@1]
                    subagent_refs: [agent-a@1]
                    on_success: {transition: done}
                  - id: done
                    title: Done
                    type: terminal
                    execution_context: []
                    instruction: echo ok
                    produced_artifacts: []
                    expected_mutations: []
                """;
    }
}
