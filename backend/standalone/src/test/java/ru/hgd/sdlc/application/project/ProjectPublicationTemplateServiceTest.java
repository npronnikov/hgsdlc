package ru.hgd.sdlc.application.project;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import ru.hgd.sdlc.application.execution.service.InstructionTemplateRenderer;
import ru.hgd.sdlc.application.project.port.out.ProjectPublicationTemplatesRepository;
import ru.hgd.sdlc.application.project.result.ProjectPublicationTemplatesResult;
import ru.hgd.sdlc.domain.project.ProjectPublicationTemplates;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ProjectPublicationTemplateServiceTest {
    @TempDir Path root;
    private final FakeRepository repository = new FakeRepository();
    private final UUID projectId = UUID.randomUUID();

    @Test
    void takeoverDefaultIsPackagedAsResource() {
        assertTrue(new ClassPathResource("runtime/takeover-snapshot-commit-message-template.md").exists());
    }

    @Test
    void failureSnapshotTemplateUsesPackagedDefaultAndStoresProjectOverride() {
        ProjectPublicationTemplateService service = service();
        String packaged = service.getTemplates(projectId).failureSnapshotCommitMessageTemplate();
        assertTrue(packaged.contains("${run.id}"));
        assertTrue(service.getTemplates(projectId).failureSnapshotCommitMessageIsDefault());

        ProjectPublicationTemplatesResult stored = service.updateTemplates(projectId, command("custom"));
        assertEquals("custom failure", stored.failureSnapshotCommitMessageTemplate());
        assertFalse(stored.failureSnapshotCommitMessageIsDefault());
        assertEquals("custom failure", repository.rows.get(projectId).getFailureSnapshotCommitMessage());
        assertEquals(packaged, service.resetTemplates(projectId).failureSnapshotCommitMessageTemplate());
    }

    @Test
    void existingProjectOverrideWithoutFailureTemplateUsesCurrentPackagedDefault() {
        ProjectPublicationTemplateService service = service();
        String packaged = service.getTemplates(projectId).failureSnapshotCommitMessageTemplate();
        service.updateTemplates(projectId, command("existing"));
        repository.rows.get(projectId).setFailureSnapshotCommitMessage(null);

        ProjectPublicationTemplatesResult result = service.getTemplates(projectId);

        assertEquals("existing commit", result.publishCommitMessageTemplate());
        assertEquals(packaged, result.failureSnapshotCommitMessageTemplate());
        assertTrue(result.failureSnapshotCommitMessageIsDefault());
    }

    @Test
    void takeoverDefaultRendersExistingMessageWithOptionalTrailers() {
        String template = service().getTemplates(projectId).takeoverSnapshotCommitMessageTemplate();
        InstructionTemplateRenderer renderer = new InstructionTemplateRenderer();
        Map<String, Object> context = Map.of(
                "run", Map.of("id", "run-1"),
                "gate", Map.of("id", "gate-1"),
                "takeover", Map.of("username", "alice", "comment", "Fix tests")
        );
        assertEquals("hgdlc(takeover): handoff snapshot gate=gate-1 run=run-1\n\n"
                        + "Takeover-Started-By: alice\nTakeover-Comment: Fix tests",
                renderer.renderTemplate("takeover", template, context).trim());
        assertEquals("hgdlc(takeover): handoff snapshot gate=gate-1 run=run-1",
                renderer.renderTemplate("takeover", template, Map.of(
                        "run", Map.of("id", "run-1"),
                        "gate", Map.of("id", "gate-1"),
                        "takeover", Map.of()
                )).trim());
        assertEquals("hgdlc(takeover): handoff snapshot gate=gate-1 run=run-1\n\n"
                        + "Takeover-Started-By: alice",
                renderer.renderTemplate("takeover", template, Map.of(
                        "run", Map.of("id", "run-1"),
                        "gate", Map.of("id", "gate-1"),
                        "takeover", Map.of("username", "alice")
                )).trim());
        assertEquals("hgdlc(takeover): handoff snapshot gate=gate-1 run=run-1\n\n"
                        + "Takeover-Comment: Fix tests",
                renderer.renderTemplate("takeover", template, Map.of(
                        "run", Map.of("id", "run-1"),
                        "gate", Map.of("id", "gate-1"),
                        "takeover", Map.of("comment", "Fix tests")
                )).trim());
    }

    @Test
    void noRowUsesAllPackagedDefaultsEvenWhenLegacyFilesExist() throws Exception {
        Path legacy = root.resolve(".hgsdlc/project-settings/" + projectId + "/publication-templates/publish-commit-message.md");
        Files.createDirectories(legacy.getParent());
        Files.writeString(legacy, "old override");
        ProjectPublicationTemplatesResult result = service().getTemplates(projectId);
        assertTrue(result.publishCommitMessageIsDefault());
        assertTrue(result.publishPrTitleIsDefault());
        assertTrue(result.publishPrBodyIsDefault());
        assertTrue(result.humanApprovalCommitMessageIsDefault());
        assertTrue(result.takeoverSnapshotCommitMessageIsDefault());
        assertTrue(result.publishCommitMessageTemplate().contains("${run.id}"));
        try (var stream = new ClassPathResource("runtime/takeover-snapshot-commit-message-template.md").getInputStream()) {
            assertEquals(new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8),
                    result.takeoverSnapshotCommitMessageTemplate());
        }
        assertEquals("old override", Files.readString(legacy));
        assertEquals(1, repository.reads);
    }

    @Test
    void savesAndUpdatesOneCompleteSetWithTimestamps() {
        ProjectPublicationTemplateService service = service();
        ProjectPublicationTemplatesResult first = service.updateTemplates(projectId, command("first"));
        ProjectPublicationTemplates row = repository.rows.get(projectId);
        Instant created = row.getCreatedAt();
        assertEquals("first commit", first.publishCommitMessageTemplate());
        assertFalse(first.publishCommitMessageIsDefault());
        assertFalse(first.publishPrTitleIsDefault());
        assertFalse(first.publishPrBodyIsDefault());
        assertFalse(first.humanApprovalCommitMessageIsDefault());
        assertFalse(first.takeoverSnapshotCommitMessageIsDefault());
        assertEquals(1, repository.rows.size());
        row.setUpdatedAt(Instant.EPOCH);
        service.updateTemplates(projectId, command("second"));
        assertSame(row, repository.rows.get(projectId));
        assertEquals(created, row.getCreatedAt());
        assertTrue(row.getUpdatedAt().isAfter(Instant.EPOCH));
        assertEquals("second title", row.getPublishPrTitle());
        assertEquals("second body", row.getPublishPrBody());
        assertEquals("second approve", row.getHumanApprovalCommitMessage());
        assertEquals("second takeover", row.getTakeoverSnapshotCommitMessage());
        assertEquals(1, repository.rows.size());
    }

    @Test
    void validatesAllValuesBeforeWritingAndAllowsRuntimeVariables() {
        ProjectPublicationTemplateService service = service();
        service.updateTemplates(projectId, command("old"));
        int writes = repository.writes;
        assertThrows(ValidationException.class, () -> service.updateTemplates(projectId,
                new ProjectPublicationTemplateService.UpdateCommand("new", " ", "body", "approve", "takeover", "failure")));
        assertThrows(ValidationException.class, () -> service.updateTemplates(projectId,
                new ProjectPublicationTemplateService.UpdateCommand("new", "title", "${run.id", "approve", "takeover", "failure")));
        assertThrows(ValidationException.class, () -> service.updateTemplates(projectId,
                new ProjectPublicationTemplateService.UpdateCommand("new", "title", "body", "approve", "${gate.id", "failure")));
        assertThrows(ValidationException.class, () -> service.updateTemplates(projectId,
                new ProjectPublicationTemplateService.UpdateCommand("new", "title", "body", "approve", " ", "failure")));
        assertThrows(ValidationException.class, () -> service.updateTemplates(projectId,
                new ProjectPublicationTemplateService.UpdateCommand("new", "title", "body", "approve", "takeover", " ")));
        assertThrows(ValidationException.class, () -> service.updateTemplates(projectId,
                new ProjectPublicationTemplateService.UpdateCommand("new", "title", "body", "approve", "takeover", "${snapshot.operation_id")));
        assertEquals(writes, repository.writes);
        assertEquals("old commit", repository.rows.get(projectId).getPublishCommitMessage());
        service.updateTemplates(projectId, new ProjectPublicationTemplateService.UpdateCommand(
                "${step.release_note.change_request}", "${run.id}", "${env.RELEASE_LABEL!''}", "${gate.id}", "${takeover.username}", "${snapshot.operation_id}"));
        assertEquals("${step.release_note.change_request}", repository.rows.get(projectId).getPublishCommitMessage());
    }

    @Test
    void resetIsIdempotentAndLeavesLegacyFilesUntouched() throws Exception {
        Path legacy = root.resolve(".hgsdlc/project-settings/" + projectId + "/publication-templates/publish-pr-title.md");
        Files.createDirectories(legacy.getParent());
        Files.writeString(legacy, "old title");
        ProjectPublicationTemplateService service = service();
        service.updateTemplates(projectId, command("stored"));
        assertTrue(service.resetTemplates(projectId).publishCommitMessageIsDefault());
        assertTrue(service.resetTemplates(projectId).humanApprovalCommitMessageIsDefault());
        assertTrue(service.resetTemplates(projectId).takeoverSnapshotCommitMessageIsDefault());
        assertFalse(repository.rows.containsKey(projectId));
        assertEquals("old title", Files.readString(legacy));
    }

    private ProjectPublicationTemplateService.UpdateCommand command(String prefix) {
        return new ProjectPublicationTemplateService.UpdateCommand(
                prefix + " commit", prefix + " title", prefix + " body", prefix + " approve", prefix + " takeover", prefix + " failure");
    }

    private ProjectPublicationTemplateService service() {
        return new ProjectPublicationTemplateService(repository, new InstructionTemplateRenderer(),
                new ClassPathResource("runtime/publish-commit-message-template.md"),
                new ClassPathResource("runtime/publish-pr-title-template.md"),
                new ClassPathResource("runtime/publish-pr-body-template.md"),
                new ClassPathResource("runtime/human-approval-commit-message-template.md"),
                new ClassPathResource("runtime/takeover-snapshot-commit-message-template.md"),
                new ClassPathResource("runtime/failure-snapshot-commit-message-template.md"));
    }

    private static class FakeRepository implements ProjectPublicationTemplatesRepository {
        final Map<UUID, ProjectPublicationTemplates> rows = new HashMap<>();
        int reads;
        int writes;
        @Override public Optional<ProjectPublicationTemplates> findByProjectId(UUID id) {
            reads++;
            return Optional.ofNullable(rows.get(id));
        }
        @Override public ProjectPublicationTemplates save(ProjectPublicationTemplates row) {
            writes++;
            rows.put(row.getProjectId(), row);
            return row;
        }
        @Override public void deleteByProjectId(UUID id) { rows.remove(id); }
    }
}
