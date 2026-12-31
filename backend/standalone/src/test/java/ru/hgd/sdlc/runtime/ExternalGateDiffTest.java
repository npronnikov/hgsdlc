package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.springframework.boot.test.mock.mockito.SpyBean;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import ru.hgd.sdlc.application.execution.service.RunOwnerDataQueryService;
import ru.hgd.sdlc.application.execution.result.GateChangesResult;
import ru.hgd.sdlc.application.execution.result.GateDiffResult;
import ru.hgd.sdlc.application.execution.result.GitChangeEntry;
import ru.hgd.sdlc.application.execution.result.RepositoryChangesResult;
import ru.hgd.sdlc.application.execution.result.RunScopeChangeEntry;
import ru.hgd.sdlc.application.execution.result.RunArtifactContext;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;

import java.util.Set;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyCommandUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
class ExternalGateDiffTest extends RuntimeIntegrationTestBase {
    private static final String HEAD = "a".repeat(40);
    private static final String SECOND = "b".repeat(40);
    private static final String FILE = "dir/a #Ф.txt";
    @SpyBean RunOwnerDataQueryService owner;
    @Autowired RunRepositoryRepository repositories;

    private static final String INPUT = """
            {"nodes":[{"id":"input","type":"human_input","allowed_roles":["DEV"],
              "on_submit":{"transition":"done"},"on_rework":{"transition":"done"}},
              {"id":"done","type":"terminal"}]}
            """;
    @Autowired ApiKeyCommandUseCase keys;
    @Autowired ExecutionNodeExecutionRepository executions;
    private UUID project;
    private UUID other;
    private String reader;
    private String observer;
    private String system;

    @BeforeEach
    void configureKeys() throws Exception {
        resetRuntimeData();
        configureRuntime(tempDir, null);
        var team = createTeam("external-inbox-" + UUID.randomUUID()).getId();
        project = createProject("https://example.invalid/a.git", team).getId();
        other = createProject("https://example.invalid/b.git", team).getId();
        reader = key(createTeamUser("dev-" + UUID.randomUUID(), "test", TeamRole.DEV, team), project);
        observer = key(createTeamUser("qa-" + UUID.randomUUID(), "test", TeamRole.QA, team), project);
        system = keys.createApiKey("S", Instant.now().plusSeconds(600), Set.of(project.toString()), "issuer",
                ApiKeyActor.system()).plaintext();
    }

    private String key(User actor, UUID projectId) {
        return keys.createApiKey("K", Instant.now().plusSeconds(600), Set.of(projectId.toString()), "issuer",
                new ApiKeyActor(ApiKeyActor.Type.USER, actor.getId())).plaintext();
    }

    private GateInstanceEntity fixture() {
        var node = "input";
        var kind = GateKind.HUMAN_INPUT;
        var run = persistOwnedRunFixture(RunEntity.builder().id(UUID.randomUUID()).projectId(project)
                .targetBranch("main").flowCanonicalName("gate@1.0").flowSnapshotJson(INPUT)
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS).checkpointMode("PER_ATTEMPT").launchParamsJson("{}")
                .status(RunStatus.WAITING_GATE).currentNodeId(node).featureRequest("read")
                .workspaceRoot(tempDir.toString()).createdBy("test").createdAt(Instant.now()).build());
        var execution = executions.save(NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeId(node).nodeKind("human_input").attemptNo(1)
                .status(NodeExecutionStatus.WAITING_GATE)
                .currentLine(true).startedAt(Instant.now()).build());
        return gateInstanceRepository.save(GateInstanceEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeExecutionId(execution.getId()).nodeId(node).gateKind(kind)
                .assigneeRole("DEV")
                .status(GateStatus.AWAITING_INPUT)
                .payloadJson("{}").openedAt(Instant.now()).build());
    }

    private JsonNode read(String key, String path, int expected) throws Exception {
        var response = mockMvc.perform(get("/api/external/v1/gates/" + path)
                .header("Authorization", "ApiKey " + key)).andExpect(status().is(expected)).andReturn().getResponse();
        return objectMapper.readTree(response.getContentAsByteArray()).path("data");
    }

    private GateChangesResult changes(GateInstanceEntity gate) {
        var changes = List.of(
                new GitChangeEntry("main", FILE, "main/" + FILE, "modified", 1, 1, false, false),
                new GitChangeEntry("web", FILE, "web/" + FILE, "modified", 2, 1, false, false),
                new GitChangeEntry("web", "img", "web/img", "modified", 0, 0, true, false),
                new GitChangeEntry("web", "old", "web/old", "deleted", 0, 1, false, false));
        return new GateChangesResult(gate.getId(), gate.getRunId(), "human_input", "awaiting_input", "Input",
                changes, List.of(RepositoryChangesResult.from("main", changes.subList(0, 1)).withComparison(HEAD, HEAD, true),
                        RepositoryChangesResult.from("web", changes.subList(1, 4)).withComparison(SECOND, SECOND, true)),
                List.of(new RunScopeChangeEntry("report.md", "modified", 5L, null)),
                5, 3, 3, null, null, null);
    }

    private GateDiffResult web(GateInstanceEntity gate, String patch) {
        return new GateDiffResult(gate.getId(), gate.getRunId(), FILE, patch, "old", "new", false,
                false, false, "web", FILE, SECOND, SECOND, true);
    }

    private JsonNode diff(GateInstanceEntity gate, String path, String sha, int expected) throws Exception {
        var response = mockMvc.perform(get("/api/external/v1/gates/{id}/diff", gate.getId())
                .param("path", path).param("review_head_sha", sha)
                .param("expected_gate_version", Long.toString(gate.getResourceVersion()))
                .header("Authorization", "ApiKey " + reader)).andExpect(status().is(expected)).andReturn().getResponse();
        var body = objectMapper.readTree(response.getContentAsByteArray());
        if (expected == 409) assertThat(body.at("/error/code").asText()).isEqualTo("REVIEW_HEAD_CHANGED");
        return body.path("data");
    }

    @Test
    void twoWorkingCopiesExposeIndependentHeadsAndRejectNewCommit() throws Exception {
        var gate = fixture();
        var run = runRepository.findById(gate.getRunId()).orElseThrow();
        String selectedHead = null;
        int order = 0;
        for (String alias : List.of("main", "web")) {
            Path root = Files.createDirectories(Path.of(run.getWorkspaceRoot()).resolve(alias));
            runFixtureCommand(root, "git", "init", "-b", "main");
            runFixtureCommand(root, "git", "config", "user.name", "Gate test");
            runFixtureCommand(root, "git", "config", "user.email", "test@example.invalid");
            Files.writeString(root.resolve("same.txt"), "old " + alias + "\n");
            runFixtureCommand(root, "git", "add", "same.txt");
            runFixtureCommand(root, "git", "commit", "-m", "baseline");
            selectedHead = runFixtureCommand(root, "git", "rev-parse", "HEAD").trim();
            Files.writeString(root.resolve("same.txt"), "updated " + alias + "\n");
            repositories.saveAll(List.of(RunRepositoryEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                    .alias(alias).selectionOrder(order++).repoUrl("file:///unused").targetBranch("main").workBranch("main")
                    .baseHeadSha(selectedHead).createdAt(Instant.now()).updatedAt(Instant.now()).build()));
        }
        var listed = read(reader, gate.getId() + "/changes", 200);
        assertThat(listed.at("/repositories/1/review_head_sha").asText()).isEqualTo(selectedHead);
        String path = listed.at("/repositories/1/changes/0/path").asText();
        assertThat(path).isEqualTo("web/same.txt");
        var result = diff(gate, path, selectedHead, 200);
        assertThat(result.path("patch").asText()).contains("-old web", "+updated web").doesNotContain("updated main");
        var ui = mockMvc.perform(get("/api/gates/{id}/diff", gate.getId())
                        .param("path", path).param("review_head_sha", selectedHead)
                        .header("Authorization", "Bearer " + loginAsAdmin()))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(result.path("patch")).isEqualTo(objectMapper.readTree(ui.getContentAsByteArray()).at("/data/patch"));
        var web = Path.of(run.getWorkspaceRoot()).resolve("web");
        runFixtureCommand(web, "git", "commit", "--allow-empty", "-m", "other revision");
        diff(gate, path, selectedHead, 409);
    }

    @Test
    void workspacePathDisambiguatesRepositoriesAndMatchesUi() throws Exception {
        var gate = fixture();
        doReturn(changes(gate)).when(owner).findGateChanges(eq(gate.getId()), any(), isNull());
        var patch = "@@ -1 +1 @@\n-old\n+new\n";
        doReturn(web(gate, patch)).when(owner).findGateDiff(eq(gate.getId()), eq("web/" + FILE), eq(SECOND), any(), any());
        var page = read(reader, gate.getId() + "/changes", 200);
        assertThat(page.at("/repositories/0/changes/0/path").asText()).isEqualTo("main/" + FILE);
        assertThat(page.at("/repositories/1/changes/0/path").asText()).isEqualTo("web/" + FILE);
        assertThat(page.at("/repositories/1/review_head_sha").asText()).isEqualTo(SECOND);
        var ui = mockMvc.perform(get("/api/gates/{id}/diff", gate.getId())
                        .param("path", "web/" + FILE).param("review_head_sha", SECOND)
                        .header("Authorization", "Bearer " + loginAsAdmin()))
                .andExpect(status().isOk()).andReturn().getResponse();
        var data = diff(gate, "web/" + FILE, SECOND, 200);
        assertThat(data.path("patch")).isEqualTo(objectMapper.readTree(ui.getContentAsByteArray()).at("/data/patch"));
        assertThat(data.path("repository_alias").asText()).isEqualTo("web");
        assertThat(data.has("modified_content")).isFalse();
        assertThat(data.path("content_sha256").asText()).hasSize(64);
        assertThat(data.path("truncated").asBoolean()).isFalse();
    }

    @Test
    void rejectsWrongHeadUnknownPathsAndMissingWorkingTreeVersion() throws Exception {
        var gate = fixture();
        doReturn(changes(gate)).when(owner).findGateChanges(eq(gate.getId()), any(), isNull());
        diff(gate, "web/" + FILE, HEAD, 409);
        diff(gate, "/secret.txt", HEAD, 400);
        diff(gate, "main/../private", HEAD, 400);
        diff(gate, "other.txt", HEAD, 400);
        read(reader, gate.getId() + "/diff?path=web/img&review_head_sha=" + SECOND, 400);
        verify(owner, never()).findGateDiff(any(), any(), any(), any(), any());
    }

    @Test
    void preservesBinaryDeletionAndRunScopeContext() throws Exception {
        var gate = fixture();
        doReturn(changes(gate)).when(owner).findGateChanges(eq(gate.getId()), any(), isNull());
        for (String file : List.of("img", "old")) {
            doReturn(new GateDiffResult(gate.getId(), gate.getRunId(), file, "", "base", "", false, false,
                    false, "web", file, SECOND, SECOND, true))
                    .when(owner).findGateDiff(eq(gate.getId()), eq("web/" + file), eq(SECOND), any(), isNull());
        }
        assertThat(diff(gate, "web/img", SECOND, 200).path("binary").asBoolean()).isTrue();
        assertThat(diff(gate, "web/old", SECOND, 200).path("deleted").asBoolean()).isTrue();
        String path = ".hgsdlc/report.md";
        var context = new RunArtifactContext(path, "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
                "work", UUID.randomUUID(), 1);
        doReturn(new GateDiffResult(gate.getId(), gate.getRunId(), path, "", "", "hello", false,
                false, false, null, null, null, null, false, context))
                .when(owner).findGateDiff(eq(gate.getId()), eq(path), eq(""), any(), isNull());
        var result = diff(gate, path, "", 200);
        assertThat(result.at("/artifact_context/workspace_path").asText()).isEqualTo(path);
        assertThat(result.path("patch").asText()).contains("hello");
    }

    @Test
    void limitsPatchAtUtf8LineBoundaryAndDetectsContentDriftWithoutCommit() throws Exception {
        var gate = fixture();
        doReturn(changes(gate)).when(owner).findGateChanges(eq(gate.getId()), any(), isNull());
        String patch = "+Ж\n".repeat(32769);
        var first = web(gate, patch);
        doReturn(first, first, first, web(gate, "changed")).when(owner)
                .findGateDiff(eq(gate.getId()), eq("web/" + FILE), eq(SECOND), any(), isNull());
        var result = diff(gate, "web/" + FILE, SECOND, 200);
        assertThat(result.path("patch").asText()).isEqualTo("+Ж\n".repeat(32768));
        assertThat(result.path("truncated").asBoolean()).isTrue();
        diff(gate, "web/" + FILE, SECOND, 409);
    }

    @Test
    void refusesSystemAndOtherRolesBeforeOwnerComparisonAndReportsWorkerLoss() throws Exception {
        var id = fixture().getId();
        read(system, id + "/changes", 403);
        read(observer, id + "/changes", 403);
        verify(owner, never()).findGateChanges(any(), any(), any());
        doThrow(new RunWorkerUnavailableException("worker unavailable")).when(owner).findGateChanges(eq(id), any(), isNull());
        read(reader, id + "/changes", 503);
    }
}
