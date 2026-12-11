package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.domain.project.RepositoryAlias;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.LinkedHashSet;
import java.util.List;

@Component
public class RepositoryRulesBootstrapSection {
    public static final List<String> UNIVERSAL_RULE_FILES = List.of(
            "AGENTS.md",
            "CLAUDE.md",
            "QWEN.md",
            "GIGACODE.md"
    );

    public String render(List<String> aliases) {
        LinkedHashSet<String> normalizedAliases = new LinkedHashSet<>();
        if (aliases != null) {
            for (String alias : aliases) {
                String trimmed = TextUtil.trimToNull(alias);
                if (trimmed != null) {
                    normalizedAliases.add(trimmed);
                }
            }
        }
        if (normalizedAliases.isEmpty()) {
            normalizedAliases.add(RepositoryAlias.PRIMARY);
        }

        StringBuilder markdown = new StringBuilder();
        markdown.append("## Repository rules\n\n");
        markdown.append("Before editing code, inspect the repository rule files listed below when they exist.\n");
        markdown.append("Follow files that are relevant to your coding agent. If multiple files apply, prefer the file matching your agent, and treat AGENTS.md as shared/default guidance.\n\n");
        markdown.append("Use repository rules if they exist:\n\n");
        for (String alias : normalizedAliases) {
            markdown.append("- ").append(alias).append(":\n");
            for (String fileName : UNIVERSAL_RULE_FILES) {
                markdown.append("  - ").append(alias).append('/').append(fileName).append('\n');
            }
        }
        return markdown.toString();
    }
}
