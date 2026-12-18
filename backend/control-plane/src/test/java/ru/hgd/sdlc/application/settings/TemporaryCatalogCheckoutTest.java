package ru.hgd.sdlc.application.settings;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.application.publication.CatalogGitClient;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class TemporaryCatalogCheckoutTest {
    @TempDir
    Path source;
    private final CatalogGitClient git = new CatalogGitClient(mock(RuntimeSettingsAssembler.class),
            new CatalogGitCommands(mock(CatalogOperations.class)));

    @Test
    void checkoutsAreIsolatedAndRemovedWhenClosed() throws Exception {
        prepareRepository();
        Path first;
        Path second;
        try (var a = git.checkout(source.toString(), "main", "", "");
             var b = git.checkout(source.toString(), "main", "", "")) {
            first = a.path();
            second = b.path();
            assertThat(first).isNotEqualTo(second);
            Files.writeString(first.resolve("README"), "changed");
            assertThat(second.resolve("README")).hasContent("original");
        }
        assertThat(first.getParent()).doesNotExist();
        assertThat(second.getParent()).doesNotExist();
    }

    @Test
    void failedCloneDoesNotLeaveCheckoutDirectory() throws Exception {
        prepareRepository();
        Set<Path> before = checkouts();
        assertThatThrownBy(() -> git.checkout(source.toString(), "missing-branch", "", ""))
                .isInstanceOf(ValidationException.class);
        assertThat(checkouts()).isEqualTo(before);
    }

    private Set<Path> checkouts() throws Exception {
        Path root = Path.of(System.getProperty("java.io.tmpdir"), "hgsdlc-catalog-checkouts");
        if (!Files.isDirectory(root)) {
            return Set.of();
        }
        try (var paths = Files.list(root)) {
            return paths.filter(path -> path.getFileName().toString().startsWith("catalog-" + ProcessHandle.current().pid() + "-"))
                    .collect(Collectors.toSet());
        }
    }

    private void prepareRepository() throws Exception {
        git.runGitWithOutput(List.of("git", "-C", source.toString(), "init", "-b", "main"));
        Files.writeString(source.resolve("README"), "original");
        git.runGitWithOutput(List.of("git", "-C", source.toString(), "add", "README"));
        git.runGitWithOutput(List.of("git", "-C", source.toString(), "-c", "user.name=test", "-c", "user.email=test@example.test", "commit", "-m", "initial"));
    }
}
