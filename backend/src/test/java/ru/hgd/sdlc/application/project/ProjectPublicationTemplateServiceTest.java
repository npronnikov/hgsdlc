package ru.hgd.sdlc.application.project;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import ru.hgd.sdlc.application.execution.service.InstructionTemplateRenderer;
import ru.hgd.sdlc.application.project.result.ProjectPublicationTemplatesResult;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ProjectPublicationTemplateServiceTest {

    @TempDir
    Path root;

    @Test
    void returnsDefaultsWhenProjectHasNoOverrideFiles() {
        UUID projectId = UUID.randomUUID();
        ProjectPublicationTemplateService service = service();

        ProjectPublicationTemplatesResult result = service.getTemplates(projectId);

        assertEquals(projectId, result.projectId());
        assertTrue(result.publishCommitMessageIsDefault());
        assertTrue(result.publishPrTitleIsDefault());
        assertTrue(result.publishPrBodyIsDefault());
        assertTrue(result.humanApprovalCommitMessageIsDefault());
        assertTrue(result.publishCommitMessageTemplate().contains("${run.id}"));
        assertTrue(result.publishPrTitleTemplate().contains("${run.id}"));
        assertTrue(result.publishPrBodyTemplate().contains("${run.feature_request}"));
        assertTrue(result.humanApprovalCommitMessageTemplate().contains("${gate.id}"));
    }

    @Test
    void savesOverridesAsMarkdownFiles() throws Exception {
        UUID projectId = UUID.randomUUID();
        ProjectPublicationTemplateService service = service();

        ProjectPublicationTemplatesResult result = service.updateTemplates(
                projectId,
                new ProjectPublicationTemplateService.UpdateCommand(
                        "Commit ${run.id}",
                        "Title ${run.id}",
                        "Body ${run.feature_request}",
                        "Approve ${gate.id} by ${approver.username}"
                )
        );

        Path dir = root.resolve(projectId.toString()).resolve("publication-templates");
        assertEquals("Commit ${run.id}", Files.readString(dir.resolve("publish-commit-message.md")));
        assertEquals("Title ${run.id}", Files.readString(dir.resolve("publish-pr-title.md")));
        assertEquals("Body ${run.feature_request}", Files.readString(dir.resolve("publish-pr-body.md")));
        assertEquals("Approve ${gate.id} by ${approver.username}", Files.readString(dir.resolve("human-approval-commit-message.md")));
        assertFalse(result.publishCommitMessageIsDefault());
        assertFalse(result.publishPrTitleIsDefault());
        assertFalse(result.publishPrBodyIsDefault());
        assertFalse(result.humanApprovalCommitMessageIsDefault());
    }

    @Test
    void validatesSyntaxWithoutRequiringStepModelValues() {
        UUID projectId = UUID.randomUUID();
        ProjectPublicationTemplateService service = service();

        ProjectPublicationTemplatesResult result = service.updateTemplates(
                projectId,
                new ProjectPublicationTemplateService.UpdateCommand(
                        "${step.release_note.change_request}: ${run.flow}",
                        "${step.release_note.change_request}",
                        "${env.RELEASE_LABEL!''}",
                        "${gate.node_id}: ${step.review.summary}"
                )
        );

        assertEquals("${step.release_note.change_request}: ${run.flow}", result.publishCommitMessageTemplate());
    }

    @Test
    void rejectsInvalidFreemarkerSyntaxOnSave() {
        UUID projectId = UUID.randomUUID();
        ProjectPublicationTemplateService service = service();

        ValidationException ex = assertThrows(
                ValidationException.class,
                () -> service.updateTemplates(
                        projectId,
                        new ProjectPublicationTemplateService.UpdateCommand("${run.id", "ok", "ok", "ok")
                )
        );

        assertTrue(ex.getMessage().contains("publish_commit_message_template"));
    }

    private ProjectPublicationTemplateService service() {
        return new ProjectPublicationTemplateService(
                new ProjectPublicationTemplateStore(root),
                new InstructionTemplateRenderer(),
                new ClassPathResource("runtime/publish-commit-message-template.md"),
                new ClassPathResource("runtime/publish-pr-title-template.md"),
                new ClassPathResource("runtime/publish-pr-body-template.md"),
                new ClassPathResource("runtime/human-approval-commit-message-template.md")
        );
    }
}
