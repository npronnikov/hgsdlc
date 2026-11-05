package ru.hgd.sdlc.application.catalog.workflow;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.catalog.skill.SkillLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.ArrayList;
import java.util.List;

@Service
public class FlowReferenceValidationService {
    private final SkillRepository skillRepository;
    private final SubagentRepository subagentRepository;
    private final McpFlowReferenceValidator mcpFlowReferenceValidator;

    public FlowReferenceValidationService(SkillRepository skillRepository,
            SubagentRepository subagentRepository, McpFlowReferenceValidator mcpFlowReferenceValidator) {
        this.skillRepository = skillRepository;
        this.subagentRepository = subagentRepository;
        this.mcpFlowReferenceValidator = mcpFlowReferenceValidator;
    }

    public void validate(FlowModel model, String codingAgent) {
        validateReferences(model, codingAgent, true);
    }

    public void validateAgentReferences(FlowModel model, String codingAgent) {
        validateReferences(model, codingAgent, false);
    }

    private void validateReferences(FlowModel model, String codingAgent, boolean includeMcp) {
        List<String> brokenSkills = new ArrayList<>();
        List<String> deprecatedSkills = new ArrayList<>();
        List<String> mismatchedSkills = new ArrayList<>();
        for (NodeModel node : model.getNodes()) {
            if (node.getSkillRefs() == null || node.getSkillRefs().isEmpty()) {
                continue;
            }
            for (String skillRef : node.getSkillRefs()) {
                if (skillRef == null || skillRef.isBlank()) {
                    continue;
                }
                var skill = skillRepository.findFirstByCanonicalNameAndStatus(skillRef, SkillStatus.PUBLISHED).orElse(null);
                if (skill == null) {
                    brokenSkills.add(skillRef);
                    continue;
                }
                if (skill.getLifecycleStatus() != null && skill.getLifecycleStatus() != SkillLifecycleStatus.ACTIVE) {
                    deprecatedSkills.add(skillRef);
                    continue;
                }
                if (!codingAgent.equals(skill.getCodingAgent().name().toLowerCase())) {
                    mismatchedSkills.add(skillRef);
                }
            }
        }
        List<String> brokenSubagents = new ArrayList<>();
        List<String> deprecatedSubagents = new ArrayList<>();
        List<String> mismatchedSubagents = new ArrayList<>();
        for (NodeModel node : model.getNodes()) {
            if (node.getSubagentRefs() == null || node.getSubagentRefs().isEmpty()) {
                continue;
            }
            for (String subagentRef : node.getSubagentRefs()) {
                if (subagentRef == null || subagentRef.isBlank()) {
                    continue;
                }
                var subagent = subagentRepository
                        .findFirstByCanonicalNameAndStatus(subagentRef, SubagentStatus.PUBLISHED)
                        .orElse(null);
                if (subagent == null) {
                    brokenSubagents.add(subagentRef);
                    continue;
                }
                if (subagent.getLifecycleStatus() != null
                        && subagent.getLifecycleStatus() != SubagentLifecycleStatus.ACTIVE) {
                    deprecatedSubagents.add(subagentRef);
                    continue;
                }
                if (subagent.getCodingAgent() != null
                        && !codingAgent.equals(subagent.getCodingAgent().name().toLowerCase())) {
                    mismatchedSubagents.add(subagentRef);
                }
            }
        }

        List<String> referenceErrors = new ArrayList<>();
        if (!brokenSkills.isEmpty()) {
            referenceErrors.add("Referenced skills not published: " + String.join(", ", brokenSkills));
        }
        if (!deprecatedSkills.isEmpty()) {
            referenceErrors.add("Referenced skills are deprecated: " + String.join(", ", deprecatedSkills));
        }
        if (!mismatchedSkills.isEmpty()) {
            referenceErrors.add("Referenced skills mismatch coding_agent: " + String.join(", ", mismatchedSkills));
        }
        if (!brokenSubagents.isEmpty()) {
            referenceErrors.add("Referenced subagents not published: " + String.join(", ", brokenSubagents));
        }
        if (!deprecatedSubagents.isEmpty()) {
            referenceErrors.add("Referenced subagents are deprecated: " + String.join(", ", deprecatedSubagents));
        }
        if (!mismatchedSubagents.isEmpty()) {
            referenceErrors.add("Referenced subagents mismatch coding_agent: " + String.join(", ", mismatchedSubagents));
        }
        if (includeMcp) {
            referenceErrors.addAll(mcpFlowReferenceValidator.validate(model));
        }
        if (!referenceErrors.isEmpty()) {
            throw new ValidationException(referenceErrors.getFirst(), referenceErrors);
        }
    }

}
