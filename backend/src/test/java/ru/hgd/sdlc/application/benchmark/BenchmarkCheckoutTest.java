package ru.hgd.sdlc.application.benchmark;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BenchmarkCheckoutTest {
    @TempDir Path root;

    @Test
    void eachAliasStartsAtItsOwnLocalBaseEvenWhenSourceHeadMoved() throws Exception {
        String apiBase = source("api", "api initial", "api completed");
        String webBase = source("web", "web initial", "web completed");
        Path candidates = root.resolve("candidates");

        BenchmarkDispatcher.prepareAlias(root.resolve("api"), candidates.resolve("api"), apiBase, "benchmark/test");
        BenchmarkDispatcher.prepareAlias(root.resolve("web"), candidates.resolve("web"), webBase, "benchmark/test");

        assertEquals(apiBase, git(candidates.resolve("api"), "rev-parse", "HEAD"));
        assertEquals(webBase, git(candidates.resolve("web"), "rev-parse", "HEAD"));
        assertEquals("api initial", Files.readString(candidates.resolve("api/readme.txt")));
        assertEquals("web initial", Files.readString(candidates.resolve("web/readme.txt")));
        assertThrows(IOException.class, () -> BenchmarkDispatcher.prepareAlias(
                root.resolve("api"), candidates.resolve("missing"),
                "0123456789012345678901234567890123456789", "benchmark/missing"));
    }

    private String source(String alias, String before, String after) throws Exception {
        Path repository = root.resolve(alias);
        Files.createDirectories(repository);
        git(repository, "init");
        git(repository, "config", "user.email", "benchmark@example.invalid");
        git(repository, "config", "user.name", "Benchmark Test");
        Files.writeString(repository.resolve("readme.txt"), before);
        git(repository, "add", "readme.txt");
        git(repository, "commit", "-m", "base");
        String base = git(repository, "rev-parse", "HEAD");
        Files.writeString(repository.resolve("readme.txt"), after);
        git(repository, "commit", "-am", "complete");
        return base;
    }

    private static String git(Path repo, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of("git", "-C", repo.toString()));
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes());
        if (process.waitFor() != 0) throw new AssertionError(output);
        return output.trim();
    }
}
