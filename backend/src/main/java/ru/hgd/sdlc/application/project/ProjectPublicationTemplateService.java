package ru.hgd.sdlc.application.project;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.service.InstructionTemplateRenderer;
import ru.hgd.sdlc.application.project.port.out.ProjectPublicationTemplatesRepository;
import ru.hgd.sdlc.application.project.result.ProjectPublicationTemplatesResult;
import ru.hgd.sdlc.domain.project.ProjectPublicationTemplates;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

@Service
public class ProjectPublicationTemplateService {
    private final ProjectPublicationTemplatesRepository repository;
    private final InstructionTemplateRenderer renderer;
    private final String defaultCommitTemplate;
    private final String defaultPrTitleTemplate;
    private final String defaultPrBodyTemplate;
    private final String defaultHumanApprovalCommitTemplate;
    private final String defaultTakeoverSnapshotCommitTemplate;
    private final String defaultFailureSnapshotCommitTemplate;

    public ProjectPublicationTemplateService(
            ProjectPublicationTemplatesRepository repository,
            InstructionTemplateRenderer renderer,
            @Value("classpath:runtime/publish-commit-message-template.md") Resource defaultCommitTemplate,
            @Value("classpath:runtime/publish-pr-title-template.md") Resource defaultPrTitleTemplate,
            @Value("classpath:runtime/publish-pr-body-template.md") Resource defaultPrBodyTemplate,
            @Value("classpath:runtime/human-approval-commit-message-template.md") Resource defaultHumanApprovalCommitTemplate,
            @Value("classpath:runtime/takeover-snapshot-commit-message-template.md") Resource defaultTakeoverSnapshotCommitTemplate,
            @Value("classpath:runtime/failure-snapshot-commit-message-template.md") Resource defaultFailureSnapshotCommitTemplate
    ) {
        this.repository = repository;
        this.renderer = renderer;
        this.defaultCommitTemplate = readResource(defaultCommitTemplate, "publish_commit_message_template");
        this.defaultPrTitleTemplate = readResource(defaultPrTitleTemplate, "publish_pr_title_template");
        this.defaultPrBodyTemplate = readResource(defaultPrBodyTemplate, "publish_pr_body_template");
        this.defaultHumanApprovalCommitTemplate = readResource(defaultHumanApprovalCommitTemplate, "human_approval_commit_message_template");
        this.defaultTakeoverSnapshotCommitTemplate = readResource(defaultTakeoverSnapshotCommitTemplate, "takeover_snapshot_commit_message_template");
        this.defaultFailureSnapshotCommitTemplate = readResource(defaultFailureSnapshotCommitTemplate, "failure_snapshot_commit_message_template");
    }

    public ProjectPublicationTemplatesResult getTemplates(UUID projectId) {
        if (projectId == null) {
            throw new ValidationException("project_id is required");
        }
        return repository.findByProjectId(projectId).map(this::storedResult).orElseGet(() -> defaultResult(projectId));
    }

    private ProjectPublicationTemplatesResult defaultResult(UUID projectId) {
        return new ProjectPublicationTemplatesResult(
                projectId,
                defaultCommitTemplate, defaultPrTitleTemplate, defaultPrBodyTemplate,
                defaultHumanApprovalCommitTemplate, defaultTakeoverSnapshotCommitTemplate,
                defaultFailureSnapshotCommitTemplate,
                true, true, true, true, true, true
        );
    }

    private ProjectPublicationTemplatesResult storedResult(ProjectPublicationTemplates row) {
        return new ProjectPublicationTemplatesResult(
                row.getProjectId(), row.getPublishCommitMessage(), row.getPublishPrTitle(),
                row.getPublishPrBody(), row.getHumanApprovalCommitMessage(), row.getTakeoverSnapshotCommitMessage(),
                row.getFailureSnapshotCommitMessage() == null
                        ? defaultFailureSnapshotCommitTemplate : row.getFailureSnapshotCommitMessage(),
                false, false, false, false, false, row.getFailureSnapshotCommitMessage() == null
        );
    }

    public ProjectPublicationTemplatesResult resolveEffectiveTemplates(UUID projectId) {
        return getTemplates(projectId);
    }

    @Transactional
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
        String takeoverSnapshotCommitTemplate = requireTemplate(
                command.takeoverSnapshotCommitMessageTemplate(),
                "takeover_snapshot_commit_message_template"
        );
        String failureSnapshotCommitTemplate = requireTemplate(
                command.failureSnapshotCommitMessageTemplate(),
                "failure_snapshot_commit_message_template"
        );
        validateSyntax("publish_commit_message_template", commitTemplate);
        validateSyntax("publish_pr_title_template", prTitleTemplate);
        validateSyntax("publish_pr_body_template", prBodyTemplate);
        validateSyntax("human_approval_commit_message_template", humanApprovalCommitTemplate);
        validateSyntax("takeover_snapshot_commit_message_template", takeoverSnapshotCommitTemplate);
        validateSyntax("failure_snapshot_commit_message_template", failureSnapshotCommitTemplate);
        Instant now = Instant.now();
        ProjectPublicationTemplates row = repository.findByProjectId(projectId).orElseGet(() ->
                ProjectPublicationTemplates.builder().projectId(projectId).createdAt(now).build());
        row.setPublishCommitMessage(commitTemplate);
        row.setPublishPrTitle(prTitleTemplate);
        row.setPublishPrBody(prBodyTemplate);
        row.setHumanApprovalCommitMessage(humanApprovalCommitTemplate);
        row.setTakeoverSnapshotCommitMessage(takeoverSnapshotCommitTemplate);
        row.setFailureSnapshotCommitMessage(failureSnapshotCommitTemplate);
        row.setUpdatedAt(now);
        return storedResult(repository.save(row));
    }

    @Transactional
    public ProjectPublicationTemplatesResult resetTemplates(UUID projectId) {
        if (projectId == null) {
            throw new ValidationException("project_id is required");
        }
        repository.deleteByProjectId(projectId);
        return defaultResult(projectId);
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

    public record UpdateCommand(
            String publishCommitMessageTemplate,
            String publishPrTitleTemplate,
            String publishPrBodyTemplate,
            String humanApprovalCommitMessageTemplate,
            String takeoverSnapshotCommitMessageTemplate,
            String failureSnapshotCommitMessageTemplate
    ) {
    }
}
