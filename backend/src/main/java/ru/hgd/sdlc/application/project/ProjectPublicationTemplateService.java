package ru.hgd.sdlc.application.project;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.service.InstructionTemplateRenderer;
import ru.hgd.sdlc.application.project.result.ProjectPublicationTemplatesResult;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

@Service
public class ProjectPublicationTemplateService {
    private final ProjectPublicationTemplateStore store;
    private final InstructionTemplateRenderer renderer;
    private final String defaultCommitTemplate;
    private final String defaultPrTitleTemplate;
    private final String defaultPrBodyTemplate;
    private final String defaultHumanApprovalCommitTemplate;

    public ProjectPublicationTemplateService(
            ProjectPublicationTemplateStore store,
            InstructionTemplateRenderer renderer,
            @Value("classpath:runtime/publish-commit-message-template.md") Resource defaultCommitTemplate,
            @Value("classpath:runtime/publish-pr-title-template.md") Resource defaultPrTitleTemplate,
            @Value("classpath:runtime/publish-pr-body-template.md") Resource defaultPrBodyTemplate,
            @Value("classpath:runtime/human-approval-commit-message-template.md") Resource defaultHumanApprovalCommitTemplate
    ) {
        this.store = store;
        this.renderer = renderer;
        this.defaultCommitTemplate = readResource(defaultCommitTemplate, "publish_commit_message_template");
        this.defaultPrTitleTemplate = readResource(defaultPrTitleTemplate, "publish_pr_title_template");
        this.defaultPrBodyTemplate = readResource(defaultPrBodyTemplate, "publish_pr_body_template");
        this.defaultHumanApprovalCommitTemplate = readResource(defaultHumanApprovalCommitTemplate, "human_approval_commit_message_template");
    }

    public ProjectPublicationTemplatesResult getTemplates(UUID projectId) {
        if (projectId == null) {
            throw new ValidationException("project_id is required");
        }
        TemplateValue commit = resolve(store.readCommitTemplate(projectId), defaultCommitTemplate);
        TemplateValue prTitle = resolve(store.readPrTitleTemplate(projectId), defaultPrTitleTemplate);
        TemplateValue prBody = resolve(store.readPrBodyTemplate(projectId), defaultPrBodyTemplate);
        TemplateValue humanApprovalCommit = resolve(
                store.readHumanApprovalCommitTemplate(projectId),
                defaultHumanApprovalCommitTemplate
        );
        return new ProjectPublicationTemplatesResult(
                projectId,
                commit.value(),
                prTitle.value(),
                prBody.value(),
                humanApprovalCommit.value(),
                commit.isDefault(),
                prTitle.isDefault(),
                prBody.isDefault(),
                humanApprovalCommit.isDefault()
        );
    }

    public ProjectPublicationTemplatesResult resolveEffectiveTemplates(UUID projectId) {
        return getTemplates(projectId);
    }

    public ProjectPublicationTemplatesResult updateTemplates(UUID projectId, UpdateCommand command) {
        if (projectId == null) {
            throw new ValidationException("project_id is required");
        }
        if (command == null) {
            throw new ValidationException("Request body is required");
        }
        String commitTemplate = requireTemplate(command.publishCommitMessageTemplate(), "publish_commit_message_template");
        String prTitleTemplate = requireTemplate(command.publishPrTitleTemplate(), "publish_pr_title_template");
        String prBodyTemplate = requireTemplate(command.publishPrBodyTemplate(), "publish_pr_body_template");
        String humanApprovalCommitTemplate = requireTemplate(
                command.humanApprovalCommitMessageTemplate(),
                "human_approval_commit_message_template"
        );
        validateSyntax("publish_commit_message_template", commitTemplate);
        validateSyntax("publish_pr_title_template", prTitleTemplate);
        validateSyntax("publish_pr_body_template", prBodyTemplate);
        validateSyntax("human_approval_commit_message_template", humanApprovalCommitTemplate);
        store.writeTemplates(projectId, commitTemplate, prTitleTemplate, prBodyTemplate, humanApprovalCommitTemplate);
        return getTemplates(projectId);
    }

    private TemplateValue resolve(java.util.Optional<String> override, String defaultTemplate) {
        return override
                .map(value -> new TemplateValue(value, false))
                .orElseGet(() -> new TemplateValue(defaultTemplate, true));
    }

    private String requireTemplate(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new ValidationException(fieldName + " is required");
        }
        return value;
    }

    private void validateSyntax(String fieldName, String template) {
        try {
            renderer.validateTemplateSyntax(fieldName, template);
        } catch (InstructionTemplateRenderer.TemplateRenderException ex) {
            throw new ValidationException(fieldName + " is invalid: " + ex.getMessage());
        }
    }

    private String readResource(Resource resource, String fieldName) {
        try (InputStream inputStream = resource.getInputStream()) {
            return new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load " + fieldName, ex);
        }
    }

    private record TemplateValue(String value, boolean isDefault) {
    }

    public record UpdateCommand(
            String publishCommitMessageTemplate,
            String publishPrTitleTemplate,
            String publishPrBodyTemplate,
            String humanApprovalCommitMessageTemplate
    ) {
    }
}
