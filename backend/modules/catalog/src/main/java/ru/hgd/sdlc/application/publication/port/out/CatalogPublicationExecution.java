package ru.hgd.sdlc.application.publication.port.out;

import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.publication.PublicationJob;

import java.io.IOException;

/** Git and pull-request execution for an accepted catalog publication. */
public interface CatalogPublicationExecution {
    PublishResult publishSkill(SkillVersion skill, PublicationJob job) throws IOException, InterruptedException;

    PublishResult publishSubagent(SubagentVersion subagent, PublicationJob job) throws IOException, InterruptedException;

    PublishResult publishFlow(FlowVersion flow, PublicationJob job) throws IOException, InterruptedException;

    PublishResult reconcile(PublicationJob job, String canonicalName);

    default PublishResult reconcile(PublicationJob job, String canonicalName, String prUrl, boolean resumeCreatePr) {
        return reconcile(job, canonicalName);
    }

    record PublishResult(String commitSha, String prUrl, Integer prNumber, String sourceRef, boolean awaitingMerge) {}
}
