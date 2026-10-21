package ru.hgd.sdlc.application.project.result;

import java.util.UUID;

public record ProjectPublicationTemplatesResult(
        UUID projectId,
        String publishCommitMessageTemplate,
        String publishPrTitleTemplate,
        String publishPrBodyTemplate,
        String humanApprovalCommitMessageTemplate,
        String takeoverSnapshotCommitMessageTemplate,
        boolean publishCommitMessageIsDefault,
        boolean publishPrTitleIsDefault,
        boolean publishPrBodyIsDefault,
        boolean humanApprovalCommitMessageIsDefault,
        boolean takeoverSnapshotCommitMessageIsDefault
) {
}
