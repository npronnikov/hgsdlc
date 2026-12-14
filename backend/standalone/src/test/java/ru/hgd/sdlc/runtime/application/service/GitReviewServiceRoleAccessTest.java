package ru.hgd.sdlc.runtime.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.GitChangeEntry;
import ru.hgd.sdlc.application.execution.service.GitReviewService;
import ru.hgd.sdlc.application.execution.service.RunGitReviewCore;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.shared.content.JsonSchemaValidator;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class GitReviewServiceRoleAccessTest {
    private static final String HEAD_SHA = "1111111111111111111111111111111111111111";
    private static final String CONTRACT = "{\"human_approval_contract\":\"role_review_v1\"}";
    private final ObjectMapper mapper = new ObjectMapper();
    @TempDir Path tempDir;

    enum ReadOperation { CHANGES, DIFF }

    @ParameterizedTest
    @EnumSource(ReadOperation.class)
    void developerReadsAssignedApprovalFromParsedTypeSnapshot(ReadOperation operation) throws Exception {
        NodeModel node = parsedApproval();
        assertEquals("human_approval", node.getType());
        assertNull(node.getNodeKind());
        Fixture fixture = fixture(node, GateKind.HUMAN_APPROVAL);
        assertTrue(mapper.readTree(fixture.run().getFlowSnapshotJson()).path("nodes").get(0)
                .path("node_kind").isNull());

        assertReadable(fixture, operation, actor(TeamRole.DEV, true));
    }

    @ParameterizedTest
    @MethodSource("approvalReadCases")
    void anotherTeamRoleReadsApprovalUsingEffectiveNodeKind(ReadOperation operation, String type, String nodeKind)
            throws Exception {
        NodeModel node = parsedApproval();
        node.setType(type);
        node.setNodeKind(nodeKind);

        assertReadable(fixture(node, GateKind.HUMAN_APPROVAL), operation, actor(TeamRole.QA, true));
    }

    static Stream<Arguments> approvalReadCases() {
        return Stream.of(ReadOperation.values()).flatMap(operation -> Stream.of(
                Arguments.of(operation, "human_approval", null),
                Arguments.of(operation, null, "human_approval"),
                Arguments.of(operation, "human_input", "human_approval"),
                Arguments.of(operation, "human_approval", " \t "),
                Arguments.of(operation, " HUMAN_APPROVAL ", null),
                Arguments.of(operation, "human_input", " HUMAN_APPROVAL ")));
    }

    @ParameterizedTest
    @EnumSource(ReadOperation.class)
    void nonApprovalNodeKindKeepsAllowedRoleRestrictionDespiteApprovalType(ReadOperation operation) throws Exception {
        NodeModel node = NodeModel.builder().id("review").type("human_approval").nodeKind("human_input")
                .allowedRoles(List.of("PRODUCT_OWNER")).build();
        Fixture fixture = fixture(node, GateKind.HUMAN_INPUT);

        assertThrows(ForbiddenException.class, () -> assertReadable(fixture, operation, actor(TeamRole.DEV, true)));
    }

    @ParameterizedTest
    @EnumSource(ReadOperation.class)
    void disabledAccountCannotReadTypeOnlyApproval(ReadOperation operation) throws Exception {
        Fixture fixture = fixture(parsedApproval(), GateKind.HUMAN_APPROVAL);

        assertThrows(ForbiddenException.class,
                () -> assertReadable(fixture, operation, actor(TeamRole.TEAM_MEMBER, false)));
    }

    @ParameterizedTest
    @EnumSource(ReadOperation.class)
    void disabledAccountCannotReadExplicitApprovalKind(ReadOperation operation) throws Exception {
        NodeModel node = parsedApproval();
        node.setNodeKind("human_approval");
        Fixture fixture = fixture(node, GateKind.HUMAN_APPROVAL);

        assertThrows(ForbiddenException.class,
                () -> assertReadable(fixture, operation, actor(TeamRole.TEAM_MEMBER, false)));
    }

    @ParameterizedTest
    @EnumSource(ReadOperation.class)
    void humanInputKeepsExactAllowedRoles(ReadOperation operation) throws Exception {
        NodeModel node = NodeModel.builder().id("review").type("human_input")
                .allowedRoles(List.of("PRODUCT_OWNER")).build();
        Fixture fixture = fixture(node, GateKind.HUMAN_INPUT);

        assertThrows(ForbiddenException.class, () -> assertReadable(fixture, operation, actor(TeamRole.DEV, true)));
        assertReadable(fixture, operation, actor(TeamRole.PRODUCT_OWNER, true));
    }

    @ParameterizedTest
    @EnumSource(ReadOperation.class)
    void gateKindFallbackAllowsApprovalObserver(ReadOperation operation) throws Exception {
        NodeModel node = parsedApproval();
        node.setType(null);
        node.setNodeKind(" ");
        node.setGateKind("human_approval");
        assertReadable(fixture(node, GateKind.HUMAN_APPROVAL), operation, actor(TeamRole.QA, true));
    }

    @ParameterizedTest
    @EnumSource(ReadOperation.class)
    void disabledInputAccountCannotReadAllowedRole(ReadOperation operation) throws Exception {
        NodeModel node = NodeModel.builder().id("review").type("human_input")
                .allowedRoles(List.of("DEV")).build();
        assertThrows(ForbiddenException.class, () -> assertReadable(fixture(node, GateKind.HUMAN_INPUT),
                operation, actor(TeamRole.DEV, false)));
    }

    private NodeModel parsedApproval() {
        return new FlowYamlParser(new JsonSchemaValidator(mapper)).parse("""
                id: approval-read
                version: "1.0"
                canonical_name: approval-read@1.0
                title: Approval read
                start_node_id: review
                failure_node_id: done
                nodes:
                  - id: review
                    title: Review
                    type: human_approval
                    assignee: dev
                    execution_context: []
                    on_approve: {transition: done}
                    on_rework: {transition: done}
                  - id: done
                    title: Done
                    type: terminal
                    execution_context: []
                """).getNodes().getFirst();
    }

    private Fixture fixture(NodeModel node, GateKind kind) throws Exception {
        var runs = mock(ExecutionRunRepository.class);
        var gates = mock(ExecutionGateInstanceRepository.class);
        var core = mock(RunGitReviewCore.class);
        var workspaces = mock(RunRepositoryWorkspaceService.class);
        var branches = mock(RunBranchSyncService.class);
        RunEntity run = RunEntity.builder().id(UUID.randomUUID()).workspaceRoot(tempDir.toString())
                .flowSnapshotJson(mapper.writeValueAsString(Map.of("nodes", List.of(node))))
                .launchParamsJson(CONTRACT).build();
        GateInstanceEntity gate = GateInstanceEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeId(node.getId()).gateKind(kind).assigneeRole(node.getAssignee())
                .status(kind == GateKind.HUMAN_APPROVAL ? GateStatus.AWAITING_ASSIGNEE_DECISION : GateStatus.AWAITING_INPUT)
                .payloadJson(CONTRACT).openedAt(Instant.now()).build();
        var repository = new RunRepositoryWorkspace(run.getId(), "main", tempDir,
                "file:///unused", "main", "main", HEAD_SHA);
        when(runs.findById(run.getId())).thenReturn(Optional.of(run));
        when(gates.findById(gate.getId())).thenReturn(Optional.of(gate));
        when(workspaces.repositoriesForRun(run)).thenReturn(List.of(repository));
        when(branches.resolveHead(run, repository)).thenReturn(HEAD_SHA);
        when(core.listChanges(eq(run), eq(repository), any())).thenReturn(List.of(
                new GitChangeEntry("main", "README.md", "main/README.md", "modified", 1, 1, false, false)));
        when(core.buildFileDiff(eq(run), eq(repository), any(), eq("README.md"))).thenReturn(
                new RunGitReviewCore.FileDiff("main/README.md", "-baseline\n+reviewed change\n",
                        "baseline\n", "reviewed change\n"));
        var service = new GitReviewService(runs, gates, mapper, mock(RunWorkspacePaths.class), branches,
                mock(ExecutionArtifactVersionRepository.class), core, mock(WorkspacePort.class), workspaces, null,
                new ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService(mapper,
                        org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class)));
        return new Fixture(service, run, gate);
    }

    private void assertReadable(Fixture fixture, ReadOperation operation, User actor) {
        if (operation == ReadOperation.CHANGES) {
            var result = fixture.service().collectGateChanges(fixture.gate().getId(), actor);
            assertEquals(fixture.gate().getId(), result.gateId());
            assertEquals(fixture.run().getId(), result.runId());
            assertEquals(List.of("main/README.md"), result.gitChanges().stream().map(GitChangeEntry::workspacePath).toList());
            assertEquals(1, result.filesChanged());
        } else {
            var result = fixture.service().buildGateDiff(fixture.gate().getId(), "main/README.md", null, actor);
            assertEquals(fixture.gate().getId(), result.gateId());
            assertEquals(fixture.run().getId(), result.runId());
            assertEquals("baseline\n", result.originalContent());
            assertEquals("reviewed change\n", result.modifiedContent());
        }
    }

    private User actor(TeamRole role, boolean enabled) {
        return User.builder().id(UUID.randomUUID()).teamRole(role).enabled(enabled).build();
    }

    private record Fixture(GitReviewService service, RunEntity run, GateInstanceEntity gate) {}
}
