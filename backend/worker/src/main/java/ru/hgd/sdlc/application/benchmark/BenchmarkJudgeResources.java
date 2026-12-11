package ru.hgd.sdlc.application.benchmark;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.execution.CatalogContentResolver;
import ru.hgd.sdlc.application.execution.support.SubagentFileTarget;
import ru.hgd.sdlc.domain.catalog.skill.SkillLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

@Service
@RequiredArgsConstructor
public class BenchmarkJudgeResources {
    private final SkillRepository skills;
    private final SubagentRepository subagents;
    private final CatalogContentResolver content;

    public void validate(String codingAgent, List<String> skillRefs, List<String> subagentRefs) {
        for (String ref : skillRefs) skill(codingAgent, ref);
        for (String ref : subagentRefs) subagent(codingAgent, ref);
    }

    public void materialize(Path judgeRoot, String codingAgent, List<String> skillRefs,
                            List<String> subagentRefs) throws IOException {
        Path agentRoot = judgeRoot.resolve("." + codingAgent).normalize();
        if (Files.isSymbolicLink(judgeRoot) || Files.isSymbolicLink(agentRoot)) {
            throw new ValidationException("Final Judge agent workspace contains a symbolic link");
        }
        Path skillsRoot = agentRoot.resolve("skills");
        Path subagentsRoot = agentRoot.resolve(SubagentFileTarget.directoryFor(codingAgent));
        for (String ref : skillRefs) {
            SkillVersion selected = skill(codingAgent, ref);
            Path skillRoot = inside(skillsRoot, selected.getCanonicalName());
            Files.createDirectories(skillRoot);
            var files = skills.findBySkillVersionIdOrderByPathAsc(selected.getId());
            if (files.isEmpty()) {
                Files.writeString(skillRoot.resolve("SKILL.md"), content.resolveSkillMarkdown(selected), StandardCharsets.UTF_8);
            } else {
                for (var file : files) {
                    Path target = inside(skillRoot, file.getPath());
                    Files.createDirectories(target.getParent());
                    Files.writeString(target, file.getTextContent(), StandardCharsets.UTF_8);
                    if (file.isExecutable()) target.toFile().setExecutable(true, false);
                }
            }
        }
        for (String ref : subagentRefs) {
            SubagentVersion selected = subagent(codingAgent, ref);
            Path target = inside(subagentsRoot, SubagentFileTarget.fileNameFor(codingAgent, selected.getSubagentId()));
            Files.createDirectories(target.getParent());
            Files.writeString(target, content.resolveSubagentDefinition(selected), StandardCharsets.UTF_8);
        }
    }

    private SkillVersion skill(String codingAgent, String ref) {
        SkillVersion item = skills.findFirstByCanonicalName(ref)
                .orElseThrow(() -> new ValidationException("Final Judge skill not found: " + ref));
        if (item.getStatus() != SkillStatus.PUBLISHED
                || item.getLifecycleStatus() != null && item.getLifecycleStatus() != SkillLifecycleStatus.ACTIVE
                || !item.getCodingAgent().name().equalsIgnoreCase(codingAgent)) {
            throw new ValidationException("Final Judge skill is unavailable for " + codingAgent + ": " + ref);
        }
        return item;
    }

    private SubagentVersion subagent(String codingAgent, String ref) {
        SubagentVersion item = subagents.findFirstByCanonicalName(ref)
                .orElseThrow(() -> new ValidationException("Final Judge subagent not found: " + ref));
        if (item.getStatus() != SubagentStatus.PUBLISHED
                || item.getLifecycleStatus() != null && item.getLifecycleStatus() != SubagentLifecycleStatus.ACTIVE
                || !item.getCodingAgent().name().equalsIgnoreCase(codingAgent)) {
            throw new ValidationException("Final Judge subagent is unavailable for " + codingAgent + ": " + ref);
        }
        return item;
    }

    private static Path inside(Path root, String relative) {
        Path target = root.resolve(relative).normalize();
        if (!target.startsWith(root) || target.equals(root)) {
            throw new ValidationException("Final Judge resource path escapes its workspace: " + relative);
        }
        for (Path path = target; path != null && path.startsWith(root); path = path.getParent()) {
            if (Files.isSymbolicLink(path)) {
                throw new ValidationException("Final Judge resource path contains a symbolic link: " + relative);
            }
        }
        return target;
    }
}
