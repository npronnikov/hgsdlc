package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.adapters.persistence.execution.events.RunReadState;
import ru.hgd.sdlc.application.auth.command.DeleteUserCommand;
import ru.hgd.sdlc.application.auth.command.UpdateUserCommand;
import ru.hgd.sdlc.application.auth.port.in.UserManagementCommandUseCase;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCommentRepository;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateReviewCommentEntity;
import ru.hgd.sdlc.domain.execution.GateReviewReplyEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.team.TeamStatus;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class GateReadMetadataInvalidationTest extends GateReviewDecisionTestBase {
    @Autowired UserManagementCommandUseCase users;
    @Autowired GateReviewCommentRepository comments;
    @Autowired GateReviewQueryService query;
    @Autowired PlatformTransactionManager transactions;

    @Test
    void participantLabelsAndCandidateMembershipInvalidateOnlyAffectedActiveGatesAfterCommit() {
        var foreignTeam = createTeam("metadata-foreign");
        var unrelatedTeam = createTeam("metadata-unrelated");
        UUID terminalRun = fixtureGate(run.getProjectId(), RunStatus.COMPLETED, GateStatus.APPROVED);
        UUID unrelatedRun = fixtureGate(createProject("https://git.invalid/unrelated", unrelatedTeam.getId()).getId(),
                RunStatus.WAITING_GATE, GateStatus.AWAITING_ASSIGNEE_DECISION);
        long terminalRevision = revision(terminalRun);
        long unrelatedRevision = revision(unrelatedRun);

        User rootAuthor = createTeamUser("author-" + UUID.randomUUID(), "test-password", TeamRole.DEV, foreignTeam.getId());
        User replyAuthor = createTeamUser("reply-" + UUID.randomUUID(), "test-password", TeamRole.QA, foreignTeam.getId());
        var root = comments.save(GateReviewCommentEntity.builder().id(UUID.randomUUID()).gateId(gate.getId())
                .authorUserId(rootAuthor.getId()).authorUsername(rootAuthor.getUsername()).authorRole("DEV")
                .body("saved question").createdAt(Instant.now()).clientRequestId(UUID.randomUUID()).build());
        comments.saveReply(GateReviewReplyEntity.builder().id(UUID.randomUUID()).gateId(gate.getId()).rootCommentId(root.getId())
                .authorUserId(replyAuthor.getId()).authorUsername(replyAuthor.getUsername()).authorRole("QA")
                .body("saved reply").createdAt(Instant.now()).clientRequestId(UUID.randomUUID()).build());

        long previous = revision(run.getId());
        rename(rootAuthor, "Former teammate");
        assertGateAdvance(previous++);
        rename(replyAuthor, "Former reviewer");
        assertGateAdvance(previous++);
        var discussion = query.listComments(gate.getId(), assignee).getFirst();
        assertThat(discussion.id()).isEqualTo(root.getId());
        assertThat(discussion.authorDisplayName()).isEqualTo("Former teammate");
        assertThat(discussion.replies().getFirst().authorDisplayName()).isEqualTo("Former reviewer");

        // Candidate creation, a changed role, enable/disable, movement to another team and deletion.
        User candidate = createTeamUser("candidate-" + UUID.randomUUID(), "test-password", TeamRole.QA, teamId);
        assertGateAdvance(previous++);
        assertThat(query.getReview(gate.getId(), assignee).roleCandidates()).anyMatch(value -> value.userId().equals(candidate.getId()));
        users.updateUser(new UpdateUserCommand(candidate.getId(), "admin", null, null, null, TeamRole.SA, teamId, null,null));
        assertGateAdvance(previous++);
        users.updateUser(new UpdateUserCommand(candidate.getId(), "admin", null, null, null, null, null, false,null));
        assertGateAdvance(previous++);
        assertThat(query.getReview(gate.getId(), assignee).roleCandidates()).noneMatch(value -> value.userId().equals(candidate.getId()));
        users.updateUser(new UpdateUserCommand(candidate.getId(), "admin", null, null, null, null, null, true,null));
        assertGateAdvance(previous++);
        users.updateUser(new UpdateUserCommand(candidate.getId(), "admin", null, null, null, TeamRole.SA, foreignTeam.getId(), null,null));
        assertGateAdvance(previous++);
        users.updateUser(new UpdateUserCommand(candidate.getId(), "admin", null, null, null, TeamRole.SA, teamId, null,null));
        assertGateAdvance(previous++);
        users.deleteUser(new DeleteUserCommand(candidate.getId(), "admin"));
        assertGateAdvance(previous++);

        rename(rootAuthor, "Former teammate");
        assertThat(revision(run.getId())).isEqualTo(previous);
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            rename(rootAuthor, "Rolled back name");
            status.setRollbackOnly();
        });
        assertThat(revision(run.getId())).isEqualTo(previous);
        assertThat(userRepository.findById(rootAuthor.getId()).orElseThrow().getDisplayName()).isEqualTo("Former teammate");

        var team = teamRepository.findById(teamId).orElseThrow();
        team.setStatus(TeamStatus.ARCHIVED);
        teamRepository.save(team);
        assertGateAdvance(previous++);
        var project = projectRepository.findById(run.getProjectId()).orElseThrow();
        project.setTeamId(foreignTeam.getId());
        projectRepository.save(project);
        assertGateAdvance(previous);
        assertThat(revision(terminalRun)).isEqualTo(terminalRevision);
        assertThat(revision(unrelatedRun)).isEqualTo(unrelatedRevision);
    }

    private void rename(User user, String name) {
        users.updateUser(new UpdateUserCommand(user.getId(), "admin", name, null, null, null, null, null,null));
    }

    private UUID fixtureGate(UUID projectId, RunStatus runStatus, GateStatus gateStatus) {
        UUID runId = UUID.randomUUID();
        persistOwnedRunFixture(RunEntity.builder().id(runId).projectId(projectId).targetBranch("main")
                .flowCanonicalName("test/review").flowSnapshotJson("{}").status(runStatus).currentNodeId("approval")
                .featureRequest("metadata test").createdBy("test").createdAt(Instant.now()).build());
        gateInstanceRepository.save(GateInstanceEntity.builder().id(UUID.randomUUID()).runId(runId)
                .nodeExecutionId(UUID.randomUUID()).nodeId("approval").gateKind(GateKind.HUMAN_APPROVAL)
                .status(gateStatus).assigneeRole("DEV").openedAt(Instant.now()).build());
        return runId;
    }

    private long revision(UUID runId) {
        return jdbcTemplate.queryForObject("SELECT revision FROM run_read_revisions WHERE run_id = ?", Long.class, runId);
    }

    private void assertGateAdvance(long previous) {
        long actual = revision(run.getId());
        assertThat(actual).isEqualTo(previous + 1);
        String json = jdbcTemplate.queryForObject("SELECT read_state_json FROM run_read_revisions WHERE run_id = ?",
                String.class, run.getId());
        assertThat(RunReadState.read(run.getId(), actual, json).orElseThrow().sectionRevisions()).containsEntry("gate", actual);
    }
}
