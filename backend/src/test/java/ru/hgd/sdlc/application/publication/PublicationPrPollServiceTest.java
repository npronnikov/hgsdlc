package ru.hgd.sdlc.application.publication;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.application.publication.port.out.PrState;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService;
import ru.hgd.sdlc.application.settings.CatalogScmProviderResolver;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.publication.PublicationEntityType;
import ru.hgd.sdlc.domain.publication.PublicationJob;
import ru.hgd.sdlc.domain.publication.PublicationRequest;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.testsupport.ScmProviderTestProperties;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class PublicationPrPollServiceTest {
    @ParameterizedTest
    @CsvSource({
            ", original-sha",
            "'', original-sha",
            "'   ', original-sha",
            "verified-merged-sha, verified-merged-sha"
    })
    void mergedPublicationsUpdateShaOnlyWhenProvided(String mergedSha, String expectedSha) throws Exception {
        PublicationRepository publications = mock(PublicationRepository.class);
        SkillRepository skills = mock(SkillRepository.class);
        SubagentRepository subagents = mock(SubagentRepository.class);
        WorkflowRepository workflows = mock(WorkflowRepository.class);
        SettingsRepository settings = mock(SettingsRepository.class);
        CatalogScmProviderResolver resolver = mock(CatalogScmProviderResolver.class);
        ScmPrService scm = mock(ScmPrService.class);
        ScmApiClientRouter registry = new ScmApiClientRouter(List.of(new GitlabScmApiClient(ScmProviderTestProperties.create())));
        String apiBase = "https://gitlab.example.com";
        String prUrl = "https://gitlab.example.com/group/catalog/-/merge_requests/42";
        ScmProviderConfig provider = new ScmProviderConfig();
        provider.setScmProvider("gitlab");
        provider.setApiBaseUrl(apiBase);
        provider.setApiToken("secret");
        provider.setUsername("bot");
        when(resolver.resolveRequired()).thenReturn(provider);
        PrCoordinates coordinates = new PrCoordinates("group", "catalog", 42);
        when(scm.parsePrUrl(prUrl)).thenReturn(coordinates);
        when(scm.fetchPrState(coordinates, "secret", "gitlab", apiBase, "bot"))
                .thenReturn(new PrState(true, true, mergedSha));
        List<PublicationRequest> requests = List.of(PublicationEntityType.SKILL, PublicationEntityType.SUBAGENT, PublicationEntityType.FLOW)
                .stream().map(type -> PublicationRequest.builder().id(UUID.randomUUID()).entityType(type)
                        .entityId("catalog-item").version("1.0").status(PublicationStatus.PUBLISHING).build()).toList();
        when(publications.findRequestsByStatusOrderByCreatedAtDesc(PublicationStatus.PUBLISHING)).thenReturn(requests);
        for (PublicationRequest request : requests) {
            when(publications.findJobsByRequestIdOrderByCreatedAtDesc(request.getId()))
                    .thenReturn(List.of(PublicationJob.builder().prUrl(prUrl).build()));
        }
        SkillVersion skill = new SkillVersion();
        skill.setPublishedCommitSha("original-sha");
        skill.setChecksum("checksum");
        SubagentVersion subagent = new SubagentVersion();
        subagent.setPublishedCommitSha("original-sha");
        subagent.setChecksum("checksum");
        FlowVersion flow = new FlowVersion();
        flow.setPublishedCommitSha("original-sha");
        flow.setChecksum("checksum");
        when(skills.findFirstBySkillIdAndVersionOrderBySavedAtDesc("catalog-item", "1.0")).thenReturn(Optional.of(skill));
        when(subagents.findFirstBySubagentIdAndVersionOrderBySavedAtDesc("catalog-item", "1.0")).thenReturn(Optional.of(subagent));
        when(workflows.findFirstByFlowIdAndVersionOrderBySavedAtDesc("catalog-item", "1.0")).thenReturn(Optional.of(flow));

        new PublicationPrPollService(publications, skills, subagents, workflows, resolver, settings,
                mock(CatalogGitClient.class), registry, scm).pollPrMergeStatus();

        assertEquals(expectedSha, skill.getPublishedCommitSha());
        assertEquals(expectedSha, subagent.getPublishedCommitSha());
        assertEquals(expectedSha, flow.getPublishedCommitSha());
        requests.forEach(request -> assertEquals(PublicationStatus.PUBLISHED, request.getStatus()));
    }
}
