package ru.hgd.sdlc.application.project;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.project.RepositoryAlias;
import ru.hgd.sdlc.domain.shared.ValidationException;

class RepositoryAliasTest {
    @Test
    void derivesAliasFromGitUrls() {
        Assertions.assertEquals("frontend", RepositoryAlias.deriveFromUrl("https://github.com/acme/frontend.git"));
        Assertions.assertEquals("api", RepositoryAlias.deriveFromUrl("git@github.com:acme/api.git"));
    }

    @Test
    void rejectsUnsafeAliases() {
        for (String alias : java.util.List.of("", "../x", ".git", ".hgsdlc", ".codex", ".opencode", "a/b", "main/sub")) {
            Assertions.assertThrows(ValidationException.class, () -> RepositoryAlias.requireValid(alias));
        }
    }

    @Test
    void acceptsMainAndSimpleFolderNames() {
        Assertions.assertEquals("main", RepositoryAlias.requireValid("main"));
        Assertions.assertEquals("backend-api", RepositoryAlias.requireValid("backend-api"));
    }
}
