package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;

class RunUserFileManifestTest {
    @Test
    void parseManifestEntriesIsTolerant() {
        Assertions.assertEquals(List.of(), RunUserFileManifest.parseManifestEntries(null));
        Assertions.assertEquals(List.of(), RunUserFileManifest.parseManifestEntries(""));
        Assertions.assertEquals(List.of(), RunUserFileManifest.parseManifestEntries("   "));
        Assertions.assertEquals(List.of(), RunUserFileManifest.parseManifestEntries("not json"));
        Assertions.assertEquals(List.of(), RunUserFileManifest.parseManifestEntries("{\"a\":1}"));
        Assertions.assertEquals(List.of(".hgsdlc/user_ctx/a.md", "b"),
                RunUserFileManifest.parseManifestEntries(
                        "[\".hgsdlc/user_ctx/a.md\", 7, null, \"\", \"b\"]"));
    }

    @Test
    void userFileEntriesPreserveManifestOrder() {
        var manifest = """
                [".hgsdlc/user_ctx/z.md", {"path":"old.txt"}, "other.md", null, ".hgsdlc/user_ctx/a.md"]
                """;
        Assertions.assertEquals(List.of(".hgsdlc/user_ctx/z.md", ".hgsdlc/user_ctx/a.md"),
                RunUserFileManifest.parseUserFileEntries(manifest));
    }
}
