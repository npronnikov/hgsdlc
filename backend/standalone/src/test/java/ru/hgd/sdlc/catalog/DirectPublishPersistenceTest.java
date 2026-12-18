package ru.hgd.sdlc.catalog;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.publication.PublicationService;
import ru.hgd.sdlc.domain.catalog.workflow.FlowApprovalStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
@AutoConfigureMockMvc
class DirectPublishPersistenceTest extends RuntimeIntegrationTestBase {

    @Autowired
    private PublicationService publicationService;

    @Autowired
    private WorkflowRepository workflowJpaRepository;

    @BeforeEach
    void setUpTestData() {
        resetRuntimeData();
    }

    @Test
    void directPublishFlowPersistsJobWithoutPublicationRequest() {
        FlowVersion draft = workflowJpaRepository.save(teamDraftFlow("team-direct-flow"));

        FlowVersion published = publicationService.directPublishFlow(draft, "fc-user");

        Assertions.assertEquals(FlowStatus.PUBLISHED, published.getStatus());
        Assertions.assertEquals(PublicationStatus.PUBLISHED, published.getPublicationStatus());
        Integer requestCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM publication_requests", Integer.class);
        Integer nullRequestJobCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM publication_jobs WHERE entity_id = ? AND version = ? AND request_id IS NULL",
                Integer.class,
                draft.getFlowId(),
                draft.getVersion()
        );
        Assertions.assertEquals(0, requestCount);
        Assertions.assertEquals(1, nullRequestJobCount);
    }

    private FlowVersion teamDraftFlow(String flowId) {
        Instant now = Instant.now();
        return FlowVersion.builder()
                .id(UUID.randomUUID())
                .flowId(flowId)
                .version("0.1")
                .canonicalName(flowId + "@0.1")
                .status(FlowStatus.DRAFT)
                .title("Team direct publish flow")
                .description("integration test")
                .startNodeId("start")
                .codingAgent("codex")
                .flowYaml("""
                        id: %s
                        version: "0.1"
                        canonical_name: %s@0.1
                        title: Team direct publish flow
                        start_node_id: start
                        failure_node_id: fail
                        
                        nodes:
                          - id: start
                            title: Complete
                            type: terminal
                            execution_context: []
                          - id: fail
                            title: Failed
                            type: terminal
                            execution_context: []
                        """.formatted(flowId, flowId))
                .teamCode("qa")
                .platformCode("BACK")
                .tags(List.of("test"))
                .flowKind("analysis")
                .riskLevel("low")
                .scope("team")
                .approvalStatus(FlowApprovalStatus.DRAFT)
                .lifecycleStatus(FlowLifecycleStatus.ACTIVE)
                .publicationStatus(PublicationStatus.DRAFT)
                .savedBy("fc-user")
                .savedAt(now)
                .build();
    }
}
