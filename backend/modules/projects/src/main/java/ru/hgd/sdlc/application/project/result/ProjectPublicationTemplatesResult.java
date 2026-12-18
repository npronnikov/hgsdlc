package ru.hgd.sdlc.application.project.result;

import java.util.UUID;

public record ProjectPublicationTemplatesResult(
        UUID projectId,
        String publishCommitMessageTemplate,
        String publishPrTitleTemplate,
        String publishPrBodyTemplate,
        String humanApprovalCommitMessageTemplate,
        String takeoverSnapshotCommitMessageTemplate,
        String failureSnapshotCommitMessageTemplate,
        boolean publishCommitMessageIsDefault,
        boolean publishPrTitleIsDefault,
        boolean publishPrBodyIsDefault,
        boolean humanApprovalCommitMessageIsDefault,
        boolean takeoverSnapshotCommitMessageIsDefault,
        boolean failureSnapshotCommitMessageIsDefault
) {
    public ProjectPublicationTemplatesResult(UUID projectId, String publishCommitMessageTemplate,
            String publishPrTitleTemplate, String publishPrBodyTemplate,
            String humanApprovalCommitMessageTemplate, String takeoverSnapshotCommitMessageTemplate,
            boolean publishCommitMessageIsDefault, boolean publishPrTitleIsDefault,
            boolean publishPrBodyIsDefault, boolean humanApprovalCommitMessageIsDefault,
            boolean takeoverSnapshotCommitMessageIsDefault) {
        this(projectId, publishCommitMessageTemplate, publishPrTitleTemplate, publishPrBodyTemplate,
                humanApprovalCommitMessageTemplate, takeoverSnapshotCommitMessageTemplate, null,
                publishCommitMessageIsDefault, publishPrTitleIsDefault, publishPrBodyIsDefault,
                humanApprovalCommitMessageIsDefault, takeoverSnapshotCommitMessageIsDefault, true);
    }
}
