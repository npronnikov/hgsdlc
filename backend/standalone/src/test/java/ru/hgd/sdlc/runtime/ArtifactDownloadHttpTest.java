package ru.hgd.sdlc.runtime;

import java.time.Instant;
import java.util.Set;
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
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.result.ArtifactDownload;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
class ArtifactDownloadHttpTest extends RuntimeIntegrationTestBase {
    @Autowired ApiKeyCommandUseCase keys;
    @org.springframework.boot.test.mock.mockito.SpyBean
    private ru.hgd.sdlc.application.execution.port.in.RunOwnerDataQueryUseCase queries;
    @Autowired private ExecutionNodeExecutionRepository executions;
    private GateInstanceEntity gate;
    private String session;

    private UUID project;
    private UUID otherProject;
    private String userKey;
    private String systemKey;

    @BeforeEach
    void configureKeys() throws Exception {
        loginFresh("admin", "admin");
        project = createProject("https://example.invalid/a.git").getId();
        otherProject = createProject("https://example.invalid/c.git").getId();
        var account = createTeamUser("download-" + UUID.randomUUID(), "fixture", TeamRole.DEV,
                ru.hgd.sdlc.domain.project.Project.DEFAULT_TEAM_ID);
        session = login(account.getUsername(), "fixture");
        var actor = new ApiKeyActor(ApiKeyActor.Type.USER, account.getId());
        var expires = Instant.now().plusSeconds(600);
        var projects = Set.of(project.toString());
        userKey = keys.createApiKey("K", expires, projects, "issuer", actor).plaintext();
        systemKey = keys.createApiKey("S", expires, projects, "issuer", ApiKeyActor.system()).plaintext();

        var run = persistOwnedRunFixture(RunEntity.builder().id(UUID.randomUUID()).projectId(project)
                .targetBranch("main").flowCanonicalName("input@1.0").currentNodeId("input")
                .flowSnapshotJson("""
                        {"nodes":[{"id":"input","type":"human_input","allowed_roles":["DEV"],
                        "on_submit":{"transition":"done"},"on_rework":{"transition":"done"}},
                        {"id":"done","type":"terminal"}]}
                        """)
                .status(RunStatus.WAITING_GATE).featureRequest("input permissions")
                .createdBy("admin").createdAt(Instant.now()).build());
        var execution = executions.save(NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeId("input").nodeKind("human_input").status(NodeExecutionStatus.WAITING_GATE)
                .attemptNo(1).currentLine(true).startedAt(Instant.now()).build());
        gate = gateInstanceRepository.save(GateInstanceEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeExecutionId(execution.getId()).nodeId("input").gateKind(GateKind.HUMAN_INPUT)
                .assigneeRole("DEV").status(GateStatus.AWAITING_INPUT).openedAt(Instant.now())
                .payloadJson("{\"human_input_artifacts\":[]}").build());
    }

    private final UUID artifact = UUID.randomUUID();

    @org.springframework.boot.test.mock.mockito.SpyBean
    private ru.hgd.sdlc.application.execution.service.GateArtifactSelection selections;

    @Test
    void consoleUsesTheArtifactIdsFromTheCurrentVisibleGate() throws Exception {
        var visible = new ru.hgd.sdlc.application.execution.result.ArtifactDownload.VisibleArtifact(
                artifact, gate.getNodeExecutionId(), "report", "summary.md", 17L);
        org.mockito.Mockito.doReturn(java.util.List.of(visible)).when(selections).visible(
                gate.getRunId(), gate.getId(), gate.getResourceVersion());
        var result = mockMvc.perform(get("/api/runs/{id}", gate.getRunId())
                        .header("Authorization", "Bearer " + session))
                .andExpect(status().isOk()).andReturn().getResponse();
        var card = objectMapper.readTree(result.getContentAsByteArray()).at("/data/current_gate");
        assertThat(card.path("resource_version").longValue()).isEqualTo(gate.getResourceVersion());
        var file = card.at("/payload/downloadable_artifacts/0");
        assertThat(file.path("artifact_version_id").textValue()).isEqualTo(artifact.toString());
        assertThat(file.path("filename").textValue()).isEqualTo("summary.md");
    }

    @Test
    void failureBeforeHeadersStaysAJsonError() throws Exception {
        for (var reason : ArtifactDownload.Reason.values()) {
            org.mockito.Mockito.doThrow(new ArtifactDownload.Failure(reason)).when(queries).openArtifactDownload(
                    org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                    org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyLong(),
                    org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
            for (String credential : java.util.List.of("Bearer " + session, "ApiKey " + userKey)) {
                var response = mockMvc.perform(download(credential))
                        .andExpect(status().is(reason == ArtifactDownload.Reason.CONTENT_UNAVAILABLE ? 404 : 409))
                        .andReturn().getResponse();
                assertThat(response.getHeader("Content-Disposition")).isNull();
                var error = objectMapper.readTree(response.getContentAsByteArray()).at("/error/code");
                assertThat(error.asText()).isEqualTo(reason.name());
            }
        }
    }


    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder download(String credential) {
        return get((credential.startsWith("ApiKey ") ? "/api/external/v1" : "/api")
                + "/gates/{id}/artifacts/{version}/download", gate.getId(), artifact)
                .header("Authorization", credential)
                .param("expected_gate_version", Long.toString(gate.getResourceVersion()));
    }

    @Test
    void bothTransportsReturnIdenticalBytesWithoutAJsonEnvelope() throws Exception {
        byte[] expected = {0, 13, 10, -1};
        for (String credential : java.util.List.of("Bearer " + session, "ApiKey " + userKey)) {
            var stream = new java.io.ByteArrayInputStream(expected);
            var file = new ArtifactDownload("сводка 1.bin", expected.length, stream);
            org.mockito.Mockito.doReturn(file).when(queries).openArtifactDownload(
                    org.mockito.ArgumentMatchers.eq(gate.getRunId()), org.mockito.ArgumentMatchers.eq(gate.getId()),
                    org.mockito.ArgumentMatchers.eq(artifact), org.mockito.ArgumentMatchers.eq(gate.getResourceVersion()),
                    org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.nullable(String.class));
            var response = mockMvc.perform(download(credential)).andExpect(status().isOk()).andReturn().getResponse();
            assertThat(response.getContentAsByteArray()).isEqualTo(expected);
            assertThat(response.getContentType()).isEqualTo("application/octet-stream");
            assertThat(response.getHeader("Cache-Control")).contains("no-store");
            assertThat(response.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
            assertThat(response.getHeader("Content-Length")).isEqualTo("4");
            var disposition = org.springframework.http.ContentDisposition.parse(response.getHeader("Content-Disposition"));
            assertThat(disposition.isAttachment()).isTrue();
            assertThat(disposition.getFilename()).isEqualTo("сводка 1.bin");
        }
    }

    @Test
    void systemAndOtherProjectsCannotOpenTheDownload() throws Exception {
        mockMvc.perform(download("ApiKey " + systemKey)).andExpect(status().isForbidden());
        var admin = userRepository.findByUsername("admin").orElseThrow();
        var key = keys.createApiKey("foreign", Instant.now().plusSeconds(600), Set.of(otherProject.toString()), "issuer",
                new ApiKeyActor(ApiKeyActor.Type.USER, admin.getId())).plaintext();
        mockMvc.perform(download("ApiKey " + key)).andExpect(status().isNotFound());
        org.mockito.Mockito.verify(queries, org.mockito.Mockito.never()).openArtifactDownload(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }
}
