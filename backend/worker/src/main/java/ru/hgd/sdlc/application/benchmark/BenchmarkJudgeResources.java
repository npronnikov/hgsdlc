package ru.hgd.sdlc.application.benchmark;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.skill.port.in.SkillVersionQueries;
import ru.hgd.sdlc.application.execution.CatalogContentResolver;
import ru.hgd.sdlc.application.execution.CatalogExecutionSnapshots;
import ru.hgd.sdlc.application.execution.support.SubagentFileTarget;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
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
    private final SkillVersionQueries skills;
    private final BenchmarkJudgeCatalog catalog;
    private final CatalogContentResolver content;

    public void materialize(Path judgeRoot, String codingAgent, List<String> skillRefs,
                            List<String> subagentRefs) throws IOException {
        materialize(judgeRoot, codingAgent, skillRefs, subagentRefs, null);
    }

    public void materialize(Path judgeRoot, String codingAgent, List<String> skillRefs,
                            List<String> subagentRefs, CatalogExecutionSnapshots.Snapshot snapshot) throws IOException {
        Path agentRoot = judgeRoot.resolve("." + codingAgent).normalize();
        if (Files.isSymbolicLink(judgeRoot) || Files.isSymbolicLink(agentRoot)) {
            throw new ValidationException("Final Judge agent workspace contains a symbolic link");
        }
        Path skillsRoot = agentRoot.resolve("skills");
        Path subagentsRoot = agentRoot.resolve(SubagentFileTarget.directoryFor(codingAgent));
        for (String ref : skillRefs) {
            SkillVersion selected = snapshot == null ? catalog.skill(codingAgent, ref) : snapshot.skill(ref).version();
            if (!selected.getCodingAgent().name().equalsIgnoreCase(codingAgent)) {
                throw new ValidationException("Final Judge Skill provider mismatch: " + ref);
            }
            Path skillRoot = inside(skillsRoot, selected.getCanonicalName());
            Files.createDirectories(skillRoot);
            var files = snapshot == null ? skills.findBySkillVersionIdOrderByPathAsc(selected.getId()) : snapshot.skill(ref).files();
            content.verifyRuntimeSkillPackage(selected, files);
            for (var file : files) {
                Path target = inside(skillRoot, file.getPath());
                Files.createDirectories(target.getParent());
                Files.writeString(target, file.getTextContent(), StandardCharsets.UTF_8);
                if (file.isExecutable() && !target.toFile().setExecutable(true, false)) {
                    throw new IOException("Failed to set executable: " + file.getPath());
                }
            }
        }
        for (String ref : subagentRefs) {
            SubagentVersion selected = snapshot == null ? catalog.subagent(codingAgent, ref) : snapshot.subagent(ref);
            if (!selected.getCodingAgent().name().equalsIgnoreCase(codingAgent)) {
                throw new ValidationException("Final Judge Subagent provider mismatch: " + ref);
            }
            Path target = inside(subagentsRoot, SubagentFileTarget.fileNameFor(codingAgent, selected.getSubagentId()));
            Files.createDirectories(target.getParent());
            Files.writeString(target, content.resolveRuntimeSubagentDefinition(selected), StandardCharsets.UTF_8);
        }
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
