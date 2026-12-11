package ru.hgd.sdlc.application.publication;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.domain.catalog.workflow.FlowApprovalStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.publication.PublicationEntityType;
import ru.hgd.sdlc.domain.publication.PublicationJob;
import ru.hgd.sdlc.domain.publication.PublicationJobStatus;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.io.IOException;
import java.time.Instant;

@Service
public class DirectFlowPublicationService {
    private final PublicationRepository publicationRepository;
    private final WorkflowRepository workflowRepository;
    private final FlowYamlParser flowYamlParser;

    public DirectFlowPublicationService(PublicationRepository publicationRepository, WorkflowRepository workflowRepository,
            FlowYamlParser flowYamlParser) {
        this.publicationRepository = publicationRepository;
        this.workflowRepository = workflowRepository;
        this.flowYamlParser = flowYamlParser;
    }

    @Transactional
    public FlowVersion publishToDatabase(FlowVersion flow, String actorId) {
        return publish(flow, actorId, job -> {
            job.beginDatabaseFinalize();
            publicationRepository.saveJob(job);
            return new Result(null, null, PublicationJob.DB_SOURCE_REF, false);
        });
    }

    @Transactional
    public FlowVersion publish(FlowVersion flow, String actorId, Writer writer) {
        // MCP availability depends on the project selected when the flow is launched.
        flowYamlParser.parse(flow.getFlowYaml());
        Instant now = Instant.now();
        PublicationJob job = PublicationJob.direct(PublicationEntityType.FLOW, flow.getFlowId(), flow.getVersion(), now);
        publicationRepository.saveJob(job);
        try {
            Result result = writer.publish(job);
            job.setStatus(PublicationJobStatus.COMPLETED);
            job.setStep("completed");
            job.setFinishedAt(Instant.now());
            publicationRepository.saveJob(job);
            flow.setPublishedCommitSha(result.commitSha());
            flow.setPublishedPrUrl(result.prUrl());
            flow.setLastPublishError(null);
            flow.setSourceRef(result.sourceRef());
            flow.setSourcePath("flows/" + flow.getFlowId() + "/" + flow.getVersion());
            if (!result.awaitingMerge()) {
                flow.setPublicationStatus(PublicationStatus.PUBLISHED);
                flow.setStatus(FlowStatus.PUBLISHED);
                flow.setApprovalStatus(FlowApprovalStatus.PUBLISHED);
                recordFlowChecksum(flow);
                if (flow.getApprovedBy() == null) flow.setApprovedBy(actorId);
                if (flow.getApprovedAt() == null) flow.setApprovedAt(Instant.now());
                if (flow.getPublishedAt() == null) flow.setPublishedAt(Instant.now());
            }
            flow.setSavedAt(Instant.now());
            flow.setSavedBy(actorId);
            return workflowRepository.save(flow);
        } catch (Exception ex) {
            String error = ex.getMessage() == null ? ex.toString() : ex.getMessage();
            job.setStatus(PublicationJobStatus.FAILED);
            job.setStep("failed");
            job.setError(error);
            job.setFinishedAt(Instant.now());
            publicationRepository.saveJob(job);
            flow.setPublicationStatus(PublicationStatus.FAILED);
            flow.setLastPublishError(error);
            workflowRepository.save(flow);
            throw new ValidationException("Publish failed: " + error);
        }
    }

    static void recordFlowChecksum(FlowVersion flow) {
        if ((flow.getChecksum() == null || flow.getChecksum().isBlank()) && flow.getFlowYaml() != null) {
            flow.setChecksum("sha256:" + ChecksumUtil.sha256(flow.getFlowYaml()));
        }
    }

    @FunctionalInterface
    public interface Writer {
        Result publish(PublicationJob job) throws IOException, InterruptedException;
    }

    public record Result(String commitSha, String prUrl, String sourceRef, boolean awaitingMerge) {}
}
