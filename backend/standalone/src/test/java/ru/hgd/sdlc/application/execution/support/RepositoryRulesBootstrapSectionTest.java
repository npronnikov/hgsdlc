package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;

class RepositoryRulesBootstrapSectionTest {

    @Test
    void renderListsUniversalRuleFilesForEachSelectedRepository() {
        String rendered = new RepositoryRulesBootstrapSection().render(List.of("main", "backend"));

        Assertions.assertTrue(rendered.contains("## Repository rules"));
        Assertions.assertTrue(rendered.contains("- main:\n  - main/AGENTS.md\n  - main/CLAUDE.md\n  - main/QWEN.md\n  - main/GIGACODE.md"));
        Assertions.assertTrue(rendered.contains("- backend:\n  - backend/AGENTS.md\n  - backend/CLAUDE.md\n  - backend/QWEN.md\n  - backend/GIGACODE.md"));
    }

    @Test
    void renderPreservesAliasTextAndSkipsBlankAliases() {
        String rendered = new RepositoryRulesBootstrapSection().render(List.of("main", "api-service", " "));

        Assertions.assertTrue(rendered.contains("- api-service:\n  - api-service/AGENTS.md"));
        Assertions.assertFalse(rendered.contains("- :"));
        Assertions.assertFalse(rendered.contains("api_service"));
    }
}
