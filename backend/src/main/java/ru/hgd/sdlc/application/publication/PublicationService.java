package ru.hgd.sdlc.application.publication;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.publication.port.in.PublicationCommandUseCase;
import ru.hgd.sdlc.application.publication.port.in.PublicationQueryUseCase;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.rule.RuleVersion;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.publication.PublicationJob;
import ru.hgd.sdlc.domain.publication.PublicationJobStatus;
import ru.hgd.sdlc.domain.publication.PublicationRequest;
import ru.hgd.sdlc.domain.publication.PublicationStatus;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class PublicationService implements PublicationCommandUseCase, PublicationQueryUseCase {

    private final PublicationRepository publicationRepository;
    private final SkillPublicationStrategy skillStrategy;
    private final RulePublicationStrategy ruleStrategy;
    private final FlowPublicationStrategy flowStrategy;

    public PublicationService(
            PublicationRepository publicationRepository,
            SkillPublicationStrategy skillStrategy,
            RulePublicationStrategy ruleStrategy,
            FlowPublicationStrategy flowStrategy
    ) {
        this.publicationRepository = publicationRepository;
        this.skillStrategy = skillStrategy;
        this.ruleStrategy = ruleStrategy;
        this.flowStrategy = flowStrategy;
    }

    @Transactional
    public void upsertSkillRequest(SkillVersion skill, String actorId) {
        skillStrategy.upsertRequest(skill, actorId);
    }

    @Transactional
    public void upsertRuleRequest(RuleVersion rule, String actorId) {
        ruleStrategy.upsertRequest(rule, actorId);
    }

    @Transactional
    public void upsertFlowRequest(FlowVersion flow, String actorId) {
        flowStrategy.upsertRequest(flow, actorId);
    }

    @Override
    @Transactional
    public SkillVersion approveSkillPublication(String skillId, String version, User approver) {
        return skillStrategy.approve(skillId, version, approver);
    }

    @Override
    @Transactional
    public SkillVersion rejectSkillPublication(String skillId, String version, User approver, String reason) {
        return skillStrategy.reject(skillId, version, approver, reason);
    }

    @Override
    @Transactional
    public SkillVersion retrySkillPublication(String skillId, String version, User user) {
        return skillStrategy.retry(skillId, version, user);
    }

    @Override
    @Transactional
    public RuleVersion approveRulePublication(String ruleId, String version, User approver) {
        return ruleStrategy.approve(ruleId, version, approver);
    }

    @Override
    @Transactional
    public RuleVersion rejectRulePublication(String ruleId, String version, User approver, String reason) {
        return ruleStrategy.reject(ruleId, version, approver, reason);
    }

    @Override
    @Transactional
    public RuleVersion retryRulePublication(String ruleId, String version, User user) {
        return ruleStrategy.retry(ruleId, version, user);
    }

    @Override
    @Transactional
    public FlowVersion approveFlowPublication(String flowId, String version, User approver) {
        return flowStrategy.approve(flowId, version, approver);
    }

    @Override
    @Transactional
    public FlowVersion rejectFlowPublication(String flowId, String version, User approver, String reason) {
        return flowStrategy.reject(flowId, version, approver, reason);
    }

    @Override
    @Transactional
    public FlowVersion retryFlowPublication(String flowId, String version, User user) {
        return flowStrategy.retry(flowId, version, user);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PublicationRequest> listRequests(String statusRaw) {
        if (statusRaw == null || statusRaw.isBlank()) {
            return publicationRepository.findAllRequestsByOrderByCreatedAtDesc();
        }
        PublicationStatus status = PublicationStatus.valueOf(statusRaw.trim().toUpperCase(Locale.ROOT));
        return publicationRepository.findRequestsByStatusOrderByCreatedAtDesc(status);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PublicationJob> listJobs(String statusRaw) {
        if (statusRaw == null || statusRaw.isBlank()) {
            return publicationRepository.findAllJobsByOrderByCreatedAtDesc();
        }
        PublicationJobStatus status = PublicationJobStatus.valueOf(statusRaw.trim().toUpperCase(Locale.ROOT));
        return publicationRepository.findJobsByStatusOrderByCreatedAtDesc(status);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PublicationJob> jobsByRequest(UUID requestId) {
        return publicationRepository.findJobsByRequestIdOrderByCreatedAtDesc(requestId);
    }

    public record PublicationDashboard(
            List<PublicationRequest> requests,
            List<PublicationJob> jobs
    ) {
    }
}
