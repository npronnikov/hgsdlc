package ru.hgd.sdlc.runtime;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RunCodeEditorEndpointTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ExecutionRunRepository runRepository;

    @TempDir
    Path tempDir;

    private String authToken;

    @BeforeEach
    void setUp() throws Exception {
        String loginPayload = objectMapper.writeValueAsString(Map.of("username", "test", "password", "test"));
        String response = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginPayload))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        authToken = objectMapper.readTree(response).path("data").path("token").asText();
    }

    @Test
    void treeListsWorkspaceFilesAndAlwaysHidesGit() throws Exception {
        String baseSha = initRepoWithChanges(repo("tree"));
        RunEntity run = createRun(repo("tree"), baseSha);

        MvcResult result = mockMvc.perform(get("/api/runs/{runId}/tree", run.getId())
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
    void treeShowsHgsdlcWhenNotGitIgnored() throws Exception {
        // initRepoWithChanges() adds ".hgsdlc/" to .git/info/exclude, mirroring production
        // bootstrap. Display != commit-exclusion (see
        // docs/superpowers/specs/2026-07-05-hgsdlc-visibility-produced-artifacts-design.md): since
        // .hgsdlc IS gitignored here, it stays hidden from the tree in this scenario.
        Path repo = repo("hgsdlc-ignored");
        String baseSha = initRepoWithChanges(repo);
        Files.createDirectories(repo.resolve(".hgsdlc/nodes/demo-node/attempt-1"));
        Files.writeString(repo.resolve(".hgsdlc/nodes/demo-node/attempt-1/step-summary.json"), "{}\n",
                StandardCharsets.UTF_8);
        RunEntity run = createRun(repo, baseSha);

        MvcResult result = mockMvc.perform(get("/api/runs/{runId}/tree", run.getId())
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode nodes = objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("nodes");
        Map<String, JsonNode> byName = new HashMap<>();
        nodes.forEach((n) -> byName.put(n.path("name").asText(), n));
        Assertions.assertFalse(byName.containsKey(".hgsdlc"), ".hgsdlc still hidden while gitignored");
    }

    @Test
    void treeShowsHgsdlcWhenGitignoreDoesNotExcludeIt() throws Exception {
        // A workspace where .hgsdlc is NOT covered by any gitignore mechanism: it must now be
        // visible in the tree (the hardcoded ALWAYS_HIDDEN entry for .hgsdlc was removed).
        Path repo = repo("hgsdlc-visible");
        Files.createDirectories(repo);
        runGit(repo, "init");
        runGit(repo, "config", "user.email", "code-editor-test@example.com");
        runGit(repo, "config", "user.name", "Code Editor Test");
        Files.writeString(repo.resolve("README.md"), "line1\n", StandardCharsets.UTF_8);
        runGit(repo, "add", ".");
        runGit(repo, "commit", "-m", "baseline");
        String baseSha = runGit(repo, "rev-parse", "HEAD").trim();
        Files.createDirectories(repo.resolve(".hgsdlc/nodes/demo-node/attempt-1"));
        Files.writeString(repo.resolve(".hgsdlc/nodes/demo-node/attempt-1/step-summary.json"), "{}\n",
                StandardCharsets.UTF_8);
        RunEntity run = createRun(repo, baseSha);

        MvcResult result = mockMvc.perform(get("/api/runs/{runId}/tree", run.getId())
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode nodes = objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("nodes");
        Map<String, JsonNode> byName = new HashMap<>();
        nodes.forEach((n) -> byName.put(n.path("name").asText(), n));
        Assertions.assertTrue(byName.containsKey(".hgsdlc"), ".hgsdlc visible when not gitignored");
        Assertions.assertFalse(byName.containsKey(".git"), ".git still always hidden");
    }

    @Test
    void codeEditorUsesRunWorkspaceRootForContainerLayout() throws Exception {
        Path runRoot = repo("container-layout");
        Path mainRepo = runRoot.resolve("main");
        String baseSha = initRepoWithChanges(mainRepo);
        Path artifact = runRoot.resolve(".hgsdlc/nodes/demo-node/attempt-1/step-summary.json");
        Files.createDirectories(artifact.getParent());
        Files.writeString(artifact, "{\"ok\":true}\n", StandardCharsets.UTF_8);
        RunEntity run = createRun(runRoot, baseSha);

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
        Path repo = repo("gitignore");
        String baseSha = initRepoWithChanges(repo);
        Files.writeString(repo.resolve(".gitignore"), "build.log\n", StandardCharsets.UTF_8);
        Files.writeString(repo.resolve("build.log"), "noise\n", StandardCharsets.UTF_8);
        RunEntity run = createRun(repo, baseSha);

        MvcResult result = mockMvc.perform(get("/api/runs/{runId}/tree", run.getId())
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
        Path repo = repo("produced");
        String baseSha = initRepoWithChanges(repo);
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .projectId(UUID.randomUUID())
                .targetBranch("main")
                .workBranch("codex/test")
                .flowCanonicalName("test-flow@1.0")
                .flowSnapshotJson("""
                        {"nodes":[{"id":"node-1","produced_artifacts":[{"scope":"project","path":"README.md"}]}]}""")
                .status(RunStatus.RUNNING)
                .currentNodeId("node-1")
                .featureRequest("editor test")
                .workspaceRoot(repo.toAbsolutePath().toString())
                .baseHeadSha(baseSha)
                .createdBy("test")
                .createdAt(Instant.now())
                .build();
        run = runRepository.save(run);

        MvcResult result = mockMvc.perform(get("/api/runs/{runId}/tree", run.getId())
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
        Path repo = repo("collapse");
        initRepoWithChanges(repo);
        // Single-child chain pkg/one/two/Leaf.java -> collapses to "pkg/one/two".
        Files.createDirectories(repo.resolve("pkg/one/two"));
        Files.writeString(repo.resolve("pkg/one/two/Leaf.java"), "class Leaf {}\n", StandardCharsets.UTF_8);
        // Directory with two entries must NOT collapse.
        Files.createDirectories(repo.resolve("multi/sub"));
        Files.writeString(repo.resolve("multi/A.java"), "class A {}\n", StandardCharsets.UTF_8);
        Files.writeString(repo.resolve("multi/sub/B.java"), "class B {}\n", StandardCharsets.UTF_8);
        RunEntity run = createRun(repo, null);

        MvcResult result = mockMvc.perform(get("/api/runs/{runId}/tree", run.getId())
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode nodes = objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("nodes");
        Map<String, JsonNode> byName = new HashMap<>();
        nodes.forEach((n) -> byName.put(n.path("name").asText(), n));

        Assertions.assertTrue(byName.containsKey("pkg/one/two"), "single-child chain collapsed");
        Assertions.assertEquals("pkg/one/two", byName.get("pkg/one/two").path("path").asText());
        Assertions.assertTrue(byName.containsKey("multi"), "multi-entry dir not collapsed");
    }

    @Test
    void changesAgainstRunBaseSha() throws Exception {
        String baseSha = initRepoWithChanges(repo("changes"));
        RunEntity run = createRun(repo("changes"), baseSha);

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
    void hidesQuarantinedRuntimeManagedFiles() throws Exception {
        Path repo = repo("quarantine");
        String baseSha = initRepoWithChanges(repo);
        // Runtime swapped the project's CLAUDE.md for injected rules; quarantine manifest tracks it.
        Files.writeString(repo.resolve("CLAUDE.md"), "# HGSDLC Runtime Rules\n", StandardCharsets.UTF_8);
        Path quarantineDir = repo.resolve(".hgsdlc/quarantine");
        Files.createDirectories(quarantineDir);
        Files.writeString(quarantineDir.resolve("quarantine.json"), """
                {"version":"1","entries":[
                  {"agent":"claude","kind":"TRACKED_ORIGINAL","path":"CLAUDE.md",
                   "quarantinePath":".hgsdlc/quarantine/original/CLAUDE.md","state":"QUARANTINED","tracked":true}
                ]}""", StandardCharsets.UTF_8);
        RunEntity run = createRun(repo, baseSha);

        MvcResult changes = mockMvc.perform(get("/api/runs/{runId}/changes", run.getId())
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode changeNodes = objectMapper.readTree(changes.getResponse().getContentAsString())
                .path("data").path("changes");
        boolean claudeInChanges = false;
        for (JsonNode c : changeNodes) {
            if ("CLAUDE.md".equals(c.path("path").asText())) claudeInChanges = true;
        }
        Assertions.assertFalse(claudeInChanges, "quarantined CLAUDE.md hidden from changes");

        MvcResult tree = mockMvc.perform(get("/api/runs/{runId}/tree", run.getId())
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode treeNodes = objectMapper.readTree(tree.getResponse().getContentAsString())
                .path("data").path("nodes");
        boolean claudeInTree = false;
        for (JsonNode n : treeNodes) {
            if ("CLAUDE.md".equals(n.path("name").asText())) claudeInTree = true;
        }
        Assertions.assertFalse(claudeInTree, "quarantined CLAUDE.md hidden from tree");
    }

    @Test
    void fileDiffAgainstRunBaseSha() throws Exception {
        String baseSha = initRepoWithChanges(repo("diff"));
        RunEntity run = createRun(repo("diff"), baseSha);

        mockMvc.perform(get("/api/runs/{runId}/diff", run.getId())
                        .param("path", "README.md")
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
        String baseSha = initRepoWithChanges(repo("file"));
        RunEntity run = createRun(repo("file"), baseSha);

        mockMvc.perform(get("/api/runs/{runId}/file", run.getId())
                        .param("path", "README.md")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").value("line1\nline2\n"))
                .andExpect(jsonPath("$.data.language").value("markdown"))
                .andExpect(jsonPath("$.data.is_binary").value(false))
                .andExpect(jsonPath("$.data.too_large").value(false));
    }

    @Test
    void rawFileReturnsBytesWithGuessedContentType() throws Exception {
        Path repo = repo("raw");
        String baseSha = initRepoWithChanges(repo);
        // 1x1 PNG (валидный минимальный PNG-файл).
        byte[] png = java.util.Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");
        Files.write(repo.resolve("logo.png"), png);
        RunEntity run = createRun(repo, baseSha);

        MvcResult result = mockMvc.perform(get("/api/runs/{runId}/file/raw", run.getId())
                        .param("path", "logo.png")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/png"))
                .andReturn();

        byte[] returned = result.getResponse().getContentAsByteArray();
        Assertions.assertArrayEquals(png, returned);
    }

    @Test
    void rawFileGuessesSvgContentType() throws Exception {
        Path repo = repo("raw-svg");
        String baseSha = initRepoWithChanges(repo);
        Files.writeString(repo.resolve("diagram.svg"),
                "<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>", StandardCharsets.UTF_8);
        RunEntity run = createRun(repo, baseSha);

        mockMvc.perform(get("/api/runs/{runId}/file/raw", run.getId())
                        .param("path", "diagram.svg")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/svg+xml"));
    }

    @Test
    void rawFileMissingReturns404() throws Exception {
        Path repo = repo("raw-missing");
        String baseSha = initRepoWithChanges(repo);
        RunEntity run = createRun(repo, baseSha);

        mockMvc.perform(get("/api/runs/{runId}/file/raw", run.getId())
                        .param("path", "does/not/exist.png")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isNotFound());
    }

    @Test
    void rawFilePathTraversalIsRejected() throws Exception {
        Path repo = repo("raw-safety");
        String baseSha = initRepoWithChanges(repo);
        RunEntity run = createRun(repo, baseSha);

        mockMvc.perform(get("/api/runs/{runId}/file/raw", run.getId())
                        .param("path", "../outside.png")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rawFileTooLargeReturns400() throws Exception {
        Path repo = repo("raw-toolarge");
        String baseSha = initRepoWithChanges(repo);
        // > MAX_CONTENT_BYTES (1_000_000)
        byte[] big = new byte[1_000_001];
        Files.write(repo.resolve("big.png"), big);
        RunEntity run = createRun(repo, baseSha);

        mockMvc.perform(get("/api/runs/{runId}/file/raw", run.getId())
                        .param("path", "big.png")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rawFileUnknownExtensionFallsBackToOctetStream() throws Exception {
        Path repo = repo("raw-octet");
        String baseSha = initRepoWithChanges(repo);
        Files.write(repo.resolve("data.bin"), new byte[] { 1, 2, 3, 4 });
        RunEntity run = createRun(repo, baseSha);

        mockMvc.perform(get("/api/runs/{runId}/file/raw", run.getId())
                        .param("path", "data.bin")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/octet-stream"));
    }

    @Test
    void fileReturnsSha256ContentHash() throws Exception {
        String baseSha = initRepoWithChanges(repo("hash"));
        RunEntity run = createRun(repo("hash"), baseSha);

        MvcResult result = mockMvc.perform(get("/api/runs/{runId}/file", run.getId())
                        .param("path", "README.md")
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
        String baseSha = initRepoWithChanges(repo("safety"));
        RunEntity run = createRun(repo("safety"), baseSha);

        mockMvc.perform(get("/api/runs/{runId}/file", run.getId())
                        .param("path", "../outside.txt")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isBadRequest());
    }

    @Test
    void workspaceNotReadyReturnsEmptyChangesAndTree() throws Exception {
        Path emptyDir = repo("not-ready");
        Files.createDirectories(emptyDir);
        RunEntity run = createRun(emptyDir, null);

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
        initRepoWithChanges(repo("fallback"));
        RunEntity run = createRun(repo("fallback"), null);

        mockMvc.perform(get("/api/runs/{runId}/changes", run.getId())
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.diff_base").value("head"))
                .andExpect(jsonPath("$.data.workspace_ready").value(true));
    }

    @Test
    void saveWritesFileAndReturnsNewHash() throws Exception {
        String baseSha = initRepoWithChanges(repo("save"));
        RunEntity run = createRunWithStatus(repo("save"), baseSha, RunStatus.WAITING_GATE);

        // Прочитать текущий hash README.md.
        MvcResult read = mockMvc.perform(get("/api/runs/{runId}/file", run.getId())
                        .param("path", "README.md")
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk()).andReturn();
        String baseHash = objectMapper.readTree(read.getResponse().getContentAsString())
                .path("data").path("hash").asText();

        String body = objectMapper.writeValueAsString(
                Map.of("content", "line1\nline2\nEDITED\n", "base_hash", baseHash));

        MvcResult saved = mockMvc.perform(put("/api/runs/{runId}/file", run.getId())
                        .param("path", "README.md")
                        .header("Authorization", "Bearer " + authToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hash").isNotEmpty())
                .andReturn();

        // Файл на диске действительно перезаписан.
        Assertions.assertEquals("line1\nline2\nEDITED\n",
                Files.readString(repo("save").resolve("README.md"), StandardCharsets.UTF_8));
        // Новый hash отличается от базового.
        String newHash = objectMapper.readTree(saved.getResponse().getContentAsString())
                .path("data").path("hash").asText();
        Assertions.assertNotEquals(baseHash, newHash);
    }

    @Test
    void saveRejectsTerminalRunWith403() throws Exception {
        String baseSha = initRepoWithChanges(repo("term"));
        RunEntity run = createRunWithStatus(repo("term"), baseSha, RunStatus.COMPLETED);
        String hash = currentHash(run.getId(), "README.md");
        putFile(run.getId(), "README.md", "x\n", hash).andExpect(status().isForbidden());
    }

    @Test
    void saveRejectsRunningRunWith409() throws Exception {
        String baseSha = initRepoWithChanges(repo("busy"));
        RunEntity run = createRunWithStatus(repo("busy"), baseSha, RunStatus.RUNNING);
        String hash = currentHash(run.getId(), "README.md");
        putFile(run.getId(), "README.md", "x\n", hash).andExpect(status().isConflict());
    }

    @Test
    void saveRejectsStaleHashWith409() throws Exception {
        String baseSha = initRepoWithChanges(repo("stale"));
        RunEntity run = createRunWithStatus(repo("stale"), baseSha, RunStatus.WAITING_GATE);
        putFile(run.getId(), "README.md", "x\n", "deadbeef").andExpect(status().isConflict());
    }

    @Test
    void saveRejectsPathTraversalWith400() throws Exception {
        String baseSha = initRepoWithChanges(repo("trav"));
        RunEntity run = createRunWithStatus(repo("trav"), baseSha, RunStatus.WAITING_GATE);
        putFile(run.getId(), "../../etc/passwd", "x\n", "any").andExpect(status().isBadRequest());
    }

    @Test
    void saveRejectsMissingFileWith404() throws Exception {
        String baseSha = initRepoWithChanges(repo("missing"));
        RunEntity run = createRunWithStatus(repo("missing"), baseSha, RunStatus.WAITING_GATE);
        putFile(run.getId(), "does/not/exist.txt", "x\n", "any").andExpect(status().isNotFound());
    }

    // --- helpers ---

    private Path repo(String name) {
        return tempDir.resolve(name);
    }

    /** Initializes a git repo with a committed baseline, then applies working-tree changes. */
    private String initRepoWithChanges(Path repo) throws Exception {
        Files.createDirectories(repo);
        runGit(repo, "init");
        runGit(repo, "config", "user.email", "code-editor-test@example.com");
        runGit(repo, "config", "user.name", "Code Editor Test");
        // Keep runtime metadata out of git, mirroring production bootstrap.
        Files.writeString(
                repo.resolve(".git/info/exclude"), "\n.hgsdlc/\n",
                StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND
        );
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

    private RunEntity createRun(Path workspaceRoot, String baseHeadSha) {
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .projectId(UUID.randomUUID())
                .targetBranch("main")
                .workBranch("codex/test")
                .flowCanonicalName("test-flow@1.0")
                .flowSnapshotJson("{}")
                .status(RunStatus.RUNNING)
                .currentNodeId("node-1")
                .featureRequest("editor test")
                .workspaceRoot(workspaceRoot.toAbsolutePath().toString())
                .baseHeadSha(baseHeadSha)
                .createdBy("test")
                .createdAt(Instant.now())
                .build();
        return runRepository.save(run);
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

    private RunEntity createRunWithStatus(Path workspaceRoot, String baseHeadSha, RunStatus status) {
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .projectId(UUID.randomUUID())
                .targetBranch("main")
                .workBranch("codex/test")
                .flowCanonicalName("test-flow@1.0")
                .flowSnapshotJson("{}")
                .status(status)
                .currentNodeId("node-1")
                .featureRequest("editor test")
                .workspaceRoot(workspaceRoot.toAbsolutePath().toString())
                .baseHeadSha(baseHeadSha)
                .createdBy("test")
                .createdAt(Instant.now())
                .build();
        return runRepository.save(run);
    }

    private String currentHash(UUID runId, String path) throws Exception {
        MvcResult r = mockMvc.perform(get("/api/runs/{runId}/file", runId)
                        .param("path", path).header("Authorization", "Bearer " + authToken))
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
                .param("path", path).header("Authorization", "Bearer " + authToken)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
