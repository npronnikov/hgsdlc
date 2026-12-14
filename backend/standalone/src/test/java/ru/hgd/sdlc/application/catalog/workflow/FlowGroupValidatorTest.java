package ru.hgd.sdlc.application.catalog.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.catalog.CatalogTextLength;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowGroupModel;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.HandlerConfig;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.shared.content.JsonSchemaValidator;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FlowGroupValidatorTest {
    private final ObjectMapper json = new ObjectMapper();
    private final FlowYamlParser parser = new FlowYamlParser(new JsonSchemaValidator(json));

    private FlowModel chain() {
        return FlowModel.builder().startNodeId("a").failureNodeId("done")
                .groups(List.of(new FlowGroupModel("prepare", "Подготовка"), new FlowGroupModel("implement", "Реализация")))
                .nodes(List.of(node("a", "prepare", "b"), node("b", "prepare", "c"),
                        node("c", "implement", "done"), node("done", "implement", null))).build();
    }

    private NodeModel node(String id, String group, String target) {
        return NodeModel.builder().id(id).title(id).groupId(group).type(target == null ? "terminal" : "command")
                .handlers(new java.util.LinkedHashMap<>(target == null ? Map.of() : Map.of("on_success", HandlerConfig.builder().transition(target).build()))).build();
    }

    @Test
    void acceptsStartTerminalSingleMemberAndEmptyGroups() {
        FlowModel flow = chain();
        assertEquals(List.of(), FlowGroupValidator.validate(flow));
        flow.getNodes().get(1).setGroupId(null);
        assertEquals(List.of(), FlowGroupValidator.validate(flow));
        flow.getNodes().getFirst().setGroupId(null);
        assertEquals(List.of(), FlowGroupValidator.validate(flow));
    }

    @Test
    void rejectsUnknownDuplicateAndBlankGroupMetadata() {
        FlowModel flow = chain();
        flow.setGroups(List.of(new FlowGroupModel("prepare", " "), new FlowGroupModel("prepare", "Again"), new FlowGroupModel(" ", "Blank")));
        String errors = FlowGroupValidator.validate(flow).toString();
        assertTrue(errors.contains("Duplicate group id: prepare"));
        assertTrue(errors.contains("title is required"));
        assertTrue(errors.contains("Group id is required"));
        assertTrue(errors.contains("Unknown group 'implement' for node: c"));
    }

    @Test
    void rejectsDisjointAndBranchingGroupsAndExternalEntryInMiddle() {
        FlowModel disjoint = chain();
        disjoint.getNodes().get(1).setGroupId("implement");
        disjoint.getNodes().get(2).setGroupId("prepare");
        assertFalse(FlowGroupValidator.validate(disjoint).isEmpty());
        FlowModel branch = chain();
        branch.getNodes().getFirst().setHandlers(Map.of(
                "on_success", HandlerConfig.builder().transition("b").build(),
                "on_proceed", HandlerConfig.builder().transition("c").maxLoopCount(3).build()));
        assertTrue(FlowGroupValidator.validate(branch).toString().contains("middle"));
        FlowModel entry = chain();
        entry.getNodes().get(2).setHandlerProperty("on_proceed", Map.of("transition", "b"));
        assertTrue(FlowGroupValidator.validate(entry).toString().contains("middle"));
    }

    @Test
    void rejectsPrimaryCycleButAllowsReworkFailureAndBoundedBackEdges() {
        FlowModel flow = chain();
        flow.getNodes().get(2).setHandlerProperty("on_rework", Map.of("transition", "a"));
        flow.getNodes().getFirst().setHandlerProperty("on_failure", Map.of("transition", "done"));
        assertEquals(List.of(), FlowGroupValidator.validate(flow));
        flow.getNodes().get(2).setHandlerProperty("on_proceed", Map.of("transition", "a"));
        assertFalse(FlowGroupValidator.validate(flow).isEmpty());
        flow.getNodes().get(2).setHandlerProperty("on_proceed", Map.of("transition", "a", "max_loop_count", 3));
        assertEquals(List.of(), FlowGroupValidator.validate(flow));
    }

    @Test
    void snapshotRetainsGroupsAndIsIndependentFromLaterDraftEdits() throws Exception {
        FlowModel flow = chain();
        String snapshot = json.writeValueAsString(flow);
        flow.setGroups(List.of(new FlowGroupModel("changed", "Changed")));
        flow.getNodes().getFirst().setGroupId("changed");
        FlowModel stored = json.readValue(snapshot, FlowModel.class);
        assertEquals("Подготовка", stored.getGroups().getFirst().title());
        assertEquals("prepare", stored.getNodes().getFirst().getGroupId());
        assertTrue(json.readTree(snapshot).path("nodes").get(0).has("group_id"));
        stored.setGroups(null);
        stored.getNodes().forEach(node -> node.setGroupId(null));
        var oldSnapshot = json.readTree(json.writeValueAsString(stored));
        assertFalse(oldSnapshot.has("groups"));
        assertFalse(oldSnapshot.path("nodes").get(0).has("group_id"));
    }

    @Test
    void parsesAndValidatesTwoGroupOpenSpecDraft() throws Exception {
        String yaml = Files.readString(Path.of("../docs/aidlc/flows/openspec-full-cycle/1.1/FLOW.yaml"));
        FlowModel flow = parser.parse(yaml);
        assertEquals(2, flow.getGroups().size());
        assertEquals(List.of(), new FlowValidator(CatalogTextLength.CODE_POINTS).validate(flow));
        assertThrows(ValidationException.class, () -> parser.parse(yaml.replace("group_id: specification", "group_id: [specification]")));
    }
}
