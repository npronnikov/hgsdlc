package ru.hgd.sdlc.application.publication;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.publication.port.in.PublicationModerationUseCase;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.skill.SkillApprovalStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentApprovalStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowApprovalStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.publication.PublicationApproval;
import ru.hgd.sdlc.domain.publication.PublicationDecision;
import ru.hgd.sdlc.domain.publication.PublicationEntityType;
import ru.hgd.sdlc.domain.publication.PublicationRequest;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class PublicationModerationService implements PublicationModerationUseCase {
    private final PublicationRepository publicationRepository;
    private final SkillRepository skillRepository;
    private final SubagentRepository subagentRepository;
    private final WorkflowRepository workflowRepository;

    public PublicationModerationService(PublicationRepository publicationRepository, SkillRepository skillRepository,
            SubagentRepository subagentRepository, WorkflowRepository workflowRepository) {
        this.publicationRepository = publicationRepository;
        this.skillRepository = skillRepository;
        this.subagentRepository = subagentRepository;
        this.workflowRepository = workflowRepository;
    }

    // ── Reject ───────────────────────────────────────────────────────────────

    @Override
    @Transactional
    public SkillVersion rejectSkillPublication(String skillId, String version, User approver, String reason) {
        PublicationRequestService.requireApprover(approver);
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(PublicationEntityType.SKILL, skillId, version)
                .orElseThrow(() -> new NotFoundException("Publication request not found for skill: " + skillId + "@" + version));
        SkillVersion skill = skillRepository
                .findFirstBySkillIdAndVersionOrderBySavedAtDesc(skillId, version)
                .orElseThrow(() -> new NotFoundException("Skill version not found: " + skillId + "@" + version));
        rejectRequest(request, approver, reason);
        skill.setPublicationStatus(PublicationStatus.REJECTED);
        skill.setLastPublishError(reason);
        skill.setSavedAt(Instant.now());
        skill.setSavedBy(approver.getUsername());
        return skillRepository.save(skill);
    }

    @Override
    @Transactional
    public SubagentVersion rejectSubagentPublication(String subagentId, String version, User approver, String reason) {
        PublicationRequestService.requireApprover(approver);
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(PublicationEntityType.SUBAGENT, subagentId, version)
                .orElseThrow(() -> new NotFoundException("Publication request not found for subagent: " + subagentId + "@" + version));
        SubagentVersion subagent = subagentRepository
                .findFirstBySubagentIdAndVersionOrderBySavedAtDesc(subagentId, version)
                .orElseThrow(() -> new NotFoundException("Subagent version not found: " + subagentId + "@" + version));
        rejectRequest(request, approver, reason);
        subagent.setPublicationStatus(PublicationStatus.REJECTED);
        subagent.setLastPublishError(reason);
        subagent.setSavedAt(Instant.now());
        subagent.setSavedBy(approver.getUsername());
        return subagentRepository.save(subagent);
    }

    @Override
    @Transactional
    public FlowVersion rejectFlowPublication(String flowId, String version, User approver, String reason) {
        PublicationRequestService.requireApprover(approver);
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(PublicationEntityType.FLOW, flowId, version)
                .orElseThrow(() -> new NotFoundException("Publication request not found for flow: " + flowId + "@" + version));
        FlowVersion flow = workflowRepository
                .findFirstByFlowIdAndVersionOrderBySavedAtDesc(flowId, version)
                .orElseThrow(() -> new NotFoundException("Flow version not found: " + flowId + "@" + version));
        rejectRequest(request, approver, reason);
        flow.setPublicationStatus(PublicationStatus.REJECTED);
        flow.setLastPublishError(reason);
        flow.setSavedAt(Instant.now());
        flow.setSavedBy(approver.getUsername());
        return workflowRepository.save(flow);
    }

    // ── Withdraw (автор отзывает собственную заявку) ──────────────────────────

    @Override
    @Transactional
    public SkillVersion withdrawSkillPublication(String skillId, String version, User user) {
        PublicationRequest request = requireWithdrawableRequest(
                PublicationEntityType.SKILL, skillId, version, "skill", user);
        SkillVersion skill = skillRepository
                .findFirstBySkillIdAndVersionOrderBySavedAtDesc(skillId, version)
                .orElseThrow(() -> new NotFoundException("Skill version not found: " + skillId + "@" + version));
        withdrawRequest(request, user);
        skill.setStatus(SkillStatus.DRAFT);
        skill.setApprovalStatus(SkillApprovalStatus.DRAFT);
        skill.setPublicationStatus(PublicationStatus.DRAFT);
        skill.setLastPublishError(null);
        skill.setSavedAt(Instant.now());
        skill.setSavedBy(user.getUsername());
        return skillRepository.save(skill);
    }

    @Override
    @Transactional
    public SubagentVersion withdrawSubagentPublication(String subagentId, String version, User user) {
        PublicationRequest request = requireWithdrawableRequest(
                PublicationEntityType.SUBAGENT, subagentId, version, "subagent", user);
        SubagentVersion subagent = subagentRepository
                .findFirstBySubagentIdAndVersionOrderBySavedAtDesc(subagentId, version)
                .orElseThrow(() -> new NotFoundException("Subagent version not found: " + subagentId + "@" + version));
        withdrawRequest(request, user);
        subagent.setStatus(SubagentStatus.DRAFT);
        subagent.setApprovalStatus(SubagentApprovalStatus.DRAFT);
        subagent.setPublicationStatus(PublicationStatus.DRAFT);
        subagent.setLastPublishError(null);
        subagent.setSavedAt(Instant.now());
        subagent.setSavedBy(user.getUsername());
        return subagentRepository.save(subagent);
    }

    @Override
    @Transactional
    public FlowVersion withdrawFlowPublication(String flowId, String version, User user) {
        PublicationRequest request = requireWithdrawableRequest(
                PublicationEntityType.FLOW, flowId, version, "flow", user);
        FlowVersion flow = workflowRepository
                .findFirstByFlowIdAndVersionOrderBySavedAtDesc(flowId, version)
                .orElseThrow(() -> new NotFoundException("Flow version not found: " + flowId + "@" + version));
        withdrawRequest(request, user);
        flow.setStatus(FlowStatus.DRAFT);
        flow.setApprovalStatus(FlowApprovalStatus.DRAFT);
        flow.setPublicationStatus(PublicationStatus.DRAFT);
        flow.setLastPublishError(null);
        flow.setSavedAt(Instant.now());
        flow.setSavedBy(user.getUsername());
        return workflowRepository.save(flow);
    }

    /**
     * Заявка под отзыв: сначала права, потом состояние.
     * <p>Порядок важен: если сперва сообщить «заявки нет», посторонний по разнице 404/403
     * перечислит, какие версии каталога ждут аппрува. Поэтому отсутствующая заявка для
     * не-аппрувера неотличима от чужой — обе дают 403.
     */
    private PublicationRequest requireWithdrawableRequest(
            PublicationEntityType type, String entityId, String version, String label, User user) {
        requireAuthenticated(user);
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(type, entityId, version)
                .orElse(null);
        if (request == null) {
            requireApproverForbidden(user);
            throw new NotFoundException(
                    "Publication request not found for " + label + ": " + entityId + "@" + version);
        }
        if (!user.getUsername().equals(request.getAuthor())) {
            requireApproverForbidden(user);
        }
        if (request.getStatus() != PublicationStatus.PENDING_APPROVAL) {
            throw new ValidationException("Publication request is not pending approval: " + entityId + "@" + version);
        }
        return request;
    }

    private void requireAuthenticated(User user) {
        if (user == null || user.getUsername() == null || user.getUsername().isBlank()) {
            throw new ValidationException("Authenticated user is required");
        }
    }

    // Отзыв — операция по правам, а не по данным: 403, а не 400 (как у approve/reject через
    // AuthorizationService.requirePublicationAccess).
    private void requireApproverForbidden(User user) {
        if (!user.hasAnyRole(Role.FLOW_CONFIGURATOR, Role.ADMIN)) {
            throw new ForbiddenException("Only the request author or an approver can withdraw a publication request");
        }
    }

    /**
     * Возврат в DRAFT, а не REJECTED: заявку снял автор, отказа рецензента не было.
     * <p>Переход атомарный и защищён текущим статусом — иначе withdraw, прочитавший
     * PENDING_APPROVAL до коммита параллельного approve, перетёр бы APPROVED и оставил
     * сущность черновиком, пока пайплайн её публикует.
     */
    private void withdrawRequest(PublicationRequest request, User user) {
        Instant now = Instant.now();
        int withdrawn = publicationRepository.transitionIfCurrent(
                request.getId(),
                now,
                List.of(PublicationStatus.PENDING_APPROVAL),
                PublicationStatus.DRAFT);
        if (withdrawn == 0) {
            throw new ConflictException("Publication request is no longer pending approval");
        }
        request.setStatus(PublicationStatus.DRAFT);
        request.setUpdatedAt(now);
        request.setLastError(null);
        // След в аудите: без него аппрувер видит только, что элемент исчез из очереди.
        publicationRepository.saveApproval(PublicationApproval.builder()
                .id(UUID.randomUUID())
                .requestId(request.getId())
                .approver(user.getUsername())
                .decision(PublicationDecision.WITHDRAW)
                .comment("withdrawn by " + user.getUsername())
                .createdAt(now)
                .build());
    }

    /**
     * Отказ так же CAS-защищён, как approve и withdraw: слепой save перезаписал бы заявку,
     * которую автор уже отозвал (или которую параллельно забрал approve), вернув её в очередь
     * уже как REJECTED.
     */
    private void rejectRequest(PublicationRequest request, User approver, String reason) {
        Instant now = Instant.now();
        int rejected = publicationRepository.transitionIfCurrent(
                request.getId(),
                now,
                List.of(PublicationStatus.PENDING_APPROVAL),
                PublicationStatus.REJECTED);
        if (rejected == 0) {
            throw new ConflictException("Publication request is no longer pending approval");
        }
        request.setStatus(PublicationStatus.REJECTED);
        request.setUpdatedAt(now);
        request.setLastError(reason);
        publicationRepository.saveRequest(request);
        publicationRepository.saveApproval(PublicationApproval.builder()
                .id(UUID.randomUUID())
                .requestId(request.getId())
                .approver(approver.getUsername())
                .decision(PublicationDecision.REJECT)
                .comment(reason)
                .createdAt(now)
                .build());
    }
}
