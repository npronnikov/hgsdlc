package ru.hgd.sdlc.application.publication.port.out;

import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.settings.CatalogMirrorCleanupAccess.Permit;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.publication.PublicationJob;

import java.io.IOException;

/** Git and pull-request execution supplied by the process holding the catalog workspace. */
public interface CatalogPublicationExecution {
    Permit requireMirror(Identity addressed);

    PublishResult publishSkill(SkillVersion skill, PublicationJob job) throws IOException, InterruptedException;

    PublishResult publishSubagent(SubagentVersion subagent, PublicationJob job) throws IOException, InterruptedException;

    PublishResult publishFlow(FlowVersion flow, PublicationJob job) throws IOException, InterruptedException;

    PublishResult reconcile(PublicationJob job, String canonicalName);

    record PublishResult(String commitSha, String prUrl, Integer prNumber, String sourceRef, boolean awaitingMerge) {}
}
