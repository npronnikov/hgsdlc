package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyCommandUseCase;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ExternalGateReviewTest extends GateReviewHttpFixture {
    @Autowired ApiKeyCommandUseCase keys;

    private String assignee;
    private String reviewer;
    private String analyst;
    private String otherReviewer;
    private String system;
    private User qa;

    @BeforeEach
    void issueKeys() {
        qa = createTeamUser("reviewer-" + UUID.randomUUID(), "test", TeamRole.QA, teamId);
        assignee = key(po);
        reviewer = key(qa);
        analyst = key(createTeamUser("analyst-" + UUID.randomUUID(), "test", TeamRole.SA, teamId));
        otherReviewer = key(createTeamUser("qa-" + UUID.randomUUID(), "test", TeamRole.QA, teamId));
        system = issue(ApiKeyActor.system(), run.getProjectId());
    }

    private String key(User user) {
        return issue(new ApiKeyActor(ApiKeyActor.Type.USER, user.getId()), run.getProjectId());
    }

    private String issue(ApiKeyActor actor, UUID projectId) {
        return keys.createApiKey("review", Instant.now().plusSeconds(600), Set.of(projectId.toString()),
                "issuer", actor).plaintext();
    }

    private JsonNode send(String actor, String path, UUID id, Object body, int expected) throws Exception {
        var response = mockMvc.perform(post("/api/external/v1/gates/{id}/" + path, gate.getId())
                        .header("Authorization", "ApiKey " + actor).header("Idempotency-Key", id)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsBytes(body)))
                .andExpect(status().is(expected)).andReturn().getResponse();
        return objectMapper.readTree(response.getContentAsByteArray()).path("data");
    }

    private JsonNode discussion(String actor, int expected) throws Exception {
        return nextPage(actor, null, expected);
    }

    private void start() throws Exception {
        var body = Map.of("expected_gate_version", gate.getResourceVersion(), "initial_verdict", "APPROVE");
        var key = UUID.randomUUID();
        send(system, "start-review", key, body, 403);
        send(reviewer, "start-review", key, body, 403);
        var first = send(assignee, "start-review", key, body, 200);
        assertThat(first.path("phase").textValue()).isEqualTo("REVIEW_IN_PROGRESS");
        assertThat(send(assignee, "start-review", key, body, 200)).isEqualTo(first);
    }

    private Map<String, Object> selection(String sha) {
        return new LinkedHashMap<>(Map.of("repository_alias", "main", "file_path", "README.md", "diff_side", "HEAD",
                "base_sha", sha, "head_sha", sha, "range", Map.of("start_line", 1, "start_column", 1,
                        "end_line", 1, "end_column", 9), "selected_text", "reviewed", "body", "Please clarify",
                "reviewer_role", "QA", "expected_slot_version", 0));
    }

    @Test
    void commentsAndDecisionsUseScopedReceiptsAndTheActualReviewerSlot() throws Exception {
        var sha = prepareGit();
        start();
        var body = selection(sha);
        var id = UUID.randomUUID();
        var forged = new LinkedHashMap<>(body);
        forged.put("context_signature", "forged");
        send(reviewer, "review-comments", id, forged, 400);
        forged.remove("context_signature");
        forged.put("selected_text", "Ж".repeat(4097));
        send(reviewer, "review-comments", id, forged, 400);
        send(system, "review-comments", id, body, 403);
        send(reviewer, "review-comments", id, Map.of("expected_slot_version", 1, "body", "outdated"), 409);
        var written = send(reviewer, "review-comments", id, body, 200);
        assertThat(written.path("selected_text").asText()).isEqualTo("reviewed");
        assertThat(written.path("repository_alias").asText()).isEqualTo("main");
        assertThat(written.at("/range/end_column").intValue()).isEqualTo(9);
        assertThat(written.toString()).doesNotContain("client_request_id", "context_signature");
        assertThat(send(reviewer, "review-comments", id, body, 200)).isEqualTo(written);
        var discussion = discussion(assignee, 200);
        assertThat(discussion.path("discussion_version").asText()).isNotBlank();
        assertThat(discussion.path("threads").size()).isEqualTo(1);
        assertThat(discussion.at("/threads/0/id")).isEqualTo(written.path("id"));
        assertThat(discussion.path("next_cursor").isNull()).isTrue();
        body.put("body", "changed");
        send(reviewer, "review-comments", id, body, 409);

        var vote = Map.of("expected_cycle_version", 0, "verdict", "APPROVE");
        var request = UUID.randomUUID();
        send(system, "review-decision", request, vote, 403);
        send(reviewer, "review-decision", request, Map.of("reviewer_role", "SA", "expected_cycle_version", 0,
                "verdict", "APPROVE"), 403);
        var accepted = send(reviewer, "review-decision", request, vote, 200);
        assertThat(accepted.path("cycle_version").longValue()).isPositive();
        assertThat(accepted.path("phase").asText()).isEqualTo("REVIEW_IN_PROGRESS");
        assertThat(send(reviewer, "review-decision", request, vote, 200)).isEqualTo(accepted);
        var cycle = cycles.findByGateId(gate.getId()).orElseThrow();
        assertThat(cycle.getResourceVersion()).isEqualTo(accepted.path("cycle_version").longValue());
        assertThat(slots.findByCycleId(cycle.getId())).anySatisfy(slot -> {
            assertThat(slot.getReviewerRole()).isEqualTo(TeamRole.QA);
            assertThat(slot.getReviewerUserId()).isEqualTo(qa.getId());
        });
        assertThat(gateInstanceRepository.findById(gate.getId()).orElseThrow().getStatus())
                .isEqualTo(GateStatus.REVIEW_IN_PROGRESS);
        send(analyst, "review-decision", UUID.randomUUID(), vote, 409);
        send(otherReviewer, "review-decision", UUID.randomUUID(), Map.of("expected_cycle_version", cycle.getResourceVersion(),
                "verdict", "APPROVE", "reviewer_role", "QA"), 403);
        var finalVote = Map.of("expected_cycle_version", cycle.getResourceVersion(), "reviewer_role", "SA", "verdict", "APPROVE");
        var finalKey = UUID.randomUUID();
        var receipt = send(analyst, "review-decision", finalKey, finalVote, 202);
        assertThat(receipt.path("accepted").booleanValue()).isTrue();
        assertThat(send(analyst, "review-decision", finalKey, finalVote, 202)).isEqualTo(receipt);
        assertThat(slots.findByCycleId(cycle.getId())).hasSize(2).allMatch(slot -> slot.getReviewerUserId() != null);
    }

    @Test
    void personalReviewAssignmentCannotBeTakenByAnotherKeyWithTheSameRole() throws Exception {
        start();
        var cycle = cycles.findByGateId(gate.getId()).orElseThrow();
        var slot = slots.findByCycleId(cycle.getId()).stream()
                .filter(row -> row.getReviewerRole() == TeamRole.QA).findFirst().orElseThrow();
        slot.setReviewerUserId(qa.getId());
        slot.setReviewerUsername(qa.getUsername());
        slot = slots.save(slot);
        var note = Map.of("expected_slot_version", slot.getResourceVersion(), "reviewer_role", "QA", "body", "Assigned");
        send(otherReviewer, "review-comments", UUID.randomUUID(), note, 403);
        var decision = Map.of("expected_cycle_version", cycle.getResourceVersion(), "verdict", "APPROVE", "reviewer_role", "QA");
        send(otherReviewer, "review-decision", UUID.randomUUID(), decision, 403);
        assertThat(discussion(assignee, 200).path("threads").size()).isZero();
        send(reviewer, "review-comments", UUID.randomUUID(), note, 200);
        send(reviewer, "review-decision", UUID.randomUUID(), decision, 200);
        assertThat(discussion(assignee, 200).path("threads").size()).isEqualTo(1);
    }

    @Test
    void discussionBindsPaginationToTheActorAndVersionAndLimitsTextInUtf8() throws Exception {
        start();
        var key = UUID.randomUUID();
        var message = new LinkedHashMap<String, Object>();
        message.put("expected_slot_version", 0);
        message.put("body", "Ж".repeat(8193));
        send(reviewer, "review-comments", key, message, 400);
        message.put("body", "partial");
        message.put("file_path", "README.md");
        send(reviewer, "review-comments", key, message, 400);
        message.remove("file_path");
        message.put("body", "first");
        var first = send(reviewer, "review-comments", key, message, 200);
        message.put("body", "second");
        var second = send(reviewer, "review-comments", UUID.randomUUID(), message, 200);
        var page = discussion(assignee, 200);
        assertThat(page.at("/threads/0/id")).isEqualTo(first.path("id"));
        var cursor = page.path("next_cursor").asText();
        assertThat(cursor).isNotBlank();
        var next = nextPage(assignee, cursor, 200);
        assertThat(next.path("discussion_version")).isEqualTo(page.path("discussion_version"));
        assertThat(next.at("/threads/0/id")).isEqualTo(second.path("id"));
        nextPage(reviewer, cursor, 400);
        send(assignee, "review-comments", UUID.randomUUID(), Map.of("body", "new discussion version"), 200);
        nextPage(assignee, cursor, 400);
    }

    private JsonNode nextPage(String actor, String cursor, int expected) throws Exception {
        var request = get("/api/external/v1/gates/{id}/review-comments", gate.getId())
                .header("Authorization", "ApiKey " + actor).param("limit", "1");
        if (cursor != null) request.param("cursor", cursor);
        var result = mockMvc.perform(request)
                .andExpect(status().is(expected)).andReturn().getResponse();
        return objectMapper.readTree(result.getContentAsByteArray()).path("data");
    }

    @Test
    void staleTextAndMovedHeadReturnConflictAndCannotAttachToAnotherFile() throws Exception {
        var sha = prepareGit();
        start();
        var root = Path.of(run.getWorkspaceRoot()).resolve("main");
        var first = selection(sha);
        Files.writeString(root.resolve("README.md"), "different change\n");
        send(reviewer, "review-comments", UUID.randomUUID(), first, 409);
        Files.writeString(root.resolve("README.md"), "reviewed change\n");
        git(root, "commit", "--allow-empty", "-m", "head changed");
        send(reviewer, "review-comments", UUID.randomUUID(), first, 409);
        assertThat(discussion(assignee, 200).path("threads").size()).isZero();
    }

    @Test
    void rejectsForgedVotersAndForeignReadersBeforeMutation() throws Exception {
        start();
        for (String field : Set.of("claimed_actor", "actor", "keep_changes", "session_policy", "client_request_id")) {
            send(reviewer, "review-decision", UUID.randomUUID(), Map.of(
                    "expected_cycle_version", 0, "reviewer_role", "QA", "verdict", "APPROVE", field, "other"), 400);
        }
        var foreignId = createProject("https://example.invalid/foreign.git", teamId).getId();
        discussion(issue(new ApiKeyActor(ApiKeyActor.Type.USER, qa.getId()), foreignId), 404);
        discussion(system, 403);
        assertThat(cycles.findByGateId(gate.getId()).orElseThrow().getResourceVersion()).isZero();
        assertThat(discussion(reviewer, 200).path("threads").size()).isZero();
    }
}
