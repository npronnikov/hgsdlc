package ru.hgd.sdlc.runtime;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.annotation.DirtiesContext;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

/** Exercises real command execution and the public discussion/decision API, without an AI adapter. */
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
@Import(RuntimeIntegrationTestConfig.class)
class RunArtifactFeedbackAcceptanceTest extends RuntimeIntegrationTestBase {
    @org.springframework.beans.factory.annotation.Autowired
    private ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository artifacts;

    private String token;
    private Project project;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        String repoUrl = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), repoUrl);
        token = loginAsTestUser();
        project = createProject(repoUrl);
    }

    @ParameterizedTest
    @ValueSource(strings = {"human_approval", "human_input"})
    void explicitSelectedFeedbackReachesProducerAndHistoryRetainsOriginalAttempt(String gateKind) throws Exception {
        exercise(gateKind, false, true);
    }

    @ParameterizedTest
    @ValueSource(strings = {"human_approval", "human_input"})
    void mixedFeedbackReachesProjectOnlyTargetWithoutRegeneratingUpstreamDocument(String gateKind) throws Exception {
        exercise(gateKind, true, true);
    }

    @ParameterizedTest
    @ValueSource(strings = {"human_approval", "human_input"})
    void feedbackDoesNotChangeCommandInputWithoutExplicitTemplate(String gateKind) throws Exception {
        exercise(gateKind, false, false);
    }

    @ParameterizedTest
    @ValueSource(strings = {"human_approval", "human_input"})
    void selectedJsonFeedbackUpdatesOnlyItsTargetAndPreservesOtherJsonOutputs(String gateKind) throws Exception {
        String id = "json-feedback-" + gateKind.replace('_', '-');
        String original = "{\"kind\":\"human-form\",\"title\":\"Before\",\"fields\":[]}\n";
        String revised = "{\"kind\":\"human-form\",\"title\":\"After\",\"fields\":[]}\n";
        String sibling = "{\"kind\":\"human-form\",\"title\":\"Unchanged\",\"fields\":[]}\n";
        String yaml = flow(id, gateKind, false).replace("report.md", "questions.json")
                .replace("'original document'", "'" + original.strip() + "'")
                .replace("'revised document'", "'" + revised.strip() + "'");
        int declaration = yaml.indexOf("    produced_artifacts:\n");
        yaml = yaml.substring(0, declaration)
                + "      echo '" + sibling.strip() + "' > \"$current/qa-questions.json\"\n"
                + yaml.substring(declaration);
        int mutations = yaml.indexOf("    expected_mutations: []");
        yaml = yaml.substring(0, mutations) + """
                      - scope: run
                        path: qa-questions.json
                        required: true
                """ + yaml.substring(mutations);
        var published = createPublishedFlow(id, yaml, "produce");
        UUID runId = createRunViaApi(token, project.getId(), published.getCanonicalName(), "Refine JSON questionnaire");
        wakeOwnedRun(runId);
        var run = waitForRunStatus(runId, Duration.ofSeconds(20), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(20),
                gateKind.equals("human_input") ? GateStatus.AWAITING_INPUT : GateStatus.AWAITING_ASSIGNEE_DECISION);
        Path root = Path.of(run.getWorkspaceRoot());
        String path = ".hgsdlc/nodes/produce/attempt-1/questions.json";
        JsonNode selected = artifactComment(gate, path, original, "INCLUDE_ARTIFACT");
        reply(gate, selected.path("id").asText(), "INCLUDE_REPLY");
        JsonNode excluded = artifactComment(gate, path, original, "EXCLUDE_ARTIFACT");
        reply(gate, excluded.path("id").asText(), "EXCLUDE_REPLY");
        String feedback = path + "\n" + original + "INCLUDE_ARTIFACT\nINCLUDE_REPLY";
        postJson("/api/gates/" + gate.getId() + "/request-rework", Map.of(
                "expected_gate_version", gateInstanceRepository.findById(gate.getId()).orElseThrow().getResourceVersion(),
                "expected_discussion_version", discussionVersion(gate.getId()), "instruction", feedback,
                "review_comments_included", true, "keep_changes", true,
                "session_policy", "new_session", "reviewed_artifact_version_ids", List.of()));
        GateInstanceEntity next = waitForNewGate(runId, gate.getId());
        Path attemptTwo = root.resolve(".hgsdlc/nodes/produce/attempt-2");
        Assertions.assertEquals(feedback + "\n", Files.readString(attemptTwo.resolve("received-feedback.txt")));
        Assertions.assertEquals(revised, Files.readString(attemptTwo.resolve("questions.json")));
        Assertions.assertEquals("human-form", objectMapper.readTree(Files.readString(
                attemptTwo.resolve("questions.json"))).path("kind").asText());
        Assertions.assertEquals(sibling, Files.readString(attemptTwo.resolve("qa-questions.json")),
                "An unaffected JSON result must not be replaced by a report or forced to change");
        Assertions.assertEquals(original, Files.readString(root.resolve(path)), "Keep the historical source intact");
        Assertions.assertTrue(artifacts.findByRunIdOrderByCreatedAtDesc(runId).stream().anyMatch(version ->
                "produce".equals(version.getNodeId()) && "qa-questions".equals(version.getArtifactKey())
                        && version.getPath().contains("attempt-2")), "Record unchanged JSON for the current attempt");
        if (gateKind.equals("human_input")) {
            Assertions.assertEquals(revised, Files.readString(root.resolve(
                    ".hgsdlc/nodes/review/attempt-2/questions.json")), "Input receives a valid revised questionnaire");
        }
        JsonNode history = response(mockMvc.perform(get("/api/runtime/gates/{id}/review-comments", gate.getId())
                .header("Authorization", "Bearer " + token)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        Assertions.assertTrue(history.toString().contains("EXCLUDE_REPLY"));
        Assertions.assertNotEquals(gate.getId(), next.getId());
    }

    private void exercise(String gateKind, boolean projectOnly, boolean templateEnabled) throws Exception {
        String id = "artifact-feedback-" + gateKind.replace('_', '-') + (projectOnly ? "-mixed" : "-run");
        String yaml = flow(id, gateKind, projectOnly);
        if (!templateEnabled) yaml = yaml.replace("${(step[\"review\"].rework_instruction)!\"\"}", "");
        var flow = createPublishedFlow(id, yaml, "produce");
        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Review generated document");
        wakeOwnedRun(runId);
        var run = waitForRunStatus(runId, Duration.ofSeconds(20), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(20),
                (gateKind.equals("human_input") && !projectOnly) ? GateStatus.AWAITING_INPUT : GateStatus.AWAITING_ASSIGNEE_DECISION);
        if (projectOnly) {
            Assertions.assertEquals("approve-source", gate.getNodeId());
            postJson("/api/gates/" + gate.getId() + "/approve", Map.of(
                    "expected_gate_version", gate.getResourceVersion(), "comment", "Source approved",
                    "reviewed_artifact_version_ids", List.of()));
            gate = waitForNewGate(runId, gate.getId());
            Assertions.assertEquals("review", gate.getNodeId());
        }
        Path root = Path.of(run.getWorkspaceRoot());
        String artifactPath = ".hgsdlc/nodes/produce/attempt-1/report.md";
        String original = Files.readString(root.resolve(artifactPath));
        Assertions.assertEquals("original document\n", original);
        if (projectOnly) {
            JsonNode changes = response(mockMvc.perform(get("/api/gates/{id}/changes", gate.getId())
                    .header("Authorization", "Bearer " + token)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString());
            Assertions.assertTrue(changes.path("run_scope_changes").toString().contains("nodes/produce/attempt-1/report.md"),
                    "Include the earlier approved source");
            Assertions.assertFalse(changes.toString().contains("unrelated.md"), "Do not expose the whole old attempt");
            mockMvc.perform(get("/api/gates/{id}/diff", gate.getId())
                    .param("path", ".hgsdlc/nodes/produce/attempt-1/unrelated.md")
                    .header("Authorization", "Bearer " + token)).andExpect(status().isNotFound());
            JsonNode source = response(mockMvc.perform(get("/api/gates/{id}/diff", gate.getId())
                    .param("path", artifactPath).header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            Assertions.assertEquals(original, source.path("modified_content").asText());
            Assertions.assertEquals(artifactPath, source.path("artifact_context").path("workspace_path").asText());
        }
        JsonNode selected = artifactComment(gate, artifactPath, original, "INCLUDE_ARTIFACT");
        reply(gate, selected.path("id").asText(), "INCLUDE_REPLY");
        JsonNode excluded = artifactComment(gate, artifactPath, original, "EXCLUDE_ARTIFACT");
        reply(gate, excluded.path("id").asText(), "EXCLUDE_REPLY");
        String feedback = "INCLUDE_ARTIFACT\nINCLUDE_REPLY";
        if (projectOnly) {
            JsonNode diff = response(mockMvc.perform(get("/api/gates/{id}/diff", gate.getId())
                    .param("path", "main/docs/implementation.md").header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            Map<String, Object> context = new java.util.HashMap<>();
            for (String key : List.of("repository_alias", "file_path", "base_sha", "head_sha")) {
                context.put(key, diff.path(key).asText());
            }
            context.put("diff_side", "HEAD");
            context.put("range", range("project original"));
            context.put("selected_text", "project original");
            context.put("body", "INCLUDE_PROJECT");
            context.put("client_request_id", UUID.randomUUID().toString());
            contextComment(gate, context);
            context.put("body", "EXCLUDE_PROJECT");
            context.put("client_request_id", UUID.randomUUID().toString());
            JsonNode excludedProject = contextComment(gate, context);
            reply(gate, excludedProject.path("id").asText(), "EXCLUDE_PROJECT_REPLY");
            feedback += "\nINCLUDE_PROJECT";
        }
        postJson("/api/gates/" + gate.getId() + "/request-rework", Map.of(
                "expected_gate_version", gateInstanceRepository.findById(gate.getId()).orElseThrow().getResourceVersion(),
                "expected_discussion_version", discussionVersion(gate.getId()), "comment", "Selected feedback",
                "instruction", feedback, "review_comments_included", true, "keep_changes", true,
                "session_policy", "new_session", "reviewed_artifact_version_ids", List.of()));
        GateInstanceEntity second = waitForNewGate(runId, gate.getId());
        String target = projectOnly ? "implement" : "produce";
        Path attemptTwo = root.resolve(".hgsdlc/nodes/" + target + "/attempt-2");
        String received = Files.readString(attemptTwo.resolve("received-feedback.txt"));
        Assertions.assertEquals(templateEnabled ? feedback + "\n" : "\n", received,
                "Only an explicit template delivers selected feedback to actual command input");
        Assertions.assertFalse(received.contains("EXCLUDE_"));
        Assertions.assertEquals(original, Files.readString(root.resolve(artifactPath)));
        if (projectOnly) {
            Assertions.assertEquals("project revised\n", Files.readString(root.resolve("main/docs/implementation.md")));
            Assertions.assertFalse(Files.exists(root.resolve(".hgsdlc/nodes/produce/attempt-2")),
                    "A project-only rework must not rerun the document producer");
        } else {
            String regenerated = Files.readString(attemptTwo.resolve("report.md"));
            if (templateEnabled) {
                Assertions.assertEquals("revised document\n", regenerated);
            } else {
                Assertions.assertEquals(original, regenerated,
                        "Without feedback in command input, preserve the actual output instead of fabricating a report");
            }
            Assertions.assertTrue(artifacts.findByRunIdOrderByCreatedAtDesc(runId).stream()
                    .anyMatch(version -> "produce".equals(version.getNodeId())
                            && "report".equals(version.getArtifactKey()) && version.getPath().contains("attempt-2")),
                    "Published artifact metadata must identify the regenerated attempt");
        }
        JsonNode history = response(mockMvc.perform(get("/api/runtime/gates/{id}/review-comments", gate.getId())
                .header("Authorization", "Bearer " + token)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        Assertions.assertTrue(history.toString().contains("EXCLUDE_REPLY"), "Exclusion must preserve discussion history");
        Assertions.assertTrue(history.toString().contains("original document"));
        Assertions.assertTrue(history.toString().contains("attempt-1/report.md"));
        JsonNode fresh = response(mockMvc.perform(get("/api/runtime/gates/{id}/review-comments", second.getId())
                .header("Authorization", "Bearer " + token)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        Assertions.assertEquals(0, fresh.size(), "Rework must not copy old roots to the new gate");
    }

    private JsonNode artifactComment(GateInstanceEntity gate, String path, String content, String body) throws Exception {
        String selectedText = content.stripTrailing();
        return contextComment(gate, Map.of(
                "artifact_context", Map.of("workspace_path", path, "content_sha256",
                        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(java.nio.charset.StandardCharsets.UTF_8)))),
                "range", range(selectedText), "selected_text", selectedText,
                "body", body, "client_request_id", UUID.randomUUID().toString()));
    }

    private JsonNode contextComment(GateInstanceEntity gate, Map<String, Object> context) throws Exception {
        var body = new java.util.LinkedHashMap<>(context);
        var confirmation = postJson("/api/runtime/gates/" + gate.getId() + "/review-comments/context", body);
        String signature = confirmation.path("context_signature").asText();
        Assertions.assertFalse(signature.isBlank());
        body.put("context_signature", signature);
        return postJson("/api/runtime/gates/" + gate.getId() + "/review-comments", body);
    }

    private String discussionVersion(UUID gateId) throws Exception {
        var response = mockMvc.perform(get("/api/runtime/gates/{id}/review-comments", gateId)
                        .header("X-Include-Discussion-Version", "true").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String version = response(response).path("discussion_version").asText();
        Assertions.assertTrue(version.matches("[0-9a-f]{64}"));
        return version;
    }

    private Map<String, Integer> range(String selected) {
        return Map.of("start_line", 1, "start_column", 1, "end_line", 1, "end_column", selected.length() + 1);
    }

    private void reply(GateInstanceEntity gate, String root, String body) throws Exception {
        postJson("/api/runtime/gates/" + gate.getId() + "/review-comments/" + root + "/replies",
                Map.of("body", body, "client_request_id", UUID.randomUUID().toString()));
    }

    private JsonNode postJson(String path, Object body) throws Exception {
        return response(mockMvc.perform(post(path).header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", body instanceof Map<?, ?> map && map.containsKey("client_request_id")
                        ? map.get("client_request_id").toString() : UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)))
                .andExpect(path.startsWith("/api/gates/") ? status().isAccepted() : status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private JsonNode response(String json) throws Exception {
        JsonNode node = objectMapper.readTree(json);
        return node.has("data") ? node.path("data") : node;
    }

    private GateInstanceEntity waitForNewGate(UUID runId, UUID old) throws Exception {
        wakeOwnedRun(runId);
        Instant deadline = Instant.now().plusSeconds(20);
        while (Instant.now().isBefore(deadline)) {
            var next = gateInstanceRepository.findByRunIdOrderByOpenedAtDesc(runId).stream()
                    .filter(g -> !g.getId().equals(old) && (g.getStatus() == GateStatus.AWAITING_ASSIGNEE_DECISION || g.getStatus() == GateStatus.AWAITING_INPUT)).findFirst();
            if (next.isPresent()) return next.get();
            Thread.sleep(100);
        }
        throw new AssertionError("No new gate after feedback: " + runRepository.findById(runId));
    }

    private String flow(String id, String kind, boolean projectOnly) {
        String feedbackScript = """
                      current=$(ls -d .hgsdlc/nodes/TARGET/attempt-* | sort | tail -n 1)
                      cat > "$current/received-feedback.txt" <<'FEEDBACK'
                      ${(step["review"].rework_instruction)!""}
                      FEEDBACK
                      if grep -q INCLUDE_ARTIFACT "$current/received-feedback.txt"; then
                        UPDATE
                      else
                        INITIAL
                      fi
                """.replace("TARGET", projectOnly ? "implement" : "produce")
                .replace("UPDATE", projectOnly ? "echo 'project revised' > main/docs/implementation.md" : "echo 'revised document' > \"$current/report.md\"")
                .replace("INITIAL", projectOnly ? "echo 'project original' > main/docs/implementation.md" : "echo 'original document' > \"$current/report.md\"");
        String producerScript = projectOnly ? """
                      mkdir -p main/docs
                      echo 'original document' > .hgsdlc/nodes/produce/attempt-1/report.md
                      echo 'unrelated old document' > .hgsdlc/nodes/produce/attempt-1/unrelated.md
                """ : feedbackScript;
        String implement = projectOnly ? """
                  - id: implement
                    title: Implement
                    type: command
                    checkpoint_before_run: false
                    execution_context:
                      - type: artifact_ref
                        node_id: produce
                        scope: run
                        path: report.md
                        required: true
                        transfer_mode: by_ref
                    instruction: |
                %s
                    produced_artifacts:
                      - scope: project
                        path: docs/implementation.md
                        required: true
                    expected_mutations: []
                    on_success:
                      transition: review
                    on_failure:
                      transition: fail
                """.formatted(feedbackScript) : "";
        if (projectOnly && kind.equals("human_input")) {
            implement = implement.replace("transition: review", "transition: prepare-input") + """
                  - id: prepare-input
                    title: Prepare editable input helper
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      current=$(ls -d .hgsdlc/nodes/prepare-input/attempt-* | sort | tail -n 1)
                      echo 'editable helper' > "$current/input.md"
                    produced_artifacts:
                      - scope: run
                        path: input.md
                        required: true
                    expected_mutations: []
                    on_success:
                      transition: review
                """;
        }
        String policy = kind.equals("human_input") ? "allowed_roles: [TEAM_MEMBER]" : "assignee: TEAM_MEMBER";
        String yaml = """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Artifact feedback acceptance
                status: published
                start_node_id: produce
                failure_node_id: fail
                fail_on_missing_declared_output: true
                nodes:
                  - id: produce
                    title: Produce document
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                %s
                    produced_artifacts:
                      - scope: run
                        path: report.md
                        required: true
                    expected_mutations: []
                    on_success:
                      transition: %s
                    on_failure:
                      transition: fail
                %s
                  - id: review
                    title: Review
                    type: %s
                    execution_context: []
                    instruction: Review document
                    produced_artifacts: []
                    expected_mutations: []
                    %s:
                      transition: done
                    on_rework:
                      transition: %s
                    %s
                  - id: done
                    title: Done
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                  - id: fail
                    title: Fail
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(id, id, producerScript, projectOnly ? "approve-source" : "review", implement,
                        kind, kind.equals("human_input") ? "on_submit" : "on_approve",
                        projectOnly ? "implement" : "produce", policy);
        if (kind.equals("human_input")) {
            yaml = yaml.replace("type: human_input\n    execution_context: []", """
                    type: human_input
                        execution_context:
                          - type: artifact_ref
                            node_id: produce
                            scope: run
                            path: report.md
                            required: true
                            modifiable: true
                            transfer_mode: by_ref""");
            yaml = yaml.replace("instruction: Review document\n    produced_artifacts: []", """
                    instruction: Review document
                        produced_artifacts:
                          - scope: run
                            path: report.md
                            required: true""");
        }
        if (projectOnly && kind.equals("human_input")) {
            // Human input requires an editable run artifact from its immediate predecessor.
            // The actual on_rework target remains project-only; this helper does not regenerate the report.
            int reviewStart = yaml.indexOf("  - id: review\n");
            yaml = yaml.substring(0, reviewStart) + yaml.substring(reviewStart)
                    .replace("node_id: produce", "node_id: prepare-input").replace("path: report.md", "path: input.md");
        }
        if (projectOnly) {
            yaml = yaml.replace("  - id: implement\n", """
                      - id: approve-source
                        title: Approve source
                        type: human_approval
                        assignee: TEAM_MEMBER
                        execution_context: []
                        produced_artifacts: []
                        expected_mutations: []
                        on_approve:
                          transition: implement
                        on_rework:
                          transition: produce
                      - id: implement
                    """);
        }
        return yaml.replace("    on_failure:\n      transition: fail\n", "");
    }
}
