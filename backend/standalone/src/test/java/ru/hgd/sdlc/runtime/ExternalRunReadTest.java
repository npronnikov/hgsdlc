package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import ru.hgd.sdlc.application.execution.service.GateArtifactSelection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyCommandUseCase;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.port.in.RuntimeReadViews;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.adapters.rest.external.ExternalRunQueryService;
import ru.hgd.sdlc.adapters.rest.external.ExternalApiAccess;
import ru.hgd.sdlc.adapters.rest.external.ExternalActor;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateRunViews;
import ru.hgd.sdlc.application.execution.service.RunOwnerDataQueryService;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
class ExternalRunReadTest extends RuntimeIntegrationTestBase {
    @Autowired ApiKeyCommandUseCase keys;
    @Autowired RuntimeReadViews runtime;
    @Autowired AuditTxService audit;

    private UUID project;
    private UUID otherProject;
    private String userKey;
    private String systemKey;
    private static final Instant CREATED = Instant.parse("2026-01-01T10:00:00Z");
    private static final String PRIVATE = "fixture-hidden";

    @BeforeEach
    void configureKeys() throws Exception {
        loginFresh("admin", "admin");
        project = createProject("https://example.invalid/a.git").getId();
        otherProject = createProject("https://example.invalid/c.git").getId();
        var actor = new ApiKeyActor(ApiKeyActor.Type.USER, userRepository.findByUsername("admin").orElseThrow().getId());
        var expires = Instant.now().plusSeconds(600);
        var projects = Set.of(project.toString());
        userKey = keys.createApiKey("K", expires, projects, "issuer", actor).plaintext();
        systemKey = keys.createApiKey("S", expires, projects, "issuer", ApiKeyActor.system()).plaintext();
    }

    private UUID run(UUID projectId, String author, Instant when, RunStatus state) {
        return persistOwnedRunFixture(RunEntity.builder().id(UUID.randomUUID()).projectId(projectId)
                .targetBranch("main").flowCanonicalName("read-flow@test").flowSnapshotJson("{}")
                .checkpointMode("PER_ATTEMPT").status(state).currentNodeId("build")
                .featureRequest(PRIVATE).createdBy(author).createdAt(when).build()).getId();
    }

    private UUID attempt(UUID runId, int number, NodeExecutionStatus state) {
        return persistAttemptHistory(NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId)
                .nodeId("build").nodeKind("command").attemptNo(number).currentLine(number == 2)
                .status(state).startedAt(CREATED.plusSeconds(number)).finishedAt(number == 1 ? CREATED.plusSeconds(2) : null)
                .errorMessage(number == 1 ? PRIVATE : null).agentSessionId(PRIVATE).build()).getId();
    }

    private JsonNode read(String key, String route, int expected, String... params) throws Exception {
        var request = get("/api/external/v1/" + route).header("Authorization", "ApiKey " + key);
        for (int i = 0; i < params.length; i += 2) {
            request.param(params[i], params[i + 1]);
        }
        var result = mockMvc.perform(request).andExpect(status().is(expected)).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsByteArray()).path("data");
    }

    @Test
    void cardIncludesBothAttemptsAndOnlyPublicArtifactMetadata() throws Exception {
        var id = run(project, "admin", CREATED, RunStatus.RUNNING);
        var first = attempt(id, 1, NodeExecutionStatus.FAILED);
        var second = attempt(id, 2, NodeExecutionStatus.RUNNING);
        var artifact = audit.recordArtifactVersion(id, first, "build", "report", PRIVATE,
                ArtifactScope.RUN, ArtifactKind.PRODUCED, "checksum", 1);
        var card = read(userKey, "runs/" + id, 200);
        assertThat(card.path("resource_version").longValue()).isEqualTo(runtime.findRunView(id).resourceVersion());
        assertThat(card.path("current_gate").isNull()).isTrue();
        assertThat(card.path("attempts").size()).isEqualTo(2);
        for (var attempt : runtime.findNodeViews(id)) {
            var row = card.path("attempts").findParents("node_execution_id").stream()
                    .filter(item -> item.path("node_execution_id").asText().equals(attempt.id().toString()))
                    .findFirst().orElseThrow();
            assertThat(row.path("status").asText()).isEqualTo(attempt.status().name());
            assertThat(row.path("attempt_no").intValue()).isEqualTo(attempt.attemptNo());
            assertThat(row.path("current_line").booleanValue()).isEqualTo(attempt.id().equals(second));
        }
        assertThat(card.at("/artifacts/0/artifact_version_id").asText()).isEqualTo(artifact.getId().toString());
        assertThat(card.at("/artifacts/0/node_execution_id").asText()).isEqualTo(first.toString());
        assertThat(card.toString()).doesNotContain(PRIVATE, "workspace_root", "env", "login_session", "headers",
                "flow_snapshot", "feature_request", "agent_session_id", "error_message");
        read(userKey, "runs/" + id, 400, "attempts_cursor", "!");
        read(userKey, "runs/" + id, 400, "artifacts_cursor", "!");
    }

    @Test
    void systemProjectionIsClosedAndForeignRunHiddenForBothActors() throws Exception {
        var id = run(project, "admin", CREATED, RunStatus.COMPLETED);
        var foreign = run(otherProject, "admin", CREATED, RunStatus.COMPLETED);
        var result = read(systemKey, "runs/" + id, 200);
        assertThat(read(systemKey, "runs/" + id, 200)).isEqualTo(result);
        var replay = read(systemKey, "runs/" + id, 200, "expand", "attempts", "artifacts_cursor", "!");
        assertThat(replay).isEqualTo(result);
        assertThat(result.size()).isEqualTo(2);
        assertThat(result.path("run_id").asText()).isEqualTo(id.toString());
        assertThat(result.path("status").asText()).isEqualTo("COMPLETED");
        read(systemKey, "projects/" + project + "/runs", 403);
        read(userKey, "runs/" + foreign, 404);
        read(systemKey, "runs/" + foreign, 404);
    }

    @Test
    void cursorIsStableAcrossInsertAndAuthorFilterUsesCurrentLogin() throws Exception {
        var a = run(project, "admin", CREATED, RunStatus.COMPLETED);
        var b = run(project, "admin", CREATED, RunStatus.COMPLETED);
        var c = run(otherProject, "admin", CREATED, RunStatus.COMPLETED);
        String route = "projects/" + project + "/runs";
        read(userKey, "projects/" + otherProject + "/runs", 404);
        read(userKey, route, 400, "created_by", "issuer");
        var first = read(userKey, route, 200, "limit", "1", "created_by", "me");
        var cursor = first.path("next_cursor").textValue();
        assertThat(cursor).isNotBlank();
        var inserted = run(project, "admin", CREATED.plusSeconds(1), RunStatus.COMPLETED);
        var latest = run(project, "old-login", CREATED.plusSeconds(2), RunStatus.FAILED);
        var last = read(userKey, route, 200, "created_by", "me", "cursor", cursor, "limit", "1");
        assertThat(last.path("next_cursor").isNull()).isTrue();
        assertThat(java.util.List.of(first.at("/items/0/run_id").asText(), last.at("/items/0/run_id").asText()))
                .containsExactlyInAnyOrder(a.toString(), b.toString());
        read(userKey, route, 400, "cursor", cursor);
        var all = read(userKey, route, 200);
        assertThat(all.path("items").size()).isEqualTo(4);
        assertThat(all.toString()).doesNotContain(c.toString(), PRIVATE);
        assertThat(all.at("/items/0/run_id").asText()).isEqualTo(latest.toString());
        var current = read(userKey, route, 200, "created_by", "me");
        assertThat(current.path("items").size()).isEqualTo(3);
        assertThat(current.at("/items/0/run_id").asText()).isEqualTo(inserted.toString());
        var filtered = read(userKey, route, 200, "status", "failed", "search", "read-flow");
        assertThat(filtered.path("items").size()).isEqualTo(1);
        assertThat(filtered.at("/items/0/run_id").asText()).isEqualTo(latest.toString());
    }

    @Test
    void authorFilterFollowsRenameButKeepsHistoricalRunsVisible() throws Exception {
        var user = createTeamUser("before-" + UUID.randomUUID(), "fixture", TeamRole.DEV, Project.DEFAULT_TEAM_ID);
        var actor = new ApiKeyActor(ApiKeyActor.Type.USER, user.getId());
        var key = keys.createApiKey("renamed", Instant.now().plusSeconds(600), Set.of(project.toString()),
                "issuer", actor).plaintext();
        var route = "projects/" + project + "/runs";
        var old = run(project, user.getUsername(), CREATED, RunStatus.COMPLETED);
        assertThat(read(key, route, 200, "created_by", "me").at("/items/0/run_id").asText()).isEqualTo(old.toString());
        user.setUsername("after-" + UUID.randomUUID());
        userRepository.save(user);
        var recent = run(project, user.getUsername(), CREATED.plusSeconds(5), RunStatus.COMPLETED);
        var mine = read(key, route, 200, "created_by", "me");
        assertThat(mine.path("items").size()).isEqualTo(1);
        assertThat(mine.at("/items/0/run_id").asText()).isEqualTo(recent.toString());
        assertThat(read(key, route, 200).path("items").size()).isEqualTo(2);
        assertThat(runRepository.findById(old).orElseThrow().getCreatedBy()).startsWith("before-");
    }

    @Test
    void gateCardContainsOnlyArtifactsFromTheVisibleApprovalSnapshot() throws Exception {
        var runId = run(project, "admin", CREATED, RunStatus.WAITING_GATE);
        var execution = attempt(runId, 1, NodeExecutionStatus.WAITING_GATE);
        var gateId = UUID.randomUUID();
        var gate = mock(ru.hgd.sdlc.application.execution.result.RuntimeViews.GateView.class);
        when(gate.id()).thenReturn(gateId);
        when(gate.runId()).thenReturn(runId);
        when(gate.nodeExecutionId()).thenReturn(execution);
        when(gate.resourceVersion()).thenReturn(7L);
        when(gate.gateKind()).thenReturn(ru.hgd.sdlc.domain.execution.GateKind.HUMAN_APPROVAL);
        when(gate.status()).thenReturn(ru.hgd.sdlc.domain.execution.GateStatus.AWAITING_ASSIGNEE_DECISION);
        var reader = mock(RuntimeReadViews.class);
        var access = mock(ExternalApiAccess.class);
        var owner = mock(RunOwnerDataQueryService.class);
        var user = userRepository.findByUsername("admin").orElseThrow();
        var actor = mock(ExternalActor.class);
        when(actor.requireUser()).thenReturn(user);
        var visible = ru.hgd.sdlc.domain.execution.GateInstanceEntity.builder()
                .id(gateId).runId(runId).resourceVersion(7L).build();
        var view = runtime.findRunView(runId);
        when(access.requireRun(actor, runId)).thenReturn(view);
        when(reader.findRunView(runId)).thenReturn(view);
        when(reader.findCurrentGateView(runId)).thenReturn(java.util.Optional.of(gate));
        when(owner.requireGateView(gateId, user)).thenReturn(visible);
        var files = mock(GateArtifactSelection.class);
        var selected = UUID.randomUUID();
        when(files.visible(runId, gateId, 7L)).thenReturn(java.util.List.of(
                new GateArtifactSelection.VisibleArtifact(selected, execution, "draft.md", 17L)));
        var queries = new ExternalRunQueryService(access, mock(AuthorizationService.class), reader,
                owner, mock(ExternalGateRunViews.class), objectMapper, files);
        var result = objectMapper.valueToTree(queries.read(actor, runId, null, null));
        assertThat(result.at("/current_gate/approval/artifacts/0/artifact_version_id").textValue())
                .isEqualTo(selected.toString());
        assertThat(result.at("/current_gate/approval/artifacts/0/size_bytes").longValue()).isEqualTo(17);
        when(owner.requireGateView(gateId, user)).thenThrow(new ru.hgd.sdlc.domain.shared.ForbiddenException("hidden"));
        assertThat(objectMapper.valueToTree(queries.read(actor, runId, null, null)).at("/current_gate").isNull()).isTrue();
        verify(files, times(1)).visible(runId, gateId, 7L);
    }

    @Test
    void twoChangesDuringAssemblyProduceAnExplicitUnstableSnapshot() {
        var id = run(project, "admin", CREATED, RunStatus.COMPLETED);
        var access = mock(ExternalApiAccess.class);
        var reader = mock(RuntimeReadViews.class);
        var actor = mock(ExternalActor.class);
        var initial = runtime.findRunView(id);
        var newer = mock(RunView.class);
        when(newer.projectId()).thenReturn(project);
        when(newer.resourceVersion()).thenReturn(initial.resourceVersion() + 1);
        when(access.requireRun(actor, id)).thenReturn(initial);
        when(reader.findRunView(id)).thenReturn(newer);
        var queries = new ExternalRunQueryService(access, mock(AuthorizationService.class), reader,
                mock(RunOwnerDataQueryService.class), mock(ExternalGateRunViews.class), objectMapper, mock(GateArtifactSelection.class));
        var snapshot = (ExternalRunQueryService.Snapshot) queries.read(actor, id, null, null);
        assertThat(snapshot.snapshotChanged()).isTrue();
        verify(access, times(2)).requireRun(actor, id);
        verify(reader, times(2)).findRunView(id);
    }
}
