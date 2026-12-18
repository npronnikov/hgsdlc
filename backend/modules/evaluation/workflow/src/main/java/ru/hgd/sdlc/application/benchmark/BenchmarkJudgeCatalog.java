package ru.hgd.sdlc.application.benchmark;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.skill.port.in.SkillVersionQueries;
import ru.hgd.sdlc.application.catalog.subagent.port.in.SubagentVersionQueries;
import ru.hgd.sdlc.domain.catalog.skill.SkillLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;

@Service
@RequiredArgsConstructor
public class BenchmarkJudgeCatalog {
    private final SkillVersionQueries skills;
    private final SubagentVersionQueries subagents;

    public void validate(String codingAgent, List<String> skillRefs, List<String> subagentRefs) {
        for (String ref : skillRefs) skill(codingAgent, ref);
        for (String ref : subagentRefs) subagent(codingAgent, ref);
    }

    public SkillVersion skill(String codingAgent, String ref) {
        SkillVersion item = skills.findFirstByCanonicalName(ref)
                .orElseThrow(() -> new ValidationException("Final Judge skill not found: " + ref));
        if (item.getStatus() != SkillStatus.PUBLISHED
                || item.getLifecycleStatus() != null && item.getLifecycleStatus() != SkillLifecycleStatus.ACTIVE
                || !item.getCodingAgent().name().equalsIgnoreCase(codingAgent)) {
            throw new ValidationException("Final Judge skill is unavailable for " + codingAgent + ": " + ref);
        }
        return item;
    }

    public SubagentVersion subagent(String codingAgent, String ref) {
        SubagentVersion item = subagents.findFirstByCanonicalName(ref)
                .orElseThrow(() -> new ValidationException("Final Judge subagent not found: " + ref));
        if (item.getStatus() != SubagentStatus.PUBLISHED
                || item.getLifecycleStatus() != null && item.getLifecycleStatus() != SubagentLifecycleStatus.ACTIVE
                || !item.getCodingAgent().name().equalsIgnoreCase(codingAgent)) {
            throw new ValidationException("Final Judge subagent is unavailable for " + codingAgent + ": " + ref);
        }
        return item;
    }
}
