package ru.hgd.sdlc.runtime;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceRoot;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import org.springframework.http.MediaType;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
@DirtiesContext
class RunCodeEditorEndpointTest extends RuntimeIntegrationTestBase {

    @Autowired
    private RunRepositoryRepository runRepositoryRepository;

    @Autowired private WorkerRegistrationSession worker;
    @Autowired private ExecutionNodeExecutionRepository executions;
    private UUID fixtureRunId;
    private Path runRoot;

    private String authToken;

    private UUID projectId;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        configureRuntime(tempDir, null);
        projectId = createProject("file:///unused.git").getId();
        authToken = loginAsTestUser();
        fixtureRunId = UUID.randomUUID();
        runRoot = RunWorkspaceRoot.resolve(worker.workspaceRoot(), fixtureRunId);
    }

    @Test
    void treeListsWorkspaceFilesAndAlwaysHidesGit() throws Exception {
        String baseSha = initRepoWithChanges(repo());
        RunEntity run = createRun(baseSha);

        MvcResult result = mockMvc.perform(get("/api/runs/{runId}/tree", run.getId())
                        .param("path", "main")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.workspace_ready").value(true))
                .andReturn();

        JsonNode nodes = objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("nodes");
        Map<String, JsonNode> byName = new HashMap<>();
        nodes.forEach((n) -> byName.put(n.path("name").asText(), n));

        Assertions.assertTrue(byName.containsKey("README.md"), "README.md present");
        Assertions.assertTrue(byName.containsKey("src"), "src dir present");
        Assertions.assertTrue(byName.containsKey("newfile.txt"), "untracked file present");
        Assertions.assertFalse(byName.containsKey(".git"), ".git always hidden");
        Assertions.assertEquals("dir", byName.get("src").path("kind").asText());
        Assertions.assertEquals("file", byName.get("README.md").path("kind").asText());
        Assertions.assertEquals("modified", byName.get("README.md").path("change_status").asText());
        Assertions.assertEquals("untracked", byName.get("newfile.txt").path("change_status").asText());
    }

    @Test
    void treeShowsRunMetadataOutsideGitRepository() throws Exception {
        // Run metadata is a sibling of the repository, so repository ignore rules do not hide it.
        Path repo = repo();
        String baseSha = initRepoWithChanges(repo);
        Path runScope = repo.getParent().resolve(".hgsdlc/nodes/demo-node/attempt-1");
        Files.createDirectories(runScope);
        Files.writeString(runScope.resolve("step-summary.json"), "{}\n",
                StandardCharsets.UTF_8);
        RunEntity run = createRun(baseSha);

        MvcResult result = mockMvc.perform(get("/api/runs/{runId}/tree", run.getId())
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode nodes = objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("nodes");
        Map<String, JsonNode> byName = new HashMap<>();
        nodes.forEach((n) -> byName.put(n.path("name").asText(), n));
        Assertions.assertTrue(byName.containsKey(".hgsdlc"), ".hgsdlc is outside the Git repository");
    }

    @Test
    void codeEditorUsesRunWorkspaceRootForContainerLayout() throws Exception {
        Path mainRepo = runRoot.resolve("main");
        String baseSha = initRepoWithChanges(mainRepo);
        Path artifact = runRoot.resolve(".hgsdlc/nodes/demo-node/attempt-1/step-summary.json");
        Files.createDirectories(artifact.getParent());
        Files.writeString(artifact, "{\"ok\":true}\n", StandardCharsets.UTF_8);
        RunEntity run = createRun(baseSha);

        MvcResult treeResult = mockMvc.perform(get("/api/runs/{runId}/tree", run.getId())
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.workspace_ready").value(true))
                .andReturn();
        JsonNode nodes = objectMapper.readTree(treeResult.getResponse().getContentAsString())
                .path("data").path("nodes");
        Map<String, JsonNode> byName = new HashMap<>();
        nodes.forEach((n) -> byName.put(n.path("name").asText(), n));
        Assertions.assertTrue(byName.containsKey("main"), "main repo folder visible at workspace root");
        Assertions.assertTrue(byName.containsKey(".hgsdlc"), ".hgsdlc run artifacts visible at workspace root");
        Assertions.assertEquals("main", byName.get("main").path("path").asText());
        Assertions.assertEquals(".hgsdlc", byName.get(".hgsdlc").path("path").asText());

        mockMvc.perform(get("/api/runs/{runId}/file", run.getId())
                        .param("path", "main/README.md")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").value("line1\nline2\n"));

        mockMvc.perform(get("/api/runs/{runId}/file", run.getId())
                        .param("path", ".hgsdlc/nodes/demo-node/attempt-1/step-summary.json")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").value("{\"ok\":true}\n"));
    }

    @Test
    void treeHidesGitignoredPath() throws Exception {
        Path repo = repo();
        String baseSha = initRepoWithChanges(repo);
        Files.writeString(repo.resolve(".gitignore"), "build.log\n", StandardCharsets.UTF_8);
        Files.writeString(repo.resolve("build.log"), "noise\n", StandardCharsets.UTF_8);
        RunEntity run = createRun(baseSha);

        MvcResult result = mockMvc.perform(get("/api/runs/{runId}/tree", run.getId())
                        .param("path", "main")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode nodes = objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("nodes");
        Map<String, JsonNode> byName = new HashMap<>();
        nodes.forEach((n) -> byName.put(n.path("name").asText(), n));
        Assertions.assertFalse(byName.containsKey("build.log"), "gitignored file hidden from tree");
        Assertions.assertTrue(byName.containsKey("README.md"), "non-ignored file still present");
    }

    @Test
    void treeMarksProducedArtifactNode() throws Exception {
        Path repo = repo();
        String baseSha = initRepoWithChanges(repo);
        RunEntity run = createRun(baseSha, RunStatus.RUNNING, """
                {"nodes":[{"id":"node-1","node_kind":"command","produced_artifacts":[{"scope":"project","path":"README.md"}]}]}
                """);

        MvcResult result = mockMvc.perform(get("/api/runs/{runId}/tree", run.getId())
                        .param("path", "main")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode nodes = objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("nodes");
        Map<String, JsonNode> byName = new HashMap<>();
        nodes.forEach((n) -> byName.put(n.path("name").asText(), n));
        Assertions.assertTrue(byName.get("README.md").path("produced").asBoolean(),
                "declared produced_artifacts path flagged in tree");
        Assertions.assertFalse(byName.get("newfile.txt").path("produced").asBoolean(),
                "non-produced path not flagged");
    }

    @Test
    void treeCollapsesSingleChildDirectoryChains() throws Exception {
        Path repo = repo();
        initRepoWithChanges(repo);
        // Single-child chain pkg/one/two/Leaf.java -> collapses to "pkg/one/two".
        Files.createDirectories(repo.resolve("pkg/one/two"));
        Files.writeString(repo.resolve("pkg/one/two/Leaf.java"), "class Leaf {}\n", StandardCharsets.UTF_8);
        // Directory with two entries must NOT collapse.
        Files.createDirectories(repo.resolve("multi/sub"));
        Files.writeString(repo.resolve("multi/A.java"), "class A {}\n", StandardCharsets.UTF_8);
        Files.writeString(repo.resolve("multi/sub/B.java"), "class B {}\n", StandardCharsets.UTF_8);
        RunEntity run = createRun(null);

        MvcResult result = mockMvc.perform(get("/api/runs/{runId}/tree", run.getId())
                        .param("path", "main")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode nodes = objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("nodes");
        Map<String, JsonNode> byName = new HashMap<>();
        nodes.forEach((n) -> byName.put(n.path("name").asText(), n));

        Assertions.assertTrue(byName.containsKey("pkg/one/two"), "single-child chain collapsed");
        Assertions.assertEquals("main/pkg/one/two", byName.get("pkg/one/two").path("path").asText());
        Assertions.assertTrue(byName.containsKey("multi"), "multi-entry dir not collapsed");
    }

    @Test
    void changesAgainstRunBaseSha() throws Exception {
        String baseSha = initRepoWithChanges(repo());
        RunEntity run = createRun(baseSha);

        MvcResult result = mockMvc.perform(get("/api/runs/{runId}/changes", run.getId())
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.diff_base").value("run_base"))
                .andExpect(jsonPath("$.data.workspace_ready").value(true))
                .andExpect(jsonPath("$.data.files_changed").value(2))
                .andReturn();

        JsonNode changes = objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("changes");
        Map<String, String> statusByPath = new HashMap<>();
        changes.forEach((c) -> statusByPath.put(c.path("path").asText(), c.path("status").asText()));
        Assertions.assertEquals("modified", statusByPath.get("README.md"));
        Assertions.assertEquals("untracked", statusByPath.get("newfile.txt"));
    }

    @Test
    void fileDiffAgainstRunBaseSha() throws Exception {
        String baseSha = initRepoWithChanges(repo());
        RunEntity run = createRun(baseSha);

        mockMvc.perform(get("/api/runs/{runId}/diff", run.getId())
                        .param("path", "main/README.md")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.diff_base").value("run_base"))
                .andExpect(jsonPath("$.data.is_binary").value(false))
                .andExpect(jsonPath("$.data.too_large").value(false))
                .andExpect(jsonPath("$.data.original_content").value("line1\n"))
                .andExpect(jsonPath("$.data.modified_content").value("line1\nline2\n"))
                .andExpect(jsonPath("$.data.patch").value(org.hamcrest.Matchers.containsString("line2")));
    }

    @Test
    void fileContentWithDetectedLanguage() throws Exception {
        String baseSha = initRepoWithChanges(repo());
        RunEntity run = createRun(baseSha);

        mockMvc.perform(get("/api/runs/{runId}/file", run.getId())
                        .param("path", "main/README.md")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").value("line1\nline2\n"))
                .andExpect(jsonPath("$.data.language").value("markdown"))
                .andExpect(jsonPath("$.data.is_binary").value(false))
                .andExpect(jsonPath("$.data.too_large").value(false));
    }

    @Test
    void rawFileReturnsBytesWithGuessedContentType() throws Exception {
        Path repo = repo();
        String baseSha = initRepoWithChanges(repo);
        // 1x1 PNG (валидный минимальный PNG-файл).
        byte[] png = java.util.Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");
        Files.write(repo.resolve("logo.png"), png);
        RunEntity run = createRun(baseSha);

        MvcResult result = mockMvc.perform(get("/api/runs/{runId}/file/raw", run.getId())
                        .param("path", "main/logo.png")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/png"))
                .andReturn();

        byte[] returned = result.getResponse().getContentAsByteArray();
        Assertions.assertArrayEquals(png, returned);
    }

    @Test
    void rawFileGuessesSvgContentType() throws Exception {
        Path repo = repo();
        String baseSha = initRepoWithChanges(repo);
        Files.writeString(repo.resolve("diagram.svg"),
                "<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>", StandardCharsets.UTF_8);
        RunEntity run = createRun(baseSha);

        mockMvc.perform(get("/api/runs/{runId}/file/raw", run.getId())
                        .param("path", "main/diagram.svg")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/svg+xml"));
    }

    @Test
    void rawFileMissingReturns404() throws Exception {
        Path repo = repo();
        String baseSha = initRepoWithChanges(repo);
        RunEntity run = createRun(baseSha);

        mockMvc.perform(get("/api/runs/{runId}/file/raw", run.getId())
                        .param("path", "main/does/not/exist.png")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isNotFound());
    }

    @Test
    void rawFilePathTraversalIsRejected() throws Exception {
        Path repo = repo();
        String baseSha = initRepoWithChanges(repo);
        RunEntity run = createRun(baseSha);

        mockMvc.perform(get("/api/runs/{runId}/file/raw", run.getId())
                        .param("path", "../outside.png")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rawFileTooLargeReturns400() throws Exception {
        Path repo = repo();
        String baseSha = initRepoWithChanges(repo);
        // > MAX_CONTENT_BYTES (1_000_000)
        byte[] big = new byte[1_000_001];
        Files.write(repo.resolve("big.png"), big);
        RunEntity run = createRun(baseSha);

        mockMvc.perform(get("/api/runs/{runId}/file/raw", run.getId())
                        .param("path", "main/big.png")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isBadRequest());
    }

    @ParameterizedTest(name = "outsideWorkspace={0}")
    @ValueSource(booleans = {true, false})
    void htmlPreviewResourcesCannotFollowSymlinksOrReadGitMetadata(boolean outsideWorkspace) throws Exception {
        Path repo = repo();
        String baseSha = initRepoWithChanges(repo);
        Path target = Files.createDirectories((outsideWorkspace ? tempDir : repo).resolve("preview"));
        Files.writeString(target.resolve("secret.css"), "confidential", StandardCharsets.UTF_8);
        Files.writeString(target.resolve("secret.html"), "<h1>confidential</h1>", StandardCharsets.UTF_8);
        Files.createSymbolicLink(repo.resolve("escape.css"), target.resolve("secret.css"));
        Files.createSymbolicLink(repo.resolve("escape.html"), target.resolve("secret.html"));
        Files.createSymbolicLink(repo.resolve("escape-dir"), target);
        RunEntity run = createRun(baseSha);

        var expectedStatus = outsideWorkspace ? status().isNotFound() : status().isBadRequest();
        for (String path : java.util.List.of("main/escape.css", "main/escape-dir/secret.css")) {
            mockMvc.perform(get("/api/runs/{runId}/file/raw", run.getId())
                            .param("path", path)
                            .header("Authorization", "Bearer " + authToken))
                    .andExpect(expectedStatus);
        }
        for (String endpoint : java.util.List.of("file", "diff")) {
            mockMvc.perform(get("/api/runs/{runId}/" + endpoint, run.getId())
                            .param("path", "main/escape.html")
                            .header("Authorization", "Bearer " + authToken))
                    .andExpect(expectedStatus);
        }
        mockMvc.perform(get("/api/runs/{runId}/file/raw", run.getId())
                        .param("path", "main/.git/config")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isNotFound());
    }

    @Test
    void rawPreviewReturnsLocalStylesheetAndFontWithExpectedMediaTypes() throws Exception {
        Path repo = repo();
        String baseSha = initRepoWithChanges(repo);
        Files.writeString(repo.resolve("tokens.css"), "h1 {color: red}", StandardCharsets.UTF_8);
        Files.write(repo.resolve("font.woff2"), new byte[]{1, 2, 3, 4});
        RunEntity run = createRun(baseSha);

        mockMvc.perform(get("/api/runs/{runId}/file/raw", run.getId())
                        .param("path", "main/tokens.css")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "text/css"));
        mockMvc.perform(get("/api/runs/{runId}/file/raw", run.getId())
                        .param("path", "main/font.woff2")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "font/woff2"));
    }

    @Test
    void rawFileUnknownExtensionFallsBackToOctetStream() throws Exception {
        Path repo = repo();
        String baseSha = initRepoWithChanges(repo);
        Files.write(repo.resolve("data.bin"), new byte[] { 1, 2, 3, 4 });
        RunEntity run = createRun(baseSha);

        mockMvc.perform(get("/api/runs/{runId}/file/raw", run.getId())
                        .param("path", "main/data.bin")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/octet-stream"));
    }

    @Test
    void fileReturnsSha256ContentHash() throws Exception {
        String baseSha = initRepoWithChanges(repo());
        RunEntity run = createRun(baseSha);

        MvcResult result = mockMvc.perform(get("/api/runs/{runId}/file", run.getId())
                        .param("path", "main/README.md")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode data = objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
        String hash = data.path("hash").asText();
        // README.md после initRepoWithChanges содержит "line1\nline2\n".
        Assertions.assertEquals("2751a3a2f303ad21752038085e2b8c5f98ecff61a2e4ebbd43506a941725be80", hash);
        Assertions.assertEquals(64, hash.length());
        Assertions.assertTrue(hash.matches("[0-9a-f]{64}"));
    }

    @Test
    void pathTraversalIsRejected() throws Exception {
        String baseSha = initRepoWithChanges(repo());
        RunEntity run = createRun(baseSha);

        mockMvc.perform(get("/api/runs/{runId}/file", run.getId())
                        .param("path", "../outside.txt")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isBadRequest());
    }

    @Test
    void workspaceNotReadyReturnsEmptyChangesAndTree() throws Exception {
        Path emptyDir = repo();
        Files.createDirectories(emptyDir);
        RunEntity run = createRunWithStatus(null, RunStatus.CREATED);

        mockMvc.perform(get("/api/runs/{runId}/changes", run.getId())
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.workspace_ready").value(false))
                .andExpect(jsonPath("$.data.files_changed").value(0));

        mockMvc.perform(get("/api/runs/{runId}/tree", run.getId())
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.workspace_ready").value(false));
    }

    @Test
    void fallsBackToHeadWhenBaseShaMissing() throws Exception {
        initRepoWithChanges(repo());
        RunEntity run = createRun(null);

        mockMvc.perform(get("/api/runs/{runId}/changes", run.getId())
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.diff_base").value("head"))
                .andExpect(jsonPath("$.data.workspace_ready").value(true));
    }

    @Test
    void saveWritesFileAndReturnsNewHash() throws Exception {
        String baseSha = initRepoWithChanges(repo());
        RunEntity run = createRunWithStatus(baseSha, RunStatus.WAITING_GATE);

        // Прочитать текущий hash README.md.
        MvcResult read = mockMvc.perform(get("/api/runs/{runId}/file", run.getId())
                        .param("path", "main/README.md")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk()).andReturn();
        String baseHash = objectMapper.readTree(read.getResponse().getContentAsString())
                .path("data").path("hash").asText();

        String body = objectMapper.writeValueAsString(
                Map.of("content", "line1\nline2\nEDITED\n", "base_hash", baseHash));

        MvcResult saved = mockMvc.perform(put("/api/runs/{runId}/file", run.getId())
                        .param("path", "main/README.md")
                        .header("Authorization", "Bearer " + authToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hash").isNotEmpty())
                .andReturn();

        // Файл на диске действительно перезаписан.
        Assertions.assertEquals("line1\nline2\nEDITED\n",
                Files.readString(repo().resolve("README.md"), StandardCharsets.UTF_8));
        // Новый hash отличается от базового.
        String newHash = objectMapper.readTree(saved.getResponse().getContentAsString())
                .path("data").path("hash").asText();
        Assertions.assertNotEquals(baseHash, newHash);
    }

    @Test
    void saveRejectsTerminalRunWith403() throws Exception {
        String baseSha = initRepoWithChanges(repo());
        RunEntity run = createRunWithStatus(baseSha, RunStatus.COMPLETED);
        String hash = currentHash(run.getId(), "README.md");
        putFile(run.getId(), "README.md", "x\n", hash).andExpect(status().isForbidden());
    }

    @Test
    void saveRejectsRunningRunWith409() throws Exception {
        String baseSha = initRepoWithChanges(repo());
        RunEntity run = createRunWithStatus(baseSha, RunStatus.RUNNING);
        String hash = currentHash(run.getId(), "README.md");
        putFile(run.getId(), "README.md", "x\n", hash).andExpect(status().isConflict());
    }

    @Test
    void saveRejectsQueuedRunWith409() throws Exception {
        String baseSha = initRepoWithChanges(repo());
        RunEntity run = createRunWithStatus(baseSha, RunStatus.QUEUED);
        String hash = currentHash(run.getId(), "README.md");
        putFile(run.getId(), "README.md", "x\n", hash).andExpect(status().isConflict());
    }

    @Test
    void saveRejectsStaleHashWith409() throws Exception {
        String baseSha = initRepoWithChanges(repo());
        RunEntity run = createRunWithStatus(baseSha, RunStatus.WAITING_GATE);
        putFile(run.getId(), "README.md", "x\n", "deadbeef").andExpect(status().isConflict());
    }

    @Test
    void saveRejectsPathTraversalWith400() throws Exception {
        String baseSha = initRepoWithChanges(repo());
        RunEntity run = createRunWithStatus(baseSha, RunStatus.WAITING_GATE);
        putFile(run.getId(), "../../etc/passwd", "x\n", "any").andExpect(status().isBadRequest());
    }

    @Test
    void saveRejectsMissingFileWith404() throws Exception {
        String baseSha = initRepoWithChanges(repo());
        RunEntity run = createRunWithStatus(baseSha, RunStatus.WAITING_GATE);
        putFile(run.getId(), "does/not/exist.txt", "x\n", "any").andExpect(status().isNotFound());
    }

    // --- helpers ---

    private Path repo() {
        return runRoot.resolve("main");
    }

    /** Initializes a git repo with a committed baseline, then applies working-tree changes. */
    private String initRepoWithChanges(Path repo) throws Exception {
        Files.createDirectories(repo);
        runGit(repo, "init");
        runGit(repo, "config", "user.email", "code-editor-test@example.com");
        runGit(repo, "config", "user.name", "Code Editor Test");
        Files.writeString(repo.resolve("README.md"), "line1\n", StandardCharsets.UTF_8);
        Files.createDirectories(repo.resolve("src"));
        Files.writeString(repo.resolve("src/App.java"), "class App {}\n", StandardCharsets.UTF_8);
        runGit(repo, "add", ".");
        runGit(repo, "commit", "-m", "baseline");
        String baseSha = runGit(repo, "rev-parse", "HEAD").trim();

        // Working-tree changes after the baseline commit.
        Files.writeString(repo.resolve("README.md"), "line1\nline2\n", StandardCharsets.UTF_8);
        Files.writeString(repo.resolve("newfile.txt"), "hello\n", StandardCharsets.UTF_8);
        return baseSha;
    }

    private RunEntity createRun(String baseHeadSha) {
        return createRunWithStatus(baseHeadSha, RunStatus.RUNNING);
    }

    private RunEntity createRunWithStatus(String baseHeadSha, RunStatus status) {
        String nodeKind = status == RunStatus.WAITING_GATE ? "human_input" : "command";
        return createRun(baseHeadSha, status, """
                {"nodes":[{"id":"node-1","node_kind":"%s"}]}
                """.formatted(nodeKind));
    }

    private RunEntity createRun(String baseHeadSha, RunStatus status, String flowSnapshot) {
        RunEntity run = persistOwnedRunFixture(RunEntity.builder()
                .id(fixtureRunId)
                .projectId(projectId)
                .targetBranch("main")
                .workBranch("codex/test")
                .flowCanonicalName("test-flow@1.0")
                .flowSnapshotJson(flowSnapshot)
                .checkpointMode("PER_ATTEMPT")
                .status(status)
                .currentNodeId("node-1")
                .featureRequest("editor test")
                .createdBy("test")
                .createdAt(Instant.now())
                .build());
        saveRunRepository(run, baseHeadSha);
        if (status == RunStatus.RUNNING) {
            executions.save(NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                    .nodeId("node-1").nodeKind("command").attemptNo(1).currentLine(true)
                    .status(NodeExecutionStatus.RUNNING).startedAt(Instant.now()).build());
        }
        if (status == RunStatus.WAITING_GATE) {
            var attempt = executions.save(NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                    .nodeId("node-1").nodeKind("human_input").attemptNo(1).currentLine(true)
                    .status(NodeExecutionStatus.WAITING_GATE).startedAt(Instant.now()).build());
            gateInstanceRepository.save(GateInstanceEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                    .nodeId("node-1").nodeExecutionId(attempt.getId()).gateKind(GateKind.HUMAN_INPUT)
                    .status(GateStatus.AWAITING_INPUT).payloadJson("{}").openedAt(Instant.now()).build());
        }
        return run;
    }

    private String runGit(Path workDir, String... args) throws IOException {
        String[] command = new String[args.length + 1];
        command[0] = "git";
        System.arraycopy(args, 0, command, 1, args.length);
        Process process = new ProcessBuilder(command)
                .directory(workDir.toFile())
                .redirectErrorStream(true)
                .start();
        String output;
        try (var input = process.getInputStream()) {
            output = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        try {
            int exit = process.waitFor();
            if (exit != 0) {
                throw new IllegalStateException("git " + String.join(" ", args) + " failed:\n" + output);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("git interrupted", ex);
        }
        return output;
    }

    private void saveRunRepository(RunEntity run, String baseHeadSha) {
        runRepositoryRepository.saveAll(java.util.List.of(RunRepositoryEntity.builder()
                .id(UUID.randomUUID())
                .runId(run.getId())
                .alias("main")
                .repoUrl("https://example.com/main.git")
                .targetBranch("main")
                .workBranch("codex/test")
                .baseHeadSha(baseHeadSha)
                .selectionOrder(0)
                .publishStatus(RunPublishStatus.PENDING)
                .pushStatus(RunPublishStatus.PENDING)
                .prStatus(RunPublishStatus.SKIPPED)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build()));
    }

    private String currentHash(UUID runId, String path) throws Exception {
        MvcResult r = mockMvc.perform(get("/api/runs/{runId}/file", runId)
                        .param("path", "main/" + path).header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).path("data").path("hash").asText();
    }

    private org.springframework.test.web.servlet.ResultActions putFile(
            UUID runId, String path, String content, String baseHash) throws Exception {
        String body = objectMapper.writeValueAsString(new HashMap<>() {{
            put("content", content);
            put("base_hash", baseHash);
        }});
        return mockMvc.perform(put("/api/runs/{runId}/file", runId)
                .param("path", path.startsWith("../") ? path : "main/" + path)
                .header("Authorization", "Bearer " + authToken)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
